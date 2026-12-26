/*
 * Copyright 2026 Brix Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.apache.kafka.clients.CommonClientConfigs;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.acl.AccessControlEntry;
import org.apache.kafka.common.acl.AclBinding;
import org.apache.kafka.common.acl.AclOperation;
import org.apache.kafka.common.acl.AclPermissionType;
import org.apache.kafka.common.errors.TopicAuthorizationException;
import org.apache.kafka.common.resource.PatternType;
import org.apache.kafka.common.resource.ResourcePattern;
import org.apache.kafka.common.resource.ResourceType;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.EmbeddedKafkaKraftBroker;

import io.runtime.orchestrator.event.ConsumedSubscription;

import tools.jackson.databind.ObjectMapper;

/**
 * Kafka design D32, §14 K15: a new subscription receives what is published from its registration on, not the history
 * the topic retains; a subscription that has a position keeps it.
 */
class KafkaNewSubscriptionStartTest {

    private static final KafkaEventSettings SETTINGS = new KafkaEventSettings(1, (short) 1, (short) 1,
        Duration.ofDays(1), 10, Duration.ofMillis(100), Duration.ofMillis(200), Duration.ofSeconds(10),
        Duration.ofSeconds(10));

    private static final ConsumedSubscription ORDERS =
        new ConsumedSubscription("billing", "order-placed.v1", "OrderPlaced", ConsumedSubscription.EVENT);

    private static EmbeddedKafkaBroker kafka;

    @BeforeAll
    static void startKafka() {
        kafka = new EmbeddedKafkaKraftBroker(1, 3).brokerProperties(Map.of("auto.create.topics.enable", "false",
            "authorizer.class.name", "org.apache.kafka.metadata.authorizer.StandardAuthorizer",
            "allow.everyone.if.no.acl.found", "true"));
        kafka.afterPropertiesSet();
    }

    @AfterAll
    static void stopKafka() {
        kafka.destroy();
    }

    @Test
    void aNewGroupStartsAtItsRegistrationAndAnExistingOneKeepsItsPosition() throws Exception {
        Map<String, Object> client = Map.of(CommonClientConfigs.BOOTSTRAP_SERVERS_CONFIG, kafka.getBrokersAsString());
        KafkaEventTopics topics = new KafkaEventTopics("start-");
        ConsumedSubscription existing =
            new ConsumedSubscription("shipping", "order-placed.v1", "OrderPlaced", ConsumedSubscription.EVENT);
        String topic = topics.eventTopic("OrderPlaced");
        try (KafkaEventBroker broker = new KafkaEventBroker(Admin.create(client), topics, SETTINGS, Clock.systemUTC());
                KafkaProducer<String, String> producer = producer(client)) {
            broker.ensureEventTopics(Set.of("OrderPlaced"));
            producer.send(new ProducerRecord<>(topic, "order-1", "before")).get();
            Thread.sleep(50);
            Instant registeredAt = Instant.now();
            Thread.sleep(50);
            producer.send(new ProducerRecord<>(topic, "order-2", "after")).get();
            try (Admin admin = Admin.create(client)) {
                admin.alterConsumerGroupOffsets(topics.consumerGroup(existing),
                    Map.of(new TopicPartition(topic, 0), new OffsetAndMetadata(0))).all().get();
            }

            broker.startGroups(List.of(ORDERS, existing), registeredAt);

            assertThat(read(topics.consumerGroup(ORDERS), topic, client)).containsExactly("after");
            assertThat(read(topics.consumerGroup(existing), topic, client)).containsExactly("before", "after");
        }
    }

    /** After a topic is created it takes a moment until every broker knows it, longer when there are several. */
    @Test
    void aNewGroupStartsAlsoWhereABrokerDoesNotKnowItsTopicYet() throws Exception {
        Map<String, Object> client = Map.of(CommonClientConfigs.BOOTSTRAP_SERVERS_CONFIG, kafka.getBrokersAsString());
        KafkaEventTopics topics = new KafkaEventTopics("unknown-");
        try (Admin admin = Admin.create(client)) {
            Admin behind = mock(Admin.class, delegatesTo(admin));
            // It is asked for the parking topic first, which does not exist.
            doAnswer(delegatesTo(admin)).doAnswer(call -> admin.describeTopics(List.of("unknown")))
                .doAnswer(delegatesTo(admin)).when(behind).describeTopics(anyCollection());
            doAnswer(call -> admin.alterConsumerGroupOffsets(call.getArgument(0),
                    Map.of(new TopicPartition("unknown", 0), new OffsetAndMetadata(0)))).doAnswer(delegatesTo(admin))
                .when(behind).alterConsumerGroupOffsets(anyString(), any());
            KafkaEventBroker broker = new KafkaEventBroker(behind, topics, SETTINGS, Clock.systemUTC());
            broker.ensureEventTopics(Set.of("OrderPlaced"));

            broker.startGroups(List.of(ORDERS), Instant.now());

            assertThat(position(admin, topics, ORDERS)).isZero();
        }
    }

