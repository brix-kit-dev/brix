/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.kafka;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.time.Clock;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.apache.kafka.clients.CommonClientConfigs;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.EmbeddedKafkaKraftBroker;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.cfg.DateTimeFeature;
import tools.jackson.databind.json.JsonMapper;

import io.runtime.orchestrator.event.ConsumedSubscription;
import io.runtime.orchestrator.event.EventDelivery;
import io.runtime.orchestrator.event.EventSubscriptionGroup;
import io.runtime.orchestrator.event.EventSubscriptionMetricsFactory;
import io.runtime.orchestrator.event.EventSubscriptionTransport;
import io.runtime.orchestrator.event.EventsEndpoint;
import io.runtime.orchestrator.event.ParkedEvent;
import io.runtime.orchestrator.event.conformance.ConformanceWorld;
import io.runtime.orchestrator.event.conformance.EventTransportConformance;
import io.runtime.orchestrator.outbox.CanonicalOutboxMessage;
import io.runtime.orchestrator.outbox.OutboxRelay;
import io.runtime.orchestrator.outbox.OutboxRelayManagedResource;
import io.runtime.orchestrator.outbox.OutboxRelayMetrics;
import io.runtime.orchestrator.outbox.OutboxRelayProperties;
import io.runtime.orchestrator.outbox.OutboxTransport;
import io.runtime.sdk.command.CommandStatus;

/**
 * Kafka passes the transport conformance suite (Kafka design §4.6, §11.2): the relay sends each event to its
 * topic, the subscription's consumer group receives it, and the delivery core hands it to the subscriber.
 * The broker is an embedded single-node KRaft cluster that creates no topic by itself; each test uses its
 * own topic prefix, so no test sees another's topics or groups.
 */
class KafkaTransportConformanceTest extends EventTransportConformance {

    private static EmbeddedKafkaBroker kafka;

    @BeforeAll
    static void startKafka() {
        kafka = new EmbeddedKafkaKraftBroker(1, 3).brokerProperties(Map.of(
            "auto.create.topics.enable", "false",
            "group.initial.rebalance.delay.ms", "0"));
        kafka.afterPropertiesSet();
    }

    @AfterAll
    static void stopKafka() {
        kafka.destroy();
    }

    @Override
    protected Duration settleTime() {
        return Duration.ofSeconds(1);
    }

    private KafkaHarness current;

    @Override
    protected Harness harness(ConformanceWorld world) {
        current = new KafkaHarness(world, "t" + UUID.randomUUID().toString().substring(0, 8) + "-");
        return current;
    }

    @Test
    void aSecondHostJoiningAndLeavingTheGroupNeitherLosesNorDoublesAnEvent() {
        // Kafka design §14 K25: when a host joins or leaves, the group rebalances and partitions move between the
        // hosts' consumers. A record that was in flight may arrive at its new owner again; its inbox skips it. No
        // event is lost, none takes effect twice, and each key keeps its order.
        current.start();
        for (int i = 1; i <= 10; i++) {
            world.publish("event-" + i, "member-" + (i % 5), ConformanceWorld.TENANT, i);
        }
        current.startAnotherHost();
        for (int i = 11; i <= 20; i++) {
            world.publish("event-" + i, "member-" + (i % 5), ConformanceWorld.TENANT, i);
        }
        await("the first twenty are handled", () -> world.handledIds().size() == 20);

        current.stopAnotherHost();
        for (int i = 21; i <= 30; i++) {
            world.publish("event-" + i, "member-" + (i % 5), ConformanceWorld.TENANT, i);
        }
        await("all thirty are handled", () -> world.handledIds().size() == 30);
        settle();

        assertEquals(30, Set.copyOf(world.handledIds()).size());
        for (int key = 0; key < 5; key++) {
            int k = key;
            List<Long> order = world.handled().stream().map(ConformanceWorld.Handled::memberId)
                .filter(member -> member % 5 == k).toList();
            assertEquals(order.stream().sorted().toList(), order, "the events of member-" + k + " in order");
        }
    }

