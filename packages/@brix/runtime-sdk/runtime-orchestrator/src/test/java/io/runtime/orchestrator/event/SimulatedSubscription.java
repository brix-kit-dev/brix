/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.event;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.withSettings;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Random;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import org.mockito.MockMakers;

import io.runtime.orchestrator.outbox.CanonicalOutboxMessage;
import io.runtime.orchestrator.outbox.OutboxRelayPolicy;

/**
 * One subscription on one host over hours of simulated time. The window, the delivery, the places and the policy are the
 * real ones; the broker and the handler are only as much as takes time. The workers are threads, but one of them runs at
 * a time, and only while the timeline waits for it, so the same messages always go the same way.
 */
final class SimulatedSubscription implements AutoCloseable {

    /** The host's defaults: 6 attempts after 5, 10, 20, 40 and 80 s and up to 5 s more, and a wait of 24 h at most. */
    private static final OutboxRelayPolicy POLICY = new OutboxRelayPolicy(1, 6, Duration.ofSeconds(30),
        Duration.ofSeconds(5), Duration.ofSeconds(5), Duration.ofMinutes(5), Duration.ofHours(24));
    /** The time between two polls, and how many records of a partition one of them brings at most. */
    private static final Duration POLL = Duration.ofSeconds(1);
    private static final int BATCH = 20;

    /** What the handler does with a message at a moment: how long that takes, and how it ends. */
    @FunctionalInterface
    interface Handler {

        Try handles(Message message, Duration at);
    }

    /**
     * One try.
     *
     * @param takes how long it takes
     * @param failure the error code it ends with, or {@code null} when the message is handled
     */
    record Try(Duration takes, String failure) {

        /** The message is handled. */
        static final Try DONE = new Try(Duration.ofMillis(30), null);
        /** The handler throws. */
        static final Try THROWS = new Try(Duration.ofMillis(50), EventDelivery.HANDLER_FAILED);
        /** The database does not answer, and the time runs out. */
        static final Try AWAY = new Try(Duration.ofSeconds(15), SubscriptionDelivery.OWNER_UNAVAILABLE);
    }

    /** A message, and what has become of it. */
    static final class Message {

        final String id;
        final String key;
        final int partition;
        final long offset;
        final Duration sentAt;
        int tries;
        Duration doneAt;
        Duration parkedAt;
        /** The attempts it was parked with. */
        int attempts;

        private Message(String id, String key, int partition, long offset, Duration sentAt) {
            this.id = id;
            this.key = key;
            this.partition = partition;
            this.offset = offset;
            this.sentAt = sentAt;
        }

        boolean isDone() {
            return doneAt != null;
        }

        boolean isParked() {
            return parkedAt != null;
        }
    }

    private final Timeline time = new Timeline();
    private final Random chance;
    private final Handler handler;
    private final List<List<Message>> topic = new ArrayList<>();
    private final Map<String, Message> messages = new HashMap<>();
    private final List<Message> sent = new ArrayList<>();
    private final Map<Integer, Long> kept = new HashMap<>();
    private final int[] next;
    private final Map<String, Long> lastDone = new HashMap<>();
    private int outOfOrder;
    private final Workers workers = new Workers();
    private final String plugin;
    private final DeliveryPlaces places = new DeliveryPlaces(() -> 17);
    private final SubscriptionWindow window;

    /**
     * Begins with an empty topic, all of whose partitions are this host's.
     *
     * @param subscription the subscription
     * @param partitions how many partitions the topic has
     * @param seed for what is left to chance: the partition of a key and the jitter
     * @param handler what the handler does
     */
    SimulatedSubscription(ConsumedSubscription subscription, int partitions, long seed, Handler handler) {
        this.chance = new Random(seed);
        this.plugin = subscription.pluginId();
        this.handler = handler;
        this.next = new int[partitions];
        IntStream.range(0, partitions).forEach(partition -> topic.add(new ArrayList<>()));
        EventDelivery core = mock(EventDelivery.class, withSettings().mockMaker(MockMakers.INLINE).stubOnly());
        doAnswer(call -> handle(messages.get(call.<CanonicalOutboxMessage>getArgument(2).messageId()))).when(core)
            .deliverTo(any(), any(), any());
        SubscriptionDelivery delivery = new SubscriptionDelivery(subscription, core, POLICY,
            ignored -> Duration.ofMillis(chance.nextInt(5000)), EventSubscriptionMetrics.NOOP);
        window = new SubscriptionWindow(subscription, delivery, places, true, Duration.ofSeconds(45), time, workers);
        takesPartitions();
        time.at(Duration.ZERO, this::poll);
    }

