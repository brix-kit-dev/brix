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
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.CooperativeStickyAssignor;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;

import tools.jackson.databind.ObjectMapper;

import io.runtime.orchestrator.event.ConsumedSubscription;
import io.runtime.orchestrator.event.EventSubscriptionTransport;
import io.runtime.orchestrator.event.ParkedEvent;
import io.runtime.orchestrator.event.SubscriptionDelivery;
import io.runtime.orchestrator.outbox.CanonicalOutboxMessage;

/**
 * Consumes the declared subscriptions from Kafka for the runtime (Kafka design §4.2, §11.2).
 * <p>Each subscription is consumed by its own consumer group from its event type's topic, on a thread of its own. Before
 * that, this thread makes sure that the topic exists, gives the consumer group its start, creates the subscription's
 * compacted parking topic and has it read. What Kafka refuses of one subscription therefore holds back no other
 * (Kafka design §14 K15). Plugins never see any of it.</p>
 */
public final class KafkaEventSubscriptionTransport implements EventSubscriptionTransport, AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(KafkaEventSubscriptionTransport.class);

    /** How long a look at the messages waits for what Kafka tells of the subscriptions; it gives up itself after three. */
    private static final Duration COUNTING = Duration.ofSeconds(2);

    private final KafkaEventBroker broker;
    private final KafkaEventTopics topics;
    private final KafkaEventSettings settings;
    private final Map<String, Object> clientConfigs;
    private final CanonicalEnvelopeCodec envelopes;
    private final KafkaParkingLot parking;
    private final Clock clock;
    private final java.util.function.Supplier<Instant> registeredAt;
    private final java.util.concurrent.atomic.AtomicLong readers = new java.util.concurrent.atomic.AtomicLong();

    /**
     * Creates the transport.
     *
     * @param broker the broker's reachability and topics
     * @param topics resource names
     * @param settings partitions, polling and timeouts
     * @param clientConfigs connection settings every consumer shares, such as the bootstrap servers
     * @param producer writes parking records and tombstones
     * @param objectMapper reads envelopes
     * @param clock consumer clock
     */
    public KafkaEventSubscriptionTransport(
            KafkaEventBroker broker,
            KafkaEventTopics topics,
            KafkaEventSettings settings,
            Map<String, Object> clientConfigs,
            KafkaTemplate<String, String> producer,
            ObjectMapper objectMapper,
            Clock clock) {
        this.broker = Objects.requireNonNull(broker, "broker must not be null");
        this.topics = Objects.requireNonNull(topics, "topics must not be null");
        this.settings = Objects.requireNonNull(settings, "settings must not be null");
        this.clientConfigs = Map.copyOf(Objects.requireNonNull(clientConfigs, "clientConfigs must not be null"));
        this.envelopes = new CanonicalEnvelopeCodec(Objects.requireNonNull(objectMapper, "objectMapper must not be null"));
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.parking = new KafkaParkingLot(producer, topics, () -> new KafkaConsumer<>(readerConfigs()), broker::ends,
            envelopes, settings, clock);
        // A subscription is registered when the host that first runs it starts: everything this host publishes is
        // later, and the minute covers clocks a little apart (Kafka design D32).
        this.registeredAt = () -> Instant.ofEpochMilli(java.lang.management.ManagementFactory.getRuntimeMXBean().getStartTime())
            .minus(Duration.ofMinutes(1));
    }

    @Override
    public boolean ready() {
        return broker.reachable();
    }

    @Override
    public void prepare(Set<String> eventTypes) {
        broker.ensureEventTopics(eventTypes);
    }

    @Override
    public Consumption consume(ConsumedSubscription subscription, SubscriptionDelivery delivery) {
        KafkaSubscriptionConsumer consumer = new KafkaSubscriptionConsumer(subscription, delivery, () -> {
            prepare(subscription);
            return new KafkaConsumer<>(consumerConfigs(subscription));
        }, parking, envelopes, topics.topicOf(subscription), settings.pollTimeout(), clock);
        consumer.start();
        return consumer;
    }

    /** Makes sure Kafka holds what the subscription needs. What is there already stays as it is. */
    void prepare(ConsumedSubscription subscription) {
        if (subscription.command()) {
            broker.ensureCommandTopics(List.of(subscription.eventType()));
        } else {
            broker.ensureEventTopics(List.of(subscription.eventType()));
        }
        // The group first: a parking topic says that its subscription was registered before.
        broker.startGroups(List.of(subscription), registeredAt.get());
        broker.ensureParkingTopics(List.of(subscription));
        parking.watch(subscription);
    }

    @Override
    public Map<String, List<ParkedEvent>> parked(int limit) {
        return parking.list(limit);
    }

    @Override
    public Optional<ParkedEvent> parkedEvent(ConsumedSubscription subscription, String eventId) {
        return parking.find(subscription, eventId);
    }

    @Override
    public Optional<CanonicalOutboxMessage> parkedMessage(ConsumedSubscription subscription, String eventId) {
        return parking.message(subscription, eventId);
    }

    @Override
    public void release(ConsumedSubscription subscription, String eventId) {
        parking.release(subscription, eventId);
    }

    @Override
    public CompletionStage<Map<String, Long>> unfinished(Collection<ConsumedSubscription> subscriptions) {
        Map<String, Long> counts = new ConcurrentHashMap<>();
        CompletableFuture<?>[] answers = subscriptions.stream()
            .map(subscription -> broker.unfinished(subscription).handle((count, failure) -> {
                if (failure != null) {
                    log.debug("event=kafka.unfinished_not_told subscription={}", subscription.name(), failure);
                } else {
                    count.ifPresent(known -> counts.put(subscription.name(), known));
                }
                return null;
            }).toCompletableFuture())
            .toArray(CompletableFuture[]::new);
        // A group or a partition whose broker is slow keeps nobody from what the others have told by then.
        return CompletableFuture.allOf(answers).completeOnTimeout(null, COUNTING.toMillis(), TimeUnit.MILLISECONDS)
            .thenApply(answered -> Map.copyOf(counts));
    }

    @Override
    public Duration retention() {
        return settings.retention();
    }

    @Override
    public void close() {
        parking.close();
    }

    private Map<String, Object> consumerConfigs(ConsumedSubscription subscription) {
        Map<String, Object> configs = new HashMap<>(clientConfigs);
        String group = topics.consumerGroup(subscription);
        configs.put(ConsumerConfig.GROUP_ID_CONFIG, group);
        configs.put(ConsumerConfig.CLIENT_ID_CONFIG, group);
        configs.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
        configs.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        configs.put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, settings.maxPollRecords());
        configs.put(ConsumerConfig.SESSION_TIMEOUT_MS_CONFIG, (int) KafkaSubscriptionConsumer.SESSION_TIMEOUT.toMillis());
        configs.put(ConsumerConfig.HEARTBEAT_INTERVAL_MS_CONFIG, (int) KafkaSubscriptionConsumer.HEARTBEAT.toMillis());
        // When a host joins or leaves, only the partitions that change hands stop. The client's own first choice takes all
        // of them from every host, and what comes to a host waits until it knows what is parked of it.
        configs.put(ConsumerConfig.PARTITION_ASSIGNMENT_STRATEGY_CONFIG, CooperativeStickyAssignor.class.getName());
        configs.put(ConsumerConfig.ALLOW_AUTO_CREATE_TOPICS_CONFIG, false);
        configs.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        configs.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        return configs;
    }

    private Map<String, Object> readerConfigs() {
        Map<String, Object> configs = new HashMap<>(clientConfigs);
        // The reader and whoever reads a record back run at the same time, and a client id names one consumer.
        configs.put(ConsumerConfig.CLIENT_ID_CONFIG, "brix-event-parking-" + readers.incrementAndGet());
        configs.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
        configs.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        configs.put(ConsumerConfig.ALLOW_AUTO_CREATE_TOPICS_CONFIG, false);
        configs.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        configs.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        return configs;
    }
}
