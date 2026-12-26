/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.kafka;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.function.Supplier;

import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.springframework.kafka.core.KafkaTemplate;

import io.infra.adapter.kafka.ParkingTopic.Parked;
import io.runtime.orchestrator.event.ConsumedSubscription;
import io.runtime.orchestrator.event.ParkedEvent;
import io.runtime.orchestrator.outbox.CanonicalOutboxMessage;

/**
 * The parking topics of the subscriptions (Kafka design D20, §11.2; root BRX-RS-MESSAGE-028).
 * <p>Parking a record writes the record as it was received to the subscription's parking topic, keyed by its
 * event id, with headers that say why, after how many attempts, when, and where the record was. Releasing
 * writes a tombstone for the key. The parking topics are compacted, so a parked record stays until it is
 * released, however long that takes. A reader started with the subscriptions reads every parking topic from
 * the beginning and keeps what is parked now ({@link KafkaParkingReader}, {@link ParkingTopic}); each host instance
 * reads the topics, so all see the same.</p>
 * <p>The topic holds the payloads, and the hosts keep only what they list and where each record is, so a host's heap
 * grows with how many records are parked, not with how large they are (Kafka design D20; standard-link plan D88).
 * Delivering an event again reads its record back from the topic. A record's offset holds while it is the latest of its
 * key, which is what compaction keeps.</p>
 * <p>Until a host has read a topic up to where it ended when it started reading, it does not know what is parked there,
 * and it says so instead of answering that nothing is (root BRX-RS-RESILIENCE-005; standard-link plan D89). A topic that
 * cannot be read any more is read again from the beginning, with the same effect; the other topics are not affected.</p>
 * <p>A subscription's partition that comes to this host starts once the host knows what is parked of it ({@link #look}):
 * a parked record is not delivered again, though its position may not have been kept (waits and connections design
 * §3.2).</p>
 */
final class KafkaParkingLot implements AutoCloseable {

    static final String CODE = "parked.code";
    static final String ATTEMPTS = "parked.attempts";
    static final String PARKED_AT = "parked.at";
    static final String SOURCE = "parked.source";
    static final String EVENT_TYPE = "eventType";

    /** Records read back at once: each takes a consumer of its own. */
    static final int READS_AT_ONCE = 4;

    private final KafkaTemplate<String, String> producer;
    private final KafkaEventTopics topics;
    private final Supplier<Consumer<String, String>> readers;
    private final Function<String, CompletionStage<Map<TopicPartition, Long>>> ends;
    private final CanonicalEnvelopeCodec envelopes;
    private final KafkaEventSettings settings;
    private final Clock clock;
    private final Semaphore reads = new Semaphore(READS_AT_ONCE);
    /** By the subscriptions' names; {@code null} until {@link #watch}. */
    private volatile Map<String, ParkingTopic> watched;
    private volatile KafkaParkingReader reader;