    @Test
    void aHostGoesOnWithThePartitionsItKeepsWhenAnotherOneJoinsAlsoWhileItCannotReadAParkingTopic() {
        // Waits and connections design §3.2: what comes to a host waits until it knows what is parked of it. A host that
        // joins must therefore not take from the others, for a moment, all they have.
        current.start();
        for (int i = 1; i <= 10; i++) {
            world.publish("event-" + i, "member-" + i, ConformanceWorld.TENANT, i);
        }
        await("the first ten are handled", () -> world.handledIds().size() == 10);

        current.toldWhereTopicsEnd(false);
        current.startAnotherHost();
        await("both hosts have partitions", () -> current.membersWithPartitions() == 2);
        for (int i = 11; i <= 40; i++) {
            world.publish("event-" + i, "member-" + i, ConformanceWorld.TENANT, i);
        }

        await("all are handled", () -> world.handledIds().size() == 40);
        assertEquals(40, Set.copyOf(world.handledIds()).size());
        current.toldWhereTopicsEnd(true);
        current.stopAnotherHost();
    }

    @Test
    void anEventParkedWhileTwoHostsRunIsListedOnBothAndTheSecondDeliversIt() {
        // Standard-link plan, Kafka item 2: each host reads the parking topic, keeps where the records are, and reads
        // a record back from the topic. Which host's consumer parked the event makes no difference.
        world.failing(true);
        world.publish("event-1", "member-1", ConformanceWorld.TENANT, 1);
        current.start();
        current.startAnotherHost();

        await("both hosts list it", () -> current.parkedHere().equals(List.of("event-1"))
            && current.parkedOnTheOtherHost().equals(List.of("event-1")));
        world.failing(false);
        assertTrue(current.replayOnTheOtherHost("event-1"));

        await("neither host lists it", () -> current.parkedHere().isEmpty() && current.parkedOnTheOtherHost().isEmpty());
        assertEquals(List.of("event-1"), world.handledIds());
        current.stopAnotherHost();
    }

    @Test
    void aHostStartedAfterAnEventWasParkedListsItAndDeliversIt() {
        world.failing(true);
        world.publish("event-1", "member-1", ConformanceWorld.TENANT, 1);
        current.start();
        await("it is parked", () -> current.parkedHere().equals(List.of("event-1")));
        world.failing(false);

        current.startAnotherHost();

        await("the new host read the parking topic", () -> current.parkedOnTheOtherHost().equals(List.of("event-1")));
        assertTrue(current.replayOnTheOtherHost("event-1"));
        await("it is delivered", () -> world.handledIds().equals(List.of("event-1")));
        current.stopAnotherHost();
    }

    @Test
    void aSubscriptionThatLostItsPositionHandlesOnlyWhatNobodyDealtWith() throws Exception {
        // Kafka design D32: the broker forgets the position of a group that nobody consumed for seven days, and the
        // subscription reads its topic again from the oldest record. Its inbox skips what it handled and what an
        // operator discarded. What is still parked is skipped too: it is an operator's now (waits and connections
        // design §3.2).
        world.publish("event-1", "member-1", ConformanceWorld.TENANT, 1);
        current.start();
        await("event-1 is handled", () -> world.handledIds().equals(List.of("event-1")));
        world.failing(true);
        world.publish("event-2", "member-1", ConformanceWorld.TENANT, 2);
        world.publish("event-3", "member-1", ConformanceWorld.TENANT, 3);
        await("both are parked", () -> current.parkedHere().equals(List.of("event-2", "event-3")));
        assertTrue(current.discard("event-2"));
        await("event-2 is released", () -> current.parkedHere().equals(List.of("event-3")));
        current.stop();
        world.failing(false);

        current.losePosition();
        current.start();

        world.publish("event-4", "member-1", ConformanceWorld.TENANT, 4);
        await("event-4 is handled", () -> world.handledIds().contains("event-4"));
        assertEquals(List.of("event-1", "event-4"), world.handledIds());
        assertEquals(List.of("event-3"), current.parkedHere());
        assertTrue(current.replay("event-3"));
        await("event-3 is released", () -> current.parkedHere().isEmpty());
        assertEquals(List.of("event-1", "event-4", "event-3"), world.handledIds());
    }

