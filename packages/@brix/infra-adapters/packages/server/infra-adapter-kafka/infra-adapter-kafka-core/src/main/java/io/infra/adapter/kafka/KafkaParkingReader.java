/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.kafka;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.TopicAuthorizationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Reads the parking topics of this host's subscriptions, each for itself, on one thread and one consumer (waits and
 * connections design §3.2). A topic that cannot be read is left out and tried again a little later, from its beginning,
 * and the others are read on. Where a topic ends is asked without waiting for the answer. A topic can be added at any
 * time, which changes nothing for those that are read.
 */
final class KafkaParkingReader implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(KafkaParkingReader.class);

    private final List<ParkingTopic> topics = new CopyOnWriteArrayList<>();
    private final Supplier<Consumer<String, String>> consumers;
    private final Function<String, CompletionStage<Map<TopicPartition, Long>>> ends;
    private final BiConsumer<ParkingTopic, ConsumerRecord<String, String>> read;
    private final Duration pollTimeout;
    /** The topics that wait to be read from their beginning, until it is known where they end. */
    private final Map<ParkingTopic, Ends> waiting = new LinkedHashMap<>();
    /** The topics that are read, by partition. */
    private final Map<TopicPartition, ParkingTopic> assigned = new HashMap<>();
    private final Thread thread;
    private final CountDownLatch stopping = new CountDownLatch(1);

    /**
     * Creates the reader.
     *
     * @param consumers opens a consumer without a group
     * @param ends asks where the partitions of a topic end now
     * @param read takes a record of a topic
     * @param pollTimeout how long one poll waits
     */
    KafkaParkingReader(Supplier<Consumer<String, String>> consumers,
            Function<String, CompletionStage<Map<TopicPartition, Long>>> ends,
            BiConsumer<ParkingTopic, ConsumerRecord<String, String>> read, Duration pollTimeout) {
        this.consumers = Objects.requireNonNull(consumers, "consumers must not be null");
        this.ends = Objects.requireNonNull(ends, "ends must not be null");
        this.read = Objects.requireNonNull(read, "read must not be null");
        this.pollTimeout = Objects.requireNonNull(pollTimeout, "pollTimeout must not be null");
        this.thread = new Thread(this::run, "brix-event-parking");
        this.thread.setDaemon(true);
    }

    /**
     * Reads one more topic, from its beginning. The first one starts the thread.
     *
     * @param topic the parking topic, which exists
     */
    synchronized void add(ParkingTopic topic) {
        topics.add(topic);
        if (thread.getState() == Thread.State.NEW) {
            thread.start();
        }
    }

    /**
     * Looks at a topic as it is now: once this host has read all that was in it when this was called, it knows what was
     * parked before.
     */
    Look look(ParkingTopic topic) {
        return new Look(topic);
    }

    @Override
    public void close() {
        stopping.countDown();
        try {
            thread.join(pollTimeout.multipliedBy(4).toMillis());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private void run() {
        while (!isStopping()) {
            try (Consumer<String, String> consumer = consumers.get()) {
                assigned.clear();
                waiting.clear();
                while (!isStopping()) {
                    topics.stream().filter(topic -> !waiting.containsKey(topic) && !assigned.containsValue(topic))
                        .forEach(topic -> waiting.put(topic, new Ends(topic)));
                    begin(consumer);
                    poll(consumer);
                }
            } catch (RuntimeException | Error failure) {
                // Nothing says which topic it was: all are read again, and the lists from before answer meanwhile.
                topics.forEach(ParkingTopic::lost);
                if (!isStopping()) {
                    log.warn("event=event.parking_read_failed", failure);
                    pause(retryDelay());
                }
            }
        }
    }

    /** Begins with the topics of which it is known by now where they end. */
    private void begin(Consumer<String, String> consumer) {
        List<TopicPartition> beginning = new ArrayList<>();
        waiting.entrySet().removeIf(each -> {
            Map<TopicPartition, Long> ended = each.getValue().known();
            if (ended == null) {
                return false;
            }
            each.getKey().begin(ended);
            ended.keySet().forEach(partition -> assigned.put(partition, each.getKey()));
            beginning.addAll(ended.keySet());
            return true;
        });
        if (!beginning.isEmpty()) {
            consumer.assign(assigned.keySet());
            consumer.seekToBeginning(beginning);
        }
    }

    private void poll(Consumer<String, String> consumer) {
        if (assigned.isEmpty()) {
            pause(pollTimeout);
            return;
        }
        try {
            for (ConsumerRecord<String, String> record : consumer.poll(pollTimeout)) {
                read.accept(assigned.get(new TopicPartition(record.topic(), record.partition())), record);
            }
            reached(consumer);
        } catch (KafkaException failure) {
            leaveOut(consumer, failure);
        }
    }

    private void reached(Consumer<String, String> consumer) {
        Map<ParkingTopic, Map<TopicPartition, Long>> positions = new HashMap<>();
        assigned.forEach((partition, topic) -> {
            Long position = position(consumer, partition);
            if (position != null) {
                positions.computeIfAbsent(topic, any -> new HashMap<>()).put(partition, position);
            }
        });
        positions.forEach(ParkingTopic::reached);
    }

    /** Leaves out the topics the failure is about, for a while; one that names none is about the whole consumer. */
    private void leaveOut(Consumer<String, String> consumer, KafkaException failure) {
        List<ParkingTopic> unreadable = assigned.values().stream().distinct().filter(topic -> isAbout(failure, topic)).toList();
        if (unreadable.isEmpty()) {
            throw failure;
        }
        for (ParkingTopic topic : unreadable) {
            log.warn("event=event.parking_topic_unreadable topic={} subscription={}", topic.name(),
                topic.subscription().name(), failure);
            topic.lost();
            assigned.values().removeIf(topic::equals);
            waiting.put(topic, new Ends(topic, retryDelay()));
        }
        // The consumer keeps its position in the others.
        consumer.assign(assigned.keySet());
    }

    /** A refusal lists its topics, and a record that cannot be read names its partition, in its text only. */
    private static boolean isAbout(KafkaException failure, ParkingTopic topic) {
        return failure instanceof TopicAuthorizationException refused && refused.unauthorizedTopics().contains(topic.name())
            || Pattern.compile("(?<![\\w.-])" + Pattern.quote(topic.name()) + "-\\d+(?!\\w|[.-]\\w)")
                .matcher(String.valueOf(failure.getMessage())).find();
    }

    /** How far the consumer has got, or {@code null} while the broker has not said where the partition begins. */
    private static Long position(Consumer<String, String> consumer, TopicPartition partition) {
        try {
            return consumer.position(partition, Duration.ZERO);
        } catch (org.apache.kafka.common.errors.TimeoutException notYet) {
            return null;
        }
    }

    private Duration retryDelay() {
        return pollTimeout.multipliedBy(10);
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

    /** Where a topic ends: asked once, and again a while after that has failed. */
    private final class Ends {

        private final ParkingTopic topic;
        private CompletableFuture<Map<TopicPartition, Long>> asked;
        private long askAt;
        /** Soon at first: a topic created a moment ago is not known to every broker yet. */
        private Duration again = pollTimeout;

        Ends(ParkingTopic topic) {
            this(topic, Duration.ZERO);
        }

        Ends(ParkingTopic topic, Duration in) {
            this.topic = topic;
            this.askAt = System.nanoTime() + in.toNanos();
        }

        /** Where it ended when it was asked, or {@code null} while that is not known. */
        Map<TopicPartition, Long> known() {
            if (asked == null) {
                if (System.nanoTime() - askAt < 0) {
                    return null;
                }
                asked = CompletableFuture.completedFuture(topic.name()).thenCompose(ends);
            }
            if (!asked.isDone()) {
                return null;
            }
            try {
                return asked.join();
            } catch (CompletionException | CancellationException failure) {
                log.warn("event=event.parking_topic_unreadable topic={} subscription={}", topic.name(),
                    topic.subscription().name(), failure);
                asked = null;
                askAt = System.nanoTime() + again.toNanos();
                again = again.multipliedBy(2).compareTo(retryDelay()) < 0 ? again.multipliedBy(2) : retryDelay();
                return null;
            }
        }
    }

    /** What was parked before a moment: known once this host has read that far. One thread asks. */
    final class Look {

        private final ParkingTopic topic;
        private final Ends ended;
        private final long since = System.nanoTime();

        private Look(ParkingTopic topic) {
            this.topic = topic;
            this.ended = new Ends(topic);
            ended.known();
        }

        /** Whether this host knows by now what was parked when it began to look. */
        boolean isKnown() {
            Map<TopicPartition, Long> end = ended.known();
            return end != null && topic.hasRead(end);
        }

        /** How long ago it began to look. */
        Duration since() {
            return Duration.ofNanos(System.nanoTime() - since);
        }
    }
}