    /**
     * The broker forgets the position of a group that nobody consumed for seven days (its
     * {@code offsets.retention.minutes}): the subscription of a plugin that no host ran for longer is not a new one.
     */
    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void aSubscriptionWhosePositionTheBrokerForgotGoesOnWithWhatTheTopicStillHolds(CapturedOutput log)
            throws Exception {
        Map<String, Object> client = Map.of(CommonClientConfigs.BOOTSTRAP_SERVERS_CONFIG, kafka.getBrokersAsString());
        KafkaEventTopics topics = new KafkaEventTopics("forgotten-");
        ConsumedSubscription cancellations =
            new ConsumedSubscription("orders", "cancel-order.v1", "orders.cancel", ConsumedSubscription.COMMAND);
        ConsumedSubscription staying =
            new ConsumedSubscription("shipping", "order-placed.v1", "OrderPlaced", ConsumedSubscription.EVENT);
        ConsumedSubscription newcomer =
            new ConsumedSubscription("auditing", "order-placed.v1", "OrderPlaced", ConsumedSubscription.EVENT);
        String placed = topics.topicOf(ORDERS);
        String cancelled = topics.topicOf(cancellations);
        long longAgo = Instant.now().minus(Duration.ofHours(2)).toEpochMilli();
        try (Admin admin = Admin.create(client); KafkaProducer<String, String> producer = producer(client)) {
            admin.createTopics(List.of(new NewTopic(placed, 1, (short) 1), new NewTopic(cancelled, 1, (short) 1))).all()
                .get();
            producer.send(new ProducerRecord<>(placed, 0, longAgo, "order-1", "before")).get();
            producer.send(new ProducerRecord<>(cancelled, 0, longAgo, "order-1", "before")).get();

            aHostThatRuns(topics, client, ORDERS, cancellations, staying);
            for (ConsumedSubscription subscription : List.of(ORDERS, cancellations, staying)) {
                assertThat(position(admin, topics, subscription)).as("a new subscription gets no history").isEqualTo(1);
            }

            admin.deleteConsumerGroups(List.of(topics.consumerGroup(ORDERS), topics.consumerGroup(cancellations))).all()
                .get();
            producer.send(new ProducerRecord<>(placed, 0, longAgo, "order-2", "meanwhile")).get();
            aHostThatRuns(topics, client, ORDERS, cancellations, staying, newcomer);

            assertThat(position(admin, topics, ORDERS)).isZero();
            assertThat(position(admin, topics, cancellations)).as("the provider of a command too").isZero();
            assertThat(position(admin, topics, staying)).as("one that has its position keeps it").isEqualTo(1);
            assertThat(position(admin, topics, newcomer)).as("a new subscription gets no history").isEqualTo(2);
            assertThat(log).contains("event=kafka.group_position_lost group=" + topics.consumerGroup(ORDERS) + " topic="
                + placed + " offsets=[0]");
        }
    }