    @Test
    void aDiscardedEventItsSubscriptionStillRefusesIsParkedAgainAndNeverHandled() {
        // Its version is judged before the inbox is asked, so a discard does not keep it from being parked again.
        world.publish("event-1", "member-1", ConformanceWorld.TENANT, 1, "2.0.0");
        current.start();
        await("event-1 is parked", () -> current.parkedHere().equals(List.of("event-1")));
        assertTrue(current.discard("event-1"));
        await("event-1 is released", () -> current.parkedHere().isEmpty());

        assertTrue(current.republish("event-1"));

        await("event-1 is parked again", () -> current.parkedHere().equals(List.of("event-1")));
        assertTrue(current.discard("event-1"));
        await("event-1 is released again", () -> current.parkedHere().isEmpty());
        assertEquals(List.of(), world.handledIds());
    }

    @Test
    void twoHostsReplayingOneEventAtOnceDeliverItOnce() throws Exception {
        world.failing(true);
        world.publish("event-1", "member-1", ConformanceWorld.TENANT, 1);
        current.start();
        current.startAnotherHost();
        await("both hosts list it", () -> current.parkedHere().equals(List.of("event-1"))
            && current.parkedOnTheOtherHost().equals(List.of("event-1")));
        world.failing(false);

        CompletableFuture<Boolean> here = CompletableFuture.supplyAsync(() -> current.replay("event-1"));
        boolean there = current.replayOnTheOtherHost("event-1");

        assertTrue(here.get(30, TimeUnit.SECONDS) || there, "at least one of them delivered it");
        await("neither host lists it", () -> current.parkedHere().isEmpty() && current.parkedOnTheOtherHost().isEmpty());
        settle();
        assertEquals(List.of("event-1"), world.handledIds(), "its inbox took it once");
        current.stopAnotherHost();
    }

    @Test
    void aSenderAskingOnEitherHostReadsItsParkedCommand() {
        world.commandsOnlyOnBehalfOf("stock:reserve");
        world.submit("command-1", "order-7", ConformanceWorld.TENANT, null);
        current.start();
        current.startAnotherHost();
        await("both hosts list it", () -> current.parkedHere().equals(List.of("command-1"))
            && current.parkedOnTheOtherHost().equals(List.of("command-1")));

        assertEquals(CommandStatus.State.PARKED, world.commandStatus(ConformanceWorld.PUBLISHER, ConformanceWorld.TENANT,
            "command-1", current.subscriptions()).state());
        assertEquals(CommandStatus.State.PARKED, world.commandStatus(ConformanceWorld.PUBLISHER, ConformanceWorld.TENANT,
            "command-1", current.theOtherHost()).state());
        assertEquals(CommandStatus.State.UNKNOWN, world.commandStatus("another-plugin", ConformanceWorld.TENANT,
            "command-1", current.theOtherHost()).state(), "another sender learns nothing");
        current.stopAnotherHost();
    }

    private static final class KafkaHarness implements Harness {

        private final ConformanceWorld world;
        private final DefaultKafkaProducerFactory<String, String> producers;
        private final KafkaEventBroker broker;
        /** Whether the first host is told where topics end, without which it does not know what is parked. */
        private volatile boolean toldWhereTopicsEnd = true;
        private final CanonicalKafkaOutboxTransport sender;
        private final KafkaEventSubscriptionTransport subscriptions;
        private volatile boolean reachable = true;
        private volatile EventDelivery delivery;
        private OutboxRelayManagedResource relay;
        private OutboxRelayManagedResource secondRelay;
        private EventSubscriptionGroup group;
        private OutboxTransport gated;
        private final Map<String, Object> client;
        private final KafkaTemplate<String, String> template;
        private final KafkaEventTopics topics;
        private final KafkaEventSettings settings;
        private final ObjectMapper json;
        private KafkaEventBroker anotherHostsBroker;
        private KafkaEventSubscriptionTransport anotherHostsSubscriptions;
        private EventDelivery anotherHostsDelivery;
        private EventSubscriptionGroup anotherHostsGroup;