    /**
     * Sends messages at random moments.
     *
     * @param anHour how many an hour on average
     * @param from from when on
     * @param until until when
     * @param ofAKey how many messages in a row have the same key
     */
    void arrive(int anHour, Duration from, Duration until, int ofAKey) {
        double seconds = from.toMillis() / 1000.0;
        for (int number = sent.size(); ; number++) {
            seconds -= Math.log(1 - chance.nextDouble()) * 3600 / anHour;
            Duration at = Duration.ofMillis((long) (seconds * 1000));
            if (at.compareTo(until) >= 0) {
                return;
            }
            String key = "order-" + number / ofAKey;
            // The broker's own way from a key to its partition would do as well.
            int partition = new Random(key.hashCode()).nextInt(topic.size());
            List<Message> log = topic.get(partition);
            Message message = new Message("evt-" + number, key, partition, log.size(), at);
            log.add(message);
            messages.put(message.id, message);
            sent.add(message);
        }
    }

    /**
     * The plugin has another subscription, whose messages come at random moments too and are done at once.
     *
     * @param anHour how many of them come in an hour on average
     * @param until until when
     */
    void hasNeighbour(int anHour, Duration until) {
        Neighbour neighbour = new Neighbour();
        places.join(plugin, neighbour);
        double seconds = 0;
        while (true) {
            seconds -= Math.log(1 - chance.nextDouble()) * 3600 / anHour;
            Duration at = Duration.ofMillis((long) (seconds * 1000));
            if (at.compareTo(until) >= 0) {
                return;
            }
            time.at(at, neighbour::getsOne);
        }
    }

    /** All partitions go to another host at this moment, and come back at once. */
    void move(Duration at) {
        time.at(at, () -> {
            window.drop(partitions());
            takesPartitions();
        });
    }

    /** Lets the time go on until then. */
    void runUntil(Duration end) {
        time.runUntil(end);
    }

    /** The messages that were sent, the first one first. */
    List<Message> messages() {
        return sent;
    }

    /** How many messages were handled before an earlier one of their key that was not parked. */
    int outOfOrder() {
        return outOfOrder;
    }

    @Override
    public void close() {
        workers.shutdownNow();
    }

    private List<Integer> partitions() {
        return IntStream.range(0, topic.size()).boxed().toList();
    }

    private void takesPartitions() {
        partitions().forEach(partition -> next[partition] = kept.getOrDefault(partition, 0L).intValue());
        window.assigned(partitions());
        window.parkedKnown(partitions());
    }

    private void poll() {
        List<ReceivedRecord> records = new ArrayList<>();
        for (int partition : partitions()) {
            List<Message> log = topic.get(partition);
            for (int read = 0; read < BATCH && window.reads(partition) && next[partition] < log.size()
                    && log.get(next[partition]).sentAt.compareTo(time.now()) <= 0; read++) {
                records.add(new Record(log.get(next[partition]++)));
            }
        }
        window.read(records);
        Map<Integer, Long> positions = window.positions();
        kept.putAll(positions);
        window.kept(positions);
        time.at(time.now().plus(POLL), this::poll);
    }

    /** The delivery of a message, on a worker. One that was done before the inbox recognises. */
    private Object handle(Message message) {
        if (message.isDone()) {
            return null;
        }
        message.tries++;
        Try begun = handler.handles(message, time.now());
        workers.pause(begun.takes());
        if (begun.failure() != null) {
            throw new EventDeliveryException(begun.failure(), "not now", null, false);
        }
        message.doneAt = time.now();
        if (lastDone.merge(message.key, message.offset, Math::max) != message.offset) {
            outOfOrder++;
        }
        return null;
    }

    /** Another subscription of the plugin. */
    private final class Neighbour implements DeliveryPlaces.Line {

        private int waiting;

        void getsOne() {
            waiting++;
            places.giveOut();
        }