    KafkaParkingLot(
            KafkaTemplate<String, String> producer,
            KafkaEventTopics topics,
            Supplier<Consumer<String, String>> readers,
            Function<String, CompletionStage<Map<TopicPartition, Long>>> ends,
            CanonicalEnvelopeCodec envelopes,
            KafkaEventSettings settings,
            Clock clock) {
        this.producer = Objects.requireNonNull(producer, "producer must not be null");
        this.topics = Objects.requireNonNull(topics, "topics must not be null");
        this.readers = Objects.requireNonNull(readers, "readers must not be null");
        this.ends = Objects.requireNonNull(ends, "ends must not be null");
        this.envelopes = Objects.requireNonNull(envelopes, "envelopes must not be null");
        this.settings = Objects.requireNonNull(settings, "settings must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    /**
     * Starts reading the parking topics of these subscriptions from the beginning; later calls do nothing.
     *
     * @param subscriptions the subscriptions, whose parking topics exist
     */
    synchronized void watch(List<ConsumedSubscription> subscriptions) {
        if (watched != null) {
            return;
        }
        Map<String, ParkingTopic> all = new TreeMap<>();
        subscriptions.forEach(subscription ->
            all.put(subscription.name(), new ParkingTopic(subscription, topics.parkingTopic(subscription))));
        reader = new KafkaParkingReader(all.values(), readers, ends, this::apply, settings.pollTimeout());
        watched = all;
        if (!all.isEmpty()) {
            reader.start();
        }
    }

    /**
     * Looks at what a subscription has parked by now, for partitions that have come to this host.
     *
     * @param subscription the subscription, which is watched
     * @return the look, which says when this host knows
     */
    KafkaParkingReader.Look look(ConsumedSubscription subscription) {
        return reader.look(watched.get(subscription.name()));
    }

    /**
     * Whether a record is parked, by the list this host has in hand.
     *
     * @param subscription the subscription
     * @param record the record as received
     * @param message the event, or {@code null} when the record is not an event envelope
     * @return whether it is
     */
    boolean isParked(ConsumedSubscription subscription, ConsumerRecord<String, String> record, CanonicalOutboxMessage message) {
        return watched.get(subscription.name()).isParked(message == null ? source(record) : message.eventId());
    }

    /**
     * How long this host has not been able to follow a subscription's parking topic.
     *
     * @param subscription the subscription, which is watched
     * @return the time, zero while it follows it
     */
    Duration unreadFor(ConsumedSubscription subscription) {
        return watched.get(subscription.name()).unreadFor();
    }

    /**
     * Parks a record of a subscription.
     *
     * @param subscription the subscription
     * @param record the record as received
     * @param message the event, or {@code null} when the record is not an event envelope
     * @param errorCode why it is parked
     * @param attempts deliveries tried
     * @return the id it is parked under: the event id, or where the record was
     * @throws IllegalStateException when the broker did not take the parking record
     */
    String park(ConsumedSubscription subscription, ConsumerRecord<String, String> record, CanonicalOutboxMessage message,
            String errorCode, int attempts) {
        String source = source(record);
        String eventId = message == null ? source : message.eventId();
        String eventType = message == null ? null : message.messageType();
        OffsetDateTime parkedAt = OffsetDateTime.now(clock);
        RecordHeaders headers = new RecordHeaders();
        add(headers, CODE, errorCode);
        add(headers, ATTEMPTS, String.valueOf(attempts));
        add(headers, PARKED_AT, parkedAt.toString());
        add(headers, SOURCE, source);
        add(headers, EVENT_TYPE, eventType);
        // A record without a value is parked with an empty one: a null value is the parking topic's tombstone, which
        // every host would read as a release.
        String value = record.value() == null ? "" : record.value();
        RecordMetadata written = send(new ProducerRecord<>(topics.parkingTopic(subscription), null, eventId, value, headers));
        String producerPluginId = message == null ? null : message.producerPluginId();
        Long tenantId = message == null ? null : message.tenantId();
        topic(subscription).ifPresent(topic -> topic.add(new Parked(new ParkedEvent(subscription.name(), eventId, eventType,
            errorCode, attempts, parkedAt, source, producerPluginId, tenantId), written.partition(), written.offset())));
        return eventId;
    }

    /**
     * Releases a parked event: writes its tombstone. This host stops listing it at once, but a reader that has not got past
     * the event's record yet lists it again until it reads the tombstone, as any other host does.
     *
     * @param subscription the subscription
     * @param eventId the id it is parked under
     * @throws IllegalStateException when the broker did not take the tombstone
     */
    void release(ConsumedSubscription subscription, String eventId) {
        send(new ProducerRecord<>(topics.parkingTopic(subscription), eventId, null));
        topic(subscription).ifPresent(topic -> topic.remove(eventId));
    }

    /**
     * Lists the parked events.
     *
     * @param limit most events listed per subscription
     * @return the earliest parked events by subscription; one whose topic this host has not read is left out
     * @throws IllegalStateException while this host has read none of the topics
     */
    Map<String, List<ParkedEvent>> list(int limit) {
        Map<String, ParkingTopic> all = watched;
        Map<String, List<ParkedEvent>> listed = new TreeMap<>();
        if (all != null) {
            all.forEach((subscription, topic) -> topic.all().ifPresent(events -> listed.put(subscription, events.stream()
                .map(Parked::event)
                .sorted(Comparator.comparing(ParkedEvent::parkedAt))
                .limit(limit)
                .toList())));
        }
        if (all == null || listed.isEmpty() && !all.isEmpty()) {
            throw new IllegalStateException("This host has not read the parking topics yet");
        }
        return listed;
    }

    /**
     * Finds a parked event.
     *
     * @param subscription the subscription
     * @param eventId the id it is parked under
     * @return the event, or empty when none is parked with this id
     * @throws IllegalStateException while this host does not know what is parked
     */
    Optional<ParkedEvent> find(ConsumedSubscription subscription, String eventId) {
        return parked(subscription, eventId).map(Parked::event);
    }

    /**
     * Reads a parked event back from its topic.
     *
     * @param subscription the subscription
     * @param eventId the id it is parked under
     * @return the event, or empty when none is parked with this id or the record is not an event envelope
     * @throws RuntimeException when the broker does not give the record back now; the event stays parked
     */
    Optional<CanonicalOutboxMessage> message(ConsumedSubscription subscription, String eventId) {
        return parked(subscription, eventId).flatMap(event -> envelope(stored(subscription, eventId, event)));
    }

    @Override
    public void close() {
        KafkaParkingReader reading = reader;
        if (reading != null) {
            reading.close();
        }
    }

    private Optional<ParkingTopic> topic(ConsumedSubscription subscription) {
        Map<String, ParkingTopic> all = watched;
        return all == null ? Optional.empty() : Optional.ofNullable(all.get(subscription.name()));
    }

    private Optional<Parked> parked(ConsumedSubscription subscription, String eventId) {
        return topic(subscription)
            .orElseThrow(() -> new IllegalStateException("This host has not read the parking topics yet"))
            .find(eventId);
    }

    /** Where the broker holds the record: the id of one that is no message. */
    private static String source(ConsumerRecord<String, String> record) {
        return record.topic() + "-" + record.partition() + "@" + record.offset();
    }

    /** Reads a record back at its offset, within the admin timeout, on a consumer of its own. */
    private String stored(ConsumedSubscription subscription, String eventId, Parked parked) {
        long deadline = System.nanoTime() + settings.adminTimeout().toNanos();
        try {
            if (!reads.tryAcquire(settings.adminTimeout().toMillis(), TimeUnit.MILLISECONDS)) {
                throw new IllegalStateException("Too many parked records are being read back");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting to read back " + eventId, interrupted);
        }
        try {
            return stored(new TopicPartition(topics.parkingTopic(subscription), parked.partition()), parked.offset(), eventId,
                deadline);
        } finally {
            reads.release();
        }
    }

    private String stored(TopicPartition partition, long offset, String eventId, long deadline) {
        try (Consumer<String, String> consumer = readers.get()) {
            consumer.assign(List.of(partition));
            consumer.seek(partition, offset);
            while (System.nanoTime() < deadline) {
                for (ConsumerRecord<String, String> record : consumer.poll(settings.pollTimeout()).records(partition)) {
                    if (record.offset() == offset && eventId.equals(record.key())) {
                        return record.value();
                    }
                    // Another record stands there: compaction removed this one, and this host has not read yet what
                    // replaced it. Asking again answers from the record that did.
                    throw new IllegalStateException("The parked record of " + eventId + " has moved");
                }
            }
        }
        throw new IllegalStateException("Kafka did not give back the parked record of " + eventId);
    }

    private Optional<CanonicalOutboxMessage> envelope(String value) {
        try {
            return Optional.of(envelopes.read(value));
        } catch (IllegalArgumentException notAnEnvelope) {
            return Optional.empty();
        }
    }

    /** Takes a record of a parking topic, as the reader has read it. */
    private void apply(ParkingTopic topic, ConsumerRecord<String, String> record) {
        if (record.key() == null) {
            return;
        }
        if (record.value() == null) {
            topic.read(record.key(), null);
            return;
        }
        // The value is read here and let go: a host keeps who sent the event, so that a status query reads no record.
        Optional<CanonicalOutboxMessage> message = envelope(record.value());
        topic.read(record.key(), new Parked(new ParkedEvent(topic.subscription().name(), record.key(),
            header(record, EVENT_TYPE), header(record, CODE), attempts(header(record, ATTEMPTS)),
            parkedAt(header(record, PARKED_AT), record.timestamp()), header(record, SOURCE),
            message.map(CanonicalOutboxMessage::producerPluginId).orElse(null),
            message.map(CanonicalOutboxMessage::tenantId).orElse(null)), record.partition(), record.offset()));
    }

    private RecordMetadata send(ProducerRecord<String, String> record) {
        try {
            return producer.send(record).get(settings.sendTimeout().toMillis(), TimeUnit.MILLISECONDS).getRecordMetadata();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while writing to " + record.topic(), interrupted);
        } catch (ExecutionException | TimeoutException failure) {
            throw new IllegalStateException("Kafka did not take the record for " + record.topic(),
                failure.getCause() == null ? failure : failure.getCause());
        }
    }

    private static void add(RecordHeaders headers, String key, String value) {
        if (value != null) {
            headers.add(key, value.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static String header(ConsumerRecord<String, String> record, String key) {
        Header header = record.headers().lastHeader(key);
        return header == null || header.value() == null ? null : new String(header.value(), StandardCharsets.UTF_8);
    }

    private static int attempts(String value) {
        try {
            return value == null ? 0 : Integer.parseInt(value);
        } catch (NumberFormatException unreadable) {
            return 0;
        }
    }

    private static OffsetDateTime parkedAt(String value, long timestamp) {
        try {
            return value == null
                ? OffsetDateTime.ofInstant(Instant.ofEpochMilli(timestamp), ZoneOffset.UTC)
                : OffsetDateTime.parse(value);
        } catch (DateTimeParseException unreadable) {
            return OffsetDateTime.ofInstant(Instant.ofEpochMilli(timestamp), ZoneOffset.UTC);
        }
    }
}
