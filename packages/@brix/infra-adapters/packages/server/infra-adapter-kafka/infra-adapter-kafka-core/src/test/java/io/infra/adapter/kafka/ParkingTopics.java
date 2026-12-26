/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.kafka;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Future;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.MockConsumer;
import org.apache.kafka.clients.producer.Callback;
import org.apache.kafka.clients.producer.MockProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.TopicAuthorizationException;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.apache.kafka.common.record.TimestampType;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.mock.MockProducerFactory;

/**
 * The parking topics as the broker holds them, one partition each: every record written to them, in order, stamped with
 * the broker's time.
 */
final class ParkingTopics {

    private final Clock clock;
    private final Map<String, List<ConsumerRecord<String, String>>> topics = new ConcurrentHashMap<>();
    private final Set<String> unreadable = ConcurrentHashMap.newKeySet();
    private final Set<String> damaged = ConcurrentHashMap.newKeySet();
    private volatile boolean refusing;

    ParkingTopics(Clock clock) {
        this.clock = clock;
    }

    /** Makes the broker take no record, or take them again. */
    void refuse(boolean refuses) {
        this.refusing = refuses;
    }

    /** Makes the broker give nothing of a topic to anybody, as without the right to read it, or give it again. */
    void unreadable(String topic, boolean isUnreadable) {
        if (isUnreadable) {
            unreadable.add(topic);
        } else {
            unreadable.remove(topic);
        }
    }

    /** Makes the client fail over a record of the topic, which it cannot read. */
    void damaged(String topic) {
        damaged.add(topic);
    }

    KafkaTemplate<String, String> template() {
        return new KafkaTemplate<>(new MockProducerFactory<String, String>(this::producer));
    }

    synchronized long append(String topic, String key, String value, Header... headers) {
        List<ConsumerRecord<String, String>> records = topics.computeIfAbsent(topic, name -> new CopyOnWriteArrayList<>());
        long offset = records.isEmpty() ? 0 : records.get(records.size() - 1).offset() + 1;
        records.add(new ConsumerRecord<>(topic, 0, offset, clock.millis(), TimestampType.LOG_APPEND_TIME, -1, -1,
            key, value, new RecordHeaders(headers), Optional.empty()));
        return offset;
    }

    /** Changes what the topic holds at an offset, so that a test can tell the topic from a host's memory. */
    synchronized void replaceValue(String topic, long offset, String value) {
        topics.get(topic).replaceAll(record -> record.offset() != offset ? record : new ConsumerRecord<>(topic, 0, offset,
            record.timestamp(), TimestampType.LOG_APPEND_TIME, -1, -1, record.key(), value, record.headers(),
            Optional.empty()));
    }

    /** What compaction does to a record a later one of its key replaced: the offsets of the others stay. */
    synchronized void compactAway(String topic, long offset) {
        topics.get(topic).removeIf(record -> record.offset() == offset);
    }

    /** A topic that gives nothing back, as one deleted behind the hosts' backs. */
    synchronized void forget(String topic) {
        topics.remove(topic);
    }

    List<ConsumerRecord<String, String>> records(String topic) {
        return new ArrayList<>(topics.getOrDefault(topic, List.of()));
    }

    /** Where a topic ends now, as the broker answers it. */
    CompletionStage<Map<TopicPartition, Long>> ends(String topic) {
        if (unreadable.contains(topic)) {
            return CompletableFuture.failedStage(new TopicAuthorizationException(Set.of(topic)));
        }
        List<ConsumerRecord<String, String>> records = records(topic);
        return CompletableFuture.completedStage(Map.of(new TopicPartition(topic, 0),
            records.isEmpty() ? 0L : records.get(records.size() - 1).offset() + 1));
    }

    /** A host's reader. */
    Reader reader() {
        return new Reader();
    }

    private MockProducer<String, String> producer() {
        if (refusing) {
            // A write the broker refuses is never acknowledged, so the parking lot gives up after its send timeout.
            return new MockProducer<>(false, null, new StringSerializer(), new StringSerializer());
        }
        return new MockProducer<>(true, null, new StringSerializer(), new StringSerializer()) {
            @Override
            public synchronized Future<RecordMetadata> send(ProducerRecord<String, String> record, Callback callback) {
                long offset = append(record.topic(), record.key(), record.value(), record.headers().toArray());
                RecordMetadata written = new RecordMetadata(new TopicPartition(record.topic(), 0), offset, 0,
                    clock.millis(), 0, 0);
                callback.onCompletion(written, null);
                return CompletableFuture.completedFuture(written);
            }
        };
    }

    /**
     * A host's reader of the parking topics: it fetches what they hold from its positions, and with nothing new waits out
     * its poll timeout, as a real consumer does.
     */
    final class Reader extends MockConsumer<String, String> {

        private boolean failNextPoll;
        private volatile boolean heldBack;

        Reader() {
            super("earliest");
        }

        synchronized void failNextPoll() {
            failNextPoll = true;
        }

        /** A reader that fetches nothing, as one that lags, while its position stays where it is. */
        synchronized void holdBack(boolean isHeldBack) {
            this.heldBack = isHeldBack;
        }

        @Override
        public synchronized void assign(java.util.Collection<TopicPartition> partitions) {
            super.assign(partitions);
            partitions.forEach(partition -> updateBeginningOffsets(Map.of(partition, 0L)));
        }

        @Override
        public ConsumerRecords<String, String> poll(Duration timeout) {
            Map<TopicPartition, List<ConsumerRecord<String, String>>> fetched = new HashMap<>();
            synchronized (this) {
                if (failNextPoll) {
                    failNextPoll = false;
                    throw new KafkaException("the connection to the broker was lost");
                }
                for (TopicPartition partition : assignment()) {
                    if (unreadable.contains(partition.topic())) {
                        throw new TopicAuthorizationException(Set.of(partition.topic()));
                    }
                    if (damaged.contains(partition.topic())) {
                        // The client's own words: only they say which partition it is.
                        throw new KafkaException("Received exception when fetching the next record from " + partition
                            + ". If needed, please seek past the record to continue consumption.");
                    }
                }
                for (TopicPartition partition : heldBack ? Set.<TopicPartition>of() : assignment()) {
                    long position = position(partition);
                    List<ConsumerRecord<String, String>> next = records(partition.topic()).stream()
                        .filter(record -> record.offset() >= position)
                        .toList();
                    if (!next.isEmpty()) {
                        fetched.put(partition, next);
                        seek(partition, next.get(next.size() - 1).offset() + 1);
                    }
                }
            }
            if (fetched.isEmpty()) {
                sleep(timeout);
            }
            return new ConsumerRecords<>(fetched, Map.of());
        }

        private static void sleep(Duration duration) {
            try {
                Thread.sleep(duration.toMillis());
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