        KafkaHarness(ConformanceWorld world, String prefix) {
            this.world = world;
            client = Map.of(CommonClientConfigs.BOOTSTRAP_SERVERS_CONFIG, kafka.getBrokersAsString());
            Map<String, Object> producer = new HashMap<>(client);
            producer.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
            producer.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
            producer.put(ProducerConfig.ACKS_CONFIG, "all");
            producer.put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, true);
            producers = new DefaultKafkaProducerFactory<>(producer);
            template = new KafkaTemplate<>(producers);
            topics = new KafkaEventTopics(prefix);
            settings = new KafkaEventSettings(3, (short) 1, (short) 1, Duration.ofDays(7), 10,
                Duration.ofMillis(100), Duration.ofMillis(200), Duration.ofSeconds(10), Duration.ofSeconds(10));
            json = JsonMapper.builder().configureForJackson2()
                .disable(DateTimeFeature.WRITE_DATES_AS_TIMESTAMPS).build();
            broker = new KafkaEventBroker(admin(), topics, settings, Clock.systemUTC());
            sender = new CanonicalKafkaOutboxTransport(template, topics, broker, json, Duration.ofSeconds(10));
            subscriptions = new KafkaEventSubscriptionTransport(broker, topics, settings, client, template, json,
                Clock.systemUTC());
        }

        private Admin admin() {
            Admin admin = Admin.create(client);
            return (Admin) Proxy.newProxyInstance(Admin.class.getClassLoader(), new Class<?>[] {Admin.class},
                (proxy, method, arguments) -> {
                    if (!toldWhereTopicsEnd && method.getName().equals("listOffsets")) {
                        throw new KafkaException("the partition has no leader");
                    }
                    try {
                        return method.invoke(admin, arguments);
                    } catch (InvocationTargetException failure) {
                        throw failure.getCause();
                    }
                });
        }

        void toldWhereTopicsEnd(boolean isTold) {
            toldWhereTopicsEnd = isTold;
        }

        @Override
        public void start() {
            delivery = world.newDelivery();
            gated = new OutboxTransport() {
                @Override
                public void publish(CanonicalOutboxMessage message) {
                    sender.publish(message);
                }

                @Override
                public boolean ready() {
                    // Stands for a broker the relay cannot reach: the sender's own probe answers the same way.
                    return reachable && sender.ready();
                }
            };
            group = group(subscriptions, delivery);
            group.start();
            relay = new OutboxRelayManagedResource(new OutboxRelay("conformance", world.outbox(), gated, world.policy(),
                Clock.systemUTC(), OutboxRelayMetrics.NOOP,
                world.tracing()), Duration.ofMillis(20), "conformance-relay");
            relay.start();
        }

        private EventSubscriptionGroup group(KafkaEventSubscriptionTransport transport, EventDelivery deliveries) {
            OutboxRelayProperties properties = new OutboxRelayProperties();
            properties.setOwner("conformance");
            properties.setTransport("kafka");
            properties.setPollDelay(Duration.ofMillis(50));
            properties.setLeaseDuration(Duration.ofSeconds(10));
            return new EventSubscriptionGroup(properties, world.policy(), () -> deliveries, () -> transport,
                EventSubscriptionMetricsFactory.NOOP);
        }

        @Override
        public void startAnotherRelay() {
            secondRelay = new OutboxRelayManagedResource(new OutboxRelay("conformance", world.outbox(), gated,
                world.policy(), Clock.systemUTC(), OutboxRelayMetrics.NOOP, world.tracing()), Duration.ofMillis(20),
                "conformance-relay-2");
            secondRelay.start();
        }

        /** Starts the consumers of a second host: they join each subscription's group, which rebalances. */
        void startAnotherHost() {
            anotherHostsBroker = new KafkaEventBroker(Admin.create(client), topics, settings, Clock.systemUTC());
            anotherHostsSubscriptions = new KafkaEventSubscriptionTransport(anotherHostsBroker, topics, settings, client,
                template, json, Clock.systemUTC());
            anotherHostsDelivery = world.newDelivery();
            anotherHostsGroup = group(anotherHostsSubscriptions, anotherHostsDelivery);
            anotherHostsGroup.start();
        }

        /** How many hosts have partitions of the event topic. */
        long membersWithPartitions() {
            String group = consumerGroup();
            try (Admin admin = Admin.create(client)) {
                return admin.describeConsumerGroups(List.of(group)).all().get(30, TimeUnit.SECONDS).get(group).members()
                    .stream().filter(member -> !member.assignment().topicPartitions().isEmpty()).count();
            } catch (InterruptedException | ExecutionException | TimeoutException failure) {
                throw new IllegalStateException(failure);
            }
        }

