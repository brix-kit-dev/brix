/*
 * Copyright 2026 Infrastructure Adapters Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import org.apache.kafka.clients.CommonClientConfigs;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.ConsumerGroupDescription;
import org.apache.kafka.clients.admin.ListConsumerGroupOffsetsResult;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.admin.RecordsToDelete;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.internals.KafkaFutureImpl;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.EmbeddedKafkaKraftBroker;

import tools.jackson.databind.ObjectMapper;

import io.runtime.orchestrator.event.ConsumedSubscription;

/**
 * How many messages a subscription has not finished, for the operational message view: Kafka tells it without anyone
 * joining the group or moving it (root BRX-RS-HOST-025 item 3).
 */
class KafkaUnfinishedMessagesTest {

    private static final KafkaEventSettings SETTINGS = new KafkaEventSettings(3, (short) 1, (short) 1,
        Duration.ofDays(1), 10, Duration.ofMillis(100), Duration.ofMillis(200), Duration.ofSeconds(10),
        Duration.ofSeconds(10));

    private static final ConsumedSubscription ORDERS =
        new ConsumedSubscription("billing", "order-placed.v1", "OrderPlaced", ConsumedSubscription.EVENT);
    private static final ConsumedSubscription CANCELLATIONS =
        new ConsumedSubscription("orders", "cancel-order.v1", "orders.cancel", ConsumedSubscription.COMMAND);

    private static EmbeddedKafkaBroker kafka;

    @BeforeAll
    static void startKafka() {
        kafka = new EmbeddedKafkaKraftBroker(1, 3).brokerProperties(Map.of("auto.create.topics.enable", "false"));
        kafka.afterPropertiesSet();
    }

    @AfterAll
    static void stopKafka() {
        kafka.destroy();
    }

    @Test
    void theRecordsAfterAGroupsPositionsAreCountedAndTheGroupStaysWhereItIs() throws Exception {
        KafkaEventTopics topics = new KafkaEventTopics("counted-");
        String group = topics.consumerGroup(ORDERS);
        try (Admin admin = Admin.create(client()); Host host = new Host(topics, client())) {
            send(admin, topics.topicOf(ORDERS), 5, 4, 3);
            send(admin, topics.topicOf(CANCELLATIONS), 2, 0, 0);
            stand(admin, topics, ORDERS, 2L, 4L, 0L);
            stand(admin, topics, CANCELLATIONS, 0L, 0L, 0L);
            Map<TopicPartition, OffsetAndMetadata> before = positions(admin, group);

            assertThat(host.unfinished(ORDERS, CANCELLATIONS))
                .containsOnly(Map.entry(ORDERS.name(), 3L + 0 + 3), Map.entry(CANCELLATIONS.name(), 2L));

            assertThat(positions(admin, group)).isEqualTo(before);
            ConsumerGroupDescription described = admin.describeConsumerGroups(List.of(group)).all().get().get(group);
            assertThat(described.members()).as("nobody joined it").isEmpty();
        }
    }

    @Test
    void whatTheTopicNoLongerHoldsIsNotWaitedForAndAPartitionWithoutAPositionStartsAtItsOldestRecord() throws Exception {
        KafkaEventTopics topics = new KafkaEventTopics("expired-");
        String topic = topics.topicOf(ORDERS);
        try (Admin admin = Admin.create(client()); Host host = new Host(topics, client())) {
            send(admin, topic, 5, 5, 5);
            // The first partition's position lies before what is left; the second has none; the third is at its end.
            admin.alterConsumerGroupOffsets(topics.consumerGroup(ORDERS), Map.of(
                new TopicPartition(topic, 0), new OffsetAndMetadata(1),
                new TopicPartition(topic, 2), new OffsetAndMetadata(5))).all().get();
            admin.deleteRecords(Map.of(
                new TopicPartition(topic, 0), RecordsToDelete.beforeOffset(3),
                new TopicPartition(topic, 1), RecordsToDelete.beforeOffset(1))).all().get();

            assertThat(host.unfinished(ORDERS)).containsOnly(Map.entry(ORDERS.name(), 2L + 4 + 0));
        }
    }

    @Test
    void ofAGroupWithoutAPositionAndOfATopicThatIsNotThereNothingIsTold() throws Exception {
        KafkaEventTopics topics = new KafkaEventTopics("untold-");
        ConsumedSubscription unplaced =
            new ConsumedSubscription("shipping", "order-placed.v1", "OrderPlaced", ConsumedSubscription.EVENT);
        try (Admin admin = Admin.create(client()); Host host = new Host(topics, client())) {
            send(admin, topics.topicOf(ORDERS), 1, 1, 1);
            stand(admin, topics, ORDERS, 0L, 0L, 0L);

            assertThat(host.unfinished(unplaced, CANCELLATIONS, ORDERS)).as("not 0, which would be good news")
                .containsOnly(Map.entry(ORDERS.name(), 3L));
        }
    }

