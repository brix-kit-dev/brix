/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.kafka;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRebalanceListener;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.RebalanceInProgressException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.NestedExceptionUtils;

import io.runtime.orchestrator.event.ConsumedSubscription;
import io.runtime.orchestrator.event.EventSubscriptionTransport;
import io.runtime.orchestrator.event.ReceivedRecord;
import io.runtime.orchestrator.event.SubscriptionDelivery;
import io.runtime.orchestrator.event.SubscriptionWindow;
import io.runtime.orchestrator.outbox.CanonicalOutboxMessage;

/**
 * Reads one subscription from its event type's topic (Kafka design §4.2, §11.2; waits and connections design §3.2).
 * <p>One consumer in the subscription's own group, on one thread that only reads: it puts the records into the
 * subscription's {@link SubscriptionWindow}, whose workers deliver them, and keeps polling, so the host stays in the
 * group however long a handler takes (root BRX-RS-MESSAGE-027). A partition the window does not want read on is paused.
 * The position committed is that of the first record that is neither done nor parked, so a crash delivers that one again,
 * and the inbox skips what was done after it (MESSAGE-025). A group without a committed offset starts from the earliest
 * record, so an event sent before the group first joined is not skipped.</p>
 * <p>What was parked after the position no inbox knows. A partition that comes to this host is read, but none of its
 * records starts before the host has read the subscription's parking topic up to where it ended by then.</p>
 */
final class KafkaSubscriptionConsumer implements EventSubscriptionTransport.Consumption {

    /** How long the group waits for a member that it does not hear from, and how often a member is heard. */
    static final Duration SESSION_TIMEOUT = Duration.ofSeconds(45);
    static final Duration HEARTBEAT = Duration.ofSeconds(3);
    /**
     * A host that stood still for longer may have lost its partitions, and asks before it goes on: when it stopped, the
     * group had last heard from it up to a heartbeat before.
     */
    static final Duration STANDSTILL = SESSION_TIMEOUT.minus(HEARTBEAT);
    /** How long to wait before consuming again after the consumer failed. */
    static final Duration RESTART_DELAY = Duration.ofSeconds(5);
    /**
     * How long the consumer has to go on after a failure before it counts as consuming again. What the broker refuses only
     * when records are asked of it, such as to read the topic, comes back some seconds after every start: the subscription
     * must not look well in between, or no alert ever fires. Joining a group takes seconds too, so this is longer.
     */
    static final Duration STEADY = Duration.ofSeconds(30);
    /** How long what is being handled has to end when its partition goes to another host. */
    private static final Duration HAND_OVER = Duration.ofSeconds(5);
    /** The positions are committed this often at most: in between, a crash costs the inbox some records more to skip. */
    private static final Duration COMMIT_EVERY = Duration.ofSeconds(1);
    private static final Duration COMMIT_TIMEOUT = Duration.ofSeconds(10);
    /** How long a poll waits while something else than a record may let the subscription go on at any moment. */
    private static final Duration SOON = Duration.ofMillis(50);

    private static final Logger log = LoggerFactory.getLogger(KafkaSubscriptionConsumer.class);

    private final ConsumedSubscription subscription;
    private final SubscriptionDelivery delivery;
    private final Supplier<Consumer<String, String>> consumers;
    private final KafkaParkingLot parking;
    private final CanonicalEnvelopeCodec envelopes;
    private final String topic;
    private final Duration pollTimeout;
    private final Clock clock;
    private final SubscriptionWindow window;
    private final Thread thread;
    private final CountDownLatch stopping = new CountDownLatch(1);
    /** The partitions whose records wait until this host knows which of them are parked. */
    private final Map<Integer, KafkaParkingReader.Look> looking = new HashMap<>();
    private long committedAt = System.nanoTime() - COMMIT_EVERY.toNanos();
    private volatile boolean running;
    private volatile boolean away;
    private volatile Throwable failure;