    /**
     * A host without the right to see the parking topic cannot tell whether the subscription was registered before. Taken
     * for a new one, it would skip all that waits for it.
     */
    @Test
    void aSubscriptionWhoseParkingTopicTheHostMayNotSeeIsNotTakenForANewOne() throws Exception {
        Map<String, Object> client = Map.of(CommonClientConfigs.BOOTSTRAP_SERVERS_CONFIG, kafka.getBrokersAsString());
        KafkaEventTopics topics = new KafkaEventTopics("unseen-");
        AclBinding anothers = new AclBinding(
            new ResourcePattern(ResourceType.TOPIC, topics.parkingTopic(ORDERS), PatternType.LITERAL),
            new AccessControlEntry("User:another", "*", AclOperation.ALL, AclPermissionType.ALLOW));
        try (Admin admin = Admin.create(client); KafkaProducer<String, String> producer = producer(client)) {
            aHostThatRuns(topics, client, ORDERS);
            admin.deleteConsumerGroups(List.of(topics.consumerGroup(ORDERS))).all().get();
            producer.send(new ProducerRecord<>(topics.topicOf(ORDERS), 0,
                Instant.now().minus(Duration.ofHours(2)).toEpochMilli(), "order-1", "waiting")).get();
            admin.createAcls(List.of(anothers)).all().get();

            assertThatThrownBy(() -> aHostThatRuns(topics, client, ORDERS)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("parking topic " + topics.parkingTopic(ORDERS))
                .hasRootCauseInstanceOf(TopicAuthorizationException.class);

            assertThat(admin.listConsumerGroupOffsets(topics.consumerGroup(ORDERS)).partitionsToOffsetAndMetadata().get())
                .isEmpty();
            admin.deleteAcls(List.of(anothers.toFilter())).all().get();
            aHostThatRuns(topics, client, ORDERS);
            assertThat(position(admin, topics, ORDERS)).isZero();
        }
    }

    /** Of two hosts that bring a new subscription at the same time, the quicker one gives its group the start. */
    @Test
    void aGroupThatAnotherHostHasJoinedMeanwhileIsLeftToIt() throws Exception {
        Map<String, Object> client = Map.of(CommonClientConfigs.BOOTSTRAP_SERVERS_CONFIG, kafka.getBrokersAsString());
        KafkaEventTopics topics = new KafkaEventTopics("joined-");
        String topic = topics.topicOf(ORDERS);
        try (KafkaEventBroker broker = new KafkaEventBroker(Admin.create(client), topics, SETTINGS, Clock.systemUTC());
                Admin admin = Admin.create(client);
                KafkaConsumer<String, String> another = consumer(topics.consumerGroup(ORDERS), client)) {
            broker.ensureEventTopics(Set.of("OrderPlaced"));
            another.subscribe(List.of(topic));
            long until = System.nanoTime() + Duration.ofSeconds(30).toNanos();
            while (another.assignment().isEmpty() && System.nanoTime() < until) {
                another.poll(Duration.ofMillis(100));
            }
            assertThat(another.assignment()).hasSize(1);

            broker.startGroups(List.of(ORDERS), Instant.now());

            assertThat(admin.listConsumerGroupOffsets(topics.consumerGroup(ORDERS)).partitionsToOffsetAndMetadata().get())
                .as("its position is what its members make it").isEmpty();
        }
    }

    /** Prepares the subscriptions as a host that starts does. */
    private static void aHostThatRuns(KafkaEventTopics topics, Map<String, Object> client,
            ConsumedSubscription... subscriptions) {
        DefaultKafkaProducerFactory<String, String> producers = new DefaultKafkaProducerFactory<>(client,
            new StringSerializer(), new StringSerializer());
        try (KafkaEventBroker broker = new KafkaEventBroker(Admin.create(client), topics, SETTINGS, Clock.systemUTC());
                KafkaEventSubscriptionTransport host = new KafkaEventSubscriptionTransport(broker, topics, SETTINGS,
                    client, new KafkaTemplate<>(producers), new ObjectMapper(), Clock.systemUTC())) {
            List.of(subscriptions).forEach(host::prepare);
        } finally {
            producers.destroy();
        }
    }

    private static long position(Admin admin, KafkaEventTopics topics, ConsumedSubscription subscription)
            throws Exception {
        return admin.listConsumerGroupOffsets(topics.consumerGroup(subscription)).partitionsToOffsetAndMetadata().get()
            .get(new TopicPartition(topics.topicOf(subscription), 0)).offset();
    }

    private static KafkaProducer<String, String> producer(Map<String, Object> client) {
        Map<String, Object> configs = new HashMap<>(client);
        configs.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        configs.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        return new KafkaProducer<>(configs);
    }

    private static KafkaConsumer<String, String> consumer(String group, Map<String, Object> client) {
        Map<String, Object> configs = new HashMap<>(client);
        configs.put(ConsumerConfig.GROUP_ID_CONFIG, group);
        configs.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
        configs.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        configs.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        configs.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        return new KafkaConsumer<>(configs);
    }

    private static List<String> read(String group, String topic, Map<String, Object> client) {
        List<String> values = new ArrayList<>();
        try (KafkaConsumer<String, String> consumer = consumer(group, client)) {
            consumer.subscribe(List.of(topic));
            long until = System.currentTimeMillis() + 10_000;
            while (System.currentTimeMillis() < until && values.size() < 2) {
                for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofMillis(200))) {
                    values.add(record.value());
                }
            }
        }
        return values;
    }
}