    @Test
    @DisplayName("A group whose broker does not answer keeps nobody from what is known of the others")
    void oneThatIsNotToldInTimeIsLeftOutAlone() throws Exception {
        KafkaEventTopics topics = new KafkaEventTopics("slow-");
        try (Admin admin = Admin.create(client());
                Host host = new Host(topics, client(), silentAbout(topics.consumerGroup(CANCELLATIONS)))) {
            send(admin, topics.topicOf(ORDERS), 1, 1, 1);
            send(admin, topics.topicOf(CANCELLATIONS), 1, 0, 0);
            stand(admin, topics, ORDERS, 0L, 0L, 0L);
            stand(admin, topics, CANCELLATIONS, 0L, 0L, 0L);
            long began = System.nanoTime();

            assertThat(host.unfinished(ORDERS, CANCELLATIONS)).containsOnly(Map.entry(ORDERS.name(), 3L));
            assertThat(Duration.ofNanos(System.nanoTime() - began)).as("a look has three seconds for it")
                .isLessThan(Duration.ofMillis(2900));
        }
    }

    /** A broker's admin client that never tells where one group stands. */
    private static Admin silentAbout(String group) {
        Admin real = Admin.create(client());
        ListConsumerGroupOffsetsResult never = mock(ListConsumerGroupOffsetsResult.class);
        when(never.partitionsToOffsetAndMetadata()).thenReturn(new KafkaFutureImpl<>());
        Admin silent = mock(Admin.class, delegatesTo(real));
        doReturn(never).when(silent).listConsumerGroupOffsets(eq(group), any());
        return silent;
    }

    @Test
    void withoutABrokerNothingIsToldAndNobodyWaitsForLong() throws Exception {
        long began = System.nanoTime();
        Host host = new Host(new KafkaEventTopics("gone-"),
            Map.of(CommonClientConfigs.BOOTSTRAP_SERVERS_CONFIG, "127.0.0.1:1"));
        try (host) {
            assertThat(host.unfinished(ORDERS, CANCELLATIONS)).isEmpty();
            assertThat(Duration.ofNanos(System.nanoTime() - began)).isLessThan(Duration.ofSeconds(6));
        }
        assertThat(host.unfinished(ORDERS)).as("a host that is ending").isEmpty();
    }

    private static Map<String, Object> client() {
        return Map.of(CommonClientConfigs.BOOTSTRAP_SERVERS_CONFIG, kafka.getBrokersAsString());
    }

    /** Creates the topic with so many records in each of its partitions. */
    private static void send(Admin admin, String topic, int... records) throws Exception {
        admin.createTopics(List.of(new NewTopic(topic, records.length, (short) 1))).all().get();
        Map<String, Object> configs = new HashMap<>(client());
        configs.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        configs.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        try (KafkaProducer<String, String> producer = new KafkaProducer<>(configs)) {
            for (int partition = 0; partition < records.length; partition++) {
                for (int each = 0; each < records[partition]; each++) {
                    producer.send(new ProducerRecord<>(topic, partition, "key", "{}")).get();
                }
            }
        }
    }

    private static void stand(Admin admin, KafkaEventTopics topics, ConsumedSubscription subscription, long... offsets)
            throws Exception {
        Map<TopicPartition, OffsetAndMetadata> positions = new HashMap<>();
        for (int partition = 0; partition < offsets.length; partition++) {
            positions.put(new TopicPartition(topics.topicOf(subscription), partition),
                new OffsetAndMetadata(offsets[partition]));
        }
        admin.alterConsumerGroupOffsets(topics.consumerGroup(subscription), positions).all().get();
    }

    private static Map<TopicPartition, OffsetAndMetadata> positions(Admin admin, String group) throws Exception {
        return admin.listConsumerGroupOffsets(group).partitionsToOffsetAndMetadata().get();
    }

    /** A host's transport, which prepares and consumes nothing here. */
    private static final class Host implements AutoCloseable {

        private final DefaultKafkaProducerFactory<String, String> producers;
        private final KafkaEventBroker broker;
        private final KafkaEventSubscriptionTransport transport;

        Host(KafkaEventTopics topics, Map<String, Object> client) {
            this(topics, client, Admin.create(client));
        }

        Host(KafkaEventTopics topics, Map<String, Object> client, Admin admin) {
            producers = new DefaultKafkaProducerFactory<>(client, new StringSerializer(), new StringSerializer());
            broker = new KafkaEventBroker(admin, topics, SETTINGS, Clock.systemUTC());
            transport = new KafkaEventSubscriptionTransport(broker, topics, SETTINGS, client,
                new KafkaTemplate<>(producers), new ObjectMapper(), Clock.systemUTC());
        }

        Map<String, Long> unfinished(ConsumedSubscription... subscriptions) throws Exception {
            return transport.unfinished(List.of(subscriptions)).toCompletableFuture().get(20, TimeUnit.SECONDS);
        }

        @Override
        public void close() {
            transport.close();
            broker.close();
            producers.destroy();
        }
    }
}