        @Override
        public DeliveryPlaces.Delivery next(boolean again) {
            if (again || waiting == 0) {
                return null;
            }
            waiting--;
            return DeliveryPlaces.Place::giveBack;
        }
    }

    /** Threads of which one runs at a time, while whoever has let it run waits until it gives way or is done. */
    private final class Workers extends AbstractExecutorService {

        private final ExecutorService threads = Executors.newCachedThreadPool(task -> {
            Thread thread = new Thread(task, "simulated-worker");
            thread.setDaemon(true);
            return thread;
        });
        private final ThreadLocal<Baton> mine = new ThreadLocal<>();

        @Override
        public void execute(Runnable task) {
            Baton baton = new Baton();
            threads.execute(() -> {
                mine.set(baton);
                baton.await(baton.worker);
                try {
                    task.run();
                } finally {
                    baton.others.release();
                }
            });
            baton.pass();
        }

        /** The worker that calls this goes on once so much time has passed. */
        void pause(Duration time) {
            Baton baton = mine.get();
            SimulatedSubscription.this.time.at(SimulatedSubscription.this.time.now().plus(time), baton::pass);
            baton.others.release();
            baton.await(baton.worker);
        }

        @Override
        public void shutdown() {
            threads.shutdown();
        }

        @Override
        public List<Runnable> shutdownNow() {
            return threads.shutdownNow();
        }

        @Override
        public boolean isShutdown() {
            return threads.isShutdown();
        }

        @Override
        public boolean isTerminated() {
            return threads.isTerminated();
        }

        @Override
        public boolean awaitTermination(long timeout, TimeUnit unit) throws InterruptedException {
            return threads.awaitTermination(timeout, unit);
        }
    }

    /** Whoever has it runs: a worker, or the one that has let it run. */
    private static final class Baton {

        private final Semaphore worker = new Semaphore(0);
        private final Semaphore others = new Semaphore(0);

        void pass() {
            worker.release();
            others.acquireUninterruptibly();
        }

        void await(Semaphore turn) {
            try {
                turn.acquire();
            } catch (InterruptedException over) {
                throw new IllegalStateException("the simulation is over", over);
            }
        }
    }

    /** A record as the adapter hands it in, and the parking place. */
    private final class Record implements ReceivedRecord {

        private final Message sent;

        Record(Message sent) {
            this.sent = sent;
        }

        @Override
        public int partition() {
            return sent.partition;
        }

        @Override
        public long offset() {
            return sent.offset;
        }

        @Override
        public String key() {
            return sent.key;
        }

        @Override
        public long sentAt() {
            return Timeline.START.plus(sent.sentAt).toEpochMilli();
        }

        @Override
        public int size() {
            return 2_000;
        }

        @Override
        public CanonicalOutboxMessage message() {
            return new CanonicalOutboxMessage(sent.id, sent.id, "EVENT", "OrderPlaced", "1.0.0", "STANDARD",
                "app-orders", "TENANT", 42L, sent.key, OffsetDateTime.ofInstant(Timeline.START, ZoneOffset.UTC), "corr-1",
                null, null, null, "{}", 1);
        }

        @Override
        public boolean isParked(CanonicalOutboxMessage message) {
            return sent.isParked();
        }

        @Override
        public String park(CanonicalOutboxMessage message, String errorCode, int attempts) {
            sent.parkedAt = time.now();
            sent.attempts = attempts;
            return sent.id;
        }
    }

    /** A clock that goes from one event to the next. */
    private static final class Timeline extends Clock {

        static final Instant START = Instant.parse("2026-12-26T00:00:00Z");

        private final PriorityQueue<Event> events =
            new PriorityQueue<>(Comparator.comparing(Event::at).thenComparing(Event::number));
        private Duration now = Duration.ZERO;
        private long numbers;

        private record Event(Duration at, long number, Runnable what) {
        }

        Duration now() {
            return now;
        }

        void at(Duration when, Runnable what) {
            events.add(new Event(when, numbers++, what));
        }

        void runUntil(Duration end) {
            while (!events.isEmpty() && events.peek().at().compareTo(end) <= 0) {
                Event event = events.poll();
                now = event.at();
                event.what().run();
            }
            now = end;
        }

        @Override
        public Instant instant() {
            return START.plus(now);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }
}