        List<String> parkedHere() {
            return eventIds(subscriptions);
        }

        List<String> parkedOnTheOtherHost() {
            return eventIds(anotherHostsSubscriptions);
        }

        EventSubscriptionTransport theOtherHost() {
            return anotherHostsSubscriptions;
        }

        /** Asks the second host's management port to deliver the event again. */
        boolean replayOnTheOtherHost(String eventId) {
            return subscriptionOf(eventId)
                .map(subscription -> new EventsEndpoint(() -> anotherHostsSubscriptions, () -> anotherHostsDelivery,
                    world::audit)
                    .replay(subscription, eventId, "conformance replay", AUTHENTICATED).getStatus() == 200)
                .orElse(false);
        }

        private static List<String> eventIds(KafkaEventSubscriptionTransport host) {
            return listed(host).values().stream().flatMap(List::stream).map(ParkedEvent::eventId).toList();
        }

        /** What a host lists; a host still reading the parking topics says so, and the scenarios wait for it. */
        private static Map<String, List<ParkedEvent>> listed(KafkaEventSubscriptionTransport host) {
            try {
                return host.parked(100);
            } catch (IllegalStateException stillReading) {
                return Map.of();
            }
        }

        /** Makes the broker forget the position of the world's subscription, as when nobody consumed it for long. */
        void losePosition() throws Exception {
            try (Admin admin = Admin.create(client)) {
                admin.deleteConsumerGroups(List.of(consumerGroup())).all().get(30, TimeUnit.SECONDS);
            }
        }

        /** The consumer group of the world's subscription. */
        private String consumerGroup() {
            return topics.consumerGroup(new ConsumedSubscription(ConformanceWorld.SUBSCRIBER, ConformanceWorld.HANDLER,
                ConformanceWorld.EVENT, ConsumedSubscription.EVENT));
        }

        /** Stops the second host's consumers: they leave the groups, which rebalance again. */
        void stopAnotherHost() {
            anotherHostsGroup.stop();
            anotherHostsSubscriptions.close();
            anotherHostsBroker.close();
        }

        @Override
        public void stop() {
            if (relay != null) {
                relay.stop();
                relay = null;
            }
            if (secondRelay != null) {
                secondRelay.stop();
                secondRelay = null;
            }
            if (group != null) {
                group.stop();
                group = null;
            }
        }

        @Override
        public void reachable(boolean reachable) {
            this.reachable = reachable;
        }

        @Override
        public List<Parked> parked() {
            return listed(subscriptions).values().stream()
                .flatMap(List::stream)
                .map(event -> new Parked(event.eventId(), event.errorCode()))
                .toList();
        }

        @Override
        public boolean replay(String eventId) {
            return subscriptionOf(eventId)
                .map(subscription -> endpoint().replay(subscription, eventId, "conformance replay",
                    AUTHENTICATED).getStatus() == 200)
                .orElse(false);
        }

        @Override
        public boolean discard(String eventId) {
            return subscriptionOf(eventId)
                .map(subscription -> endpoint().discard(subscription, eventId, "conformance discard",
                    AUTHENTICATED).getStatus() == 200)
                .orElse(false);
        }

        @Override
        public ConformanceWorld world() {
            return world;
        }

        @Override
        public EventSubscriptionTransport subscriptions() {
            return subscriptions;
        }

        @Override
        public OutboxTransport delivering() {
            // A new subscription takes what is sent once it has fixed where it starts.
            await("the subscriptions are consumed", group::isReady);
            return gated;
        }

        @Override
        public void sendAtOnce(CanonicalOutboxMessage message, int copies) {
            atOnce(copies, () -> sender.publish(message));
        }

        private EventsEndpoint endpoint() {
            return new EventsEndpoint(() -> subscriptions, () -> delivery, world::audit);
        }

        /** The subscription that parked the event, as the endpoint lists it. */
        private Optional<String> subscriptionOf(String eventId) {
            return listed(subscriptions).entrySet().stream()
                .filter(parked -> parked.getValue().stream().anyMatch(event -> event.eventId().equals(eventId)))
                .map(Map.Entry::getKey)
                .findFirst();
        }

        @Override
        public void close() {
            stop();
            subscriptions.close();
            broker.close();
            producers.destroy();
        }
    }
}