    KafkaSubscriptionConsumer(
            ConsumedSubscription subscription,
            SubscriptionDelivery delivery,
            Supplier<Consumer<String, String>> consumers,
            KafkaParkingLot parking,
            CanonicalEnvelopeCodec envelopes,
            String topic,
            Duration pollTimeout,
            Clock clock) {
        this.subscription = Objects.requireNonNull(subscription, "subscription must not be null");
        this.delivery = Objects.requireNonNull(delivery, "delivery must not be null");
        this.consumers = Objects.requireNonNull(consumers, "consumers must not be null");
        this.parking = Objects.requireNonNull(parking, "parking must not be null");
        this.envelopes = Objects.requireNonNull(envelopes, "envelopes must not be null");
        this.topic = Objects.requireNonNull(topic, "topic must not be null");
        this.pollTimeout = Objects.requireNonNull(pollTimeout, "pollTimeout must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.window = delivery.window(STANDSTILL, clock);
        this.thread = new Thread(this::run, "brix-event-" + subscription.name());
        this.thread.setDaemon(true);
    }

    void start() {
        delivery.metrics().watch(this::handlingFor, this::running);
        try {
            thread.start();
        } catch (RuntimeException | Error notStarted) {
            // Another consumer takes its place later, with a window of its own.
            window.close();
            throw notStarted;
        }
    }

    /** What the subscription is at on this host. */
    SubscriptionWindow.State state() {
        return window.state();
    }

    @Override
    public Duration handlingFor() {
        return window.state().handlingFor();
    }

    @Override
    public boolean running() {
        return running;
    }

    @Override
    public Throwable failure() {
        return failure;
    }

    @Override
    public boolean away() {
        return away;
    }

    @Override
    public void beginStop() {
        stopping.countDown();
        window.stop();
    }

    @Override
    public void stop(Duration timeout) {
        beginStop();
        try {
            thread.join(timeout.plus(pollTimeout).toMillis());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        if (thread.isAlive()) {
            log.warn("event=event.consumer_stop_timeout subscription={}", subscription.name());
        }
    }

    private void run() {
        while (!isStopping()) {
            try (Consumer<String, String> consumer = consumers.get()) {
                window.begin();
                looking.clear();
                consumer.subscribe(List.of(topic), new Rebalance(consumer));
                away = false;
                Instant steady = clock.instant().plus(STEADY);
                log.info("event=event.consumer_started subscription={} topic={}", subscription.name(), topic);
                while (!isStopping() && !window.isToLeave()) {
                    if (!running && (failure == null || !clock.instant().isBefore(steady))) {
                        running = true;
                        failure = null;
                    }
                    steer(consumer);
                    read(consumer, window.isFull() || !looking.isEmpty() ? SOON : pollTimeout);
                    startKnown();
                    commit(consumer, false);
                    report(consumer);
                }
                finish(consumer);
            } catch (RuntimeException | Error failed) {
                // Whatever stops the loop, the subscription keeps consuming (Kafka design §14 K10): it starts again
                // from its committed position. It is not consuming meanwhile, which its gauge and health show.
                running = false;
                Throwable cause = NestedExceptionUtils.getMostSpecificCause(failed);
                boolean failedBefore = failure != null;
                if (isStopping()) {
                    // Nothing is lost: whoever has its partitions next goes on from the position kept.
                    log.warn("event=event.consumer_cut_short subscription={} reason={}", subscription.name(),
                        String.valueOf(cause));
                } else if (!failedBefore || NestedExceptionUtils.getMostSpecificCause(failure).getClass() != cause.getClass()) {
                    log.error("event=event.consumer_failed subscription={}", subscription.name(), failed);
                } else {
                    log.error("event=event.consumer_failed subscription={} again={}", subscription.name(),
                        String.valueOf(cause));
                }
                failure = failed;
                window.begin();
                looking.clear();
                if (failedBefore) {
                    // It is not back in seconds: what waits in its partitions is another host's to say, or nobody's.
                    delivery.metrics().recordLag(0);
                }
                report(window.state());
                pause(RESTART_DELAY);
            } finally {
                away = !isStopping() && !window.mayJoin();
                running = false;
            }
            if (away) {
                stayAway();
            }
        }
        away = false;
        window.close();
        log.info("event=event.consumer_stopped subscription={}", subscription.name());
    }

    /** Pauses the partitions the window does not want read on, and resumes those it does. */
    private void steer(Consumer<String, String> consumer) {
        List<TopicPartition> pause = new ArrayList<>();
        List<TopicPartition> resume = new ArrayList<>();
        Set<TopicPartition> paused = consumer.paused();
        for (TopicPartition partition : consumer.assignment()) {
            boolean reads = window.reads(partition.partition());
            if (reads == paused.contains(partition)) {
                (reads ? resume : pause).add(partition);
            }
        }
        if (!pause.isEmpty()) {
            consumer.pause(pause);
        }
        if (!resume.isEmpty()) {
            consumer.resume(resume);
        }
    }

    private void read(Consumer<String, String> consumer, Duration timeout) {
        List<ReceivedRecord> records = new ArrayList<>();
        consumer.poll(timeout).forEach(record -> records.add(new Received(record)));
        window.read(records);
    }

    /** Lets the records of those partitions start of which this host knows by now which are parked. */
    private void startKnown() {
        List<Integer> known = looking.entrySet().stream().filter(each -> each.getValue().isKnown()).map(Map.Entry::getKey)
            .toList();
        if (!known.isEmpty()) {
            known.forEach(looking::remove);
            window.parkedKnown(known);
        }
    }

    /** Reads no more, lets what is being handled end and commits the position reached. The host stays in its group. */
    private void finish(Consumer<String, String> consumer) {
        while (window.isAtWork()) {
            consumer.pause(consumer.assignment());
            // A partition that comes only now is not paused yet. What is read of it is left to whoever has it next.
            consumer.poll(pollTimeout);
            window.read(List.of());
            commit(consumer, false);
        }
        commit(consumer, true);
    }

    /** Commits the positions that have moved: once a second at most, unless it has to be {@code now}. */
    private void commit(Consumer<String, String> consumer, boolean now) {
        if (!now && System.nanoTime() - committedAt < COMMIT_EVERY.toNanos()) {
            return;
        }
        Map<Integer, Long> positions = window.positions();
        if (positions.isEmpty()) {
            return;
        }
        Map<TopicPartition, OffsetAndMetadata> offsets = new HashMap<>();
        positions.forEach((partition, offset) ->
            offsets.put(new TopicPartition(topic, partition), new OffsetAndMetadata(offset)));
        committedAt = System.nanoTime();
        try {
            consumer.commitSync(offsets, COMMIT_TIMEOUT);
            window.kept(positions);
        } catch (RebalanceInProgressException notNow) {
            // Partitions are changing hands, and the group takes no position until that is done: tried again a second later.
            log.debug("event=event.commit_later subscription={} partitions={}", subscription.name(), positions.keySet());
        } catch (RuntimeException failure) {
            // It is tried again a second later. If the host is gone by then, the records come again and the inbox skips
            // them.
            log.warn("event=event.commit_failed subscription={} partitions={}", subscription.name(), positions.keySet(),
                failure);
        }
    }

    private void report(Consumer<String, String> consumer) {
        SubscriptionWindow.State state = window.state();
        long lag = state.unfinished();
        for (TopicPartition partition : consumer.assignment()) {
            OptionalLong unread = consumer.currentLag(partition);
            if (unread.isPresent()) {
                lag += unread.getAsLong();
            }
        }
        delivery.metrics().recordLag(lag);
        report(state);
    }

    private void report(SubscriptionWindow.State state) {
        delivery.metrics().recordWindow(state.handling(), state.unfinished());
        delivery.metrics().recordStalled(state.failingFor());
        delivery.metrics().recordTimesStuck(state.timesStuck());
        delivery.metrics().recordPaused(state.paused());
        delivery.metrics().recordParkingUnread(looking.values().stream().map(KafkaParkingReader.Look::since)
            .reduce(parking.unreadFor(subscription), (longest, next) -> longest.compareTo(next) < 0 ? next : longest));
    }

    /** Waits, out of the group, while threads of the subscription have been given up too often. */
    private void stayAway() {
        log.error("event=event.subscription_left subscription={} times_stuck={} reason=its handler does not come back: "
            + "repair the plugin and restart the host; until then other hosts consume the subscription, if there are any",
            subscription.name(), window.state().timesStuck());
        // Nothing is wrong with this host, whatever its consumer met as it closed.
        failure = null;
        // What waits is not this host's to say any more.
        delivery.metrics().recordLag(0);
        while (!isStopping() && !window.mayJoin()) {
            report(window.state());
            pause(Duration.ofSeconds(1));
        }
    }

    private boolean isStopping() {
        return stopping.getCount() == 0;
    }

    private void pause(Duration duration) {
        try {
            stopping.await(duration.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            stopping.countDown();
        }
    }

    /** A record in the window: it is read, and parked, as it came. */
    private final class Received implements ReceivedRecord {

        private final ConsumerRecord<String, String> record;

        Received(ConsumerRecord<String, String> record) {
            this.record = record;
        }

        @Override
        public int partition() {
            return record.partition();
        }

        @Override
        public long offset() {
            return record.offset();
        }

        @Override
        public String key() {
            return record.key();
        }

        @Override
        public long sentAt() {
            return record.timestamp();
        }

        @Override
        public int size() {
            return Math.max(0, record.serializedValueSize());
        }

        @Override
        public CanonicalOutboxMessage message() {
            try {
                return envelopes.read(record.value());
            } catch (IllegalArgumentException notAnEnvelope) {
                return null;
            }
        }

        @Override
        public boolean isParked(CanonicalOutboxMessage message) {
            return parking.isParked(subscription, record, message);
        }

        @Override
        public String park(CanonicalOutboxMessage message, String errorCode, int attempts) {
            return parking.park(subscription, record, message, errorCode, attempts);
        }
    }

    /** Hands partitions over with the position reached, and forgets those that are gone. */
    private final class Rebalance implements ConsumerRebalanceListener {

        private final Consumer<String, String> consumer;

        Rebalance(Consumer<String, String> consumer) {
            this.consumer = consumer;
        }

        @Override
        public void onPartitionsRevoked(Collection<TopicPartition> partitions) {
            List<Integer> leaving = numbers(partitions);
            window.handOver(leaving, HAND_OVER);
            commit(consumer, true);
            gone(leaving);
        }

        @Override
        public void onPartitionsAssigned(Collection<TopicPartition> partitions) {
            if (partitions.isEmpty()) {
                return;
            }
            List<Integer> coming = numbers(partitions);
            window.assigned(coming);
            KafkaParkingReader.Look look = parking.look(subscription);
            coming.forEach(partition -> looking.put(partition, look));
        }

        @Override
        public void onPartitionsLost(Collection<TopicPartition> partitions) {
            gone(numbers(partitions));
        }

        private void gone(List<Integer> partitions) {
            partitions.forEach(looking::remove);
            window.drop(partitions);
        }

        private static List<Integer> numbers(Collection<TopicPartition> partitions) {
            return partitions.stream().map(TopicPartition::partition).toList();
        }
    }
}
