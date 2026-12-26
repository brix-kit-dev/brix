/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import org.apache.kafka.clients.CommonClientConfigs;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewPartitions;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.acl.AccessControlEntry;
import org.apache.kafka.common.acl.AclBinding;
import org.apache.kafka.common.acl.AclOperation;
import org.apache.kafka.common.acl.AclPermissionType;
import org.apache.kafka.common.resource.PatternType;
import org.apache.kafka.common.resource.ResourcePattern;
import org.apache.kafka.common.resource.ResourceType;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.Status;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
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
import io.runtime.orchestrator.event.EventSubscriptionMetrics;
import io.runtime.orchestrator.event.EventSubscriptionsHealthIndicator;
import io.runtime.orchestrator.event.conformance.ConformanceWorld;
import io.runtime.orchestrator.outbox.OutboxRelayProperties;

/**
 * Kafka design §14 K15: what Kafka does not take of one subscription holds back no other. The host says which one is not
 * consumed and why, its gauge reads that it is not, which is what the alert goes by, and it is consumed as soon as Kafka
 * takes it, with what was sent meanwhile.
 */
class KafkaRefusedSubscriptionTest {

    private static final String TAKEN = ConformanceWorld.SUBSCRIBER + "." + ConformanceWorld.HANDLER;
    /** Its topic has fewer partitions than the production profile needs. */
    private static final String FANOUT = ConformanceWorld.SETUP_SUBSCRIBER + "." + ConformanceWorld.SETUP_HANDLER;
    /** Its consumer group is one the host has no right to. */
    private static final ConsumedSubscription COMMANDS = new ConsumedSubscription(ConformanceWorld.SUBSCRIBER,
        ConformanceWorld.COMMAND_HANDLER, ConformanceWorld.COMMAND, ConsumedSubscription.COMMAND);

    /** How long a subscription has to go on after a failure before it counts as consumed again. */
    private static final Duration STEADY = Duration.ofSeconds(30);

    private static EmbeddedKafkaBroker kafka;

    private final LeapingClock clock = new LeapingClock();
    private final ConformanceWorld world = new ConformanceWorld();
    private final Map<String, BooleanSupplier> gauges = new ConcurrentHashMap<>();

    @BeforeAll
    static void startKafka() {
        kafka = new EmbeddedKafkaKraftBroker(1, 3).brokerProperties(Map.of("auto.create.topics.enable", "false",
            "group.initial.rebalance.delay.ms", "0",
            "authorizer.class.name", "org.apache.kafka.metadata.authorizer.StandardAuthorizer",
            "allow.everyone.if.no.acl.found", "true"));
        kafka.afterPropertiesSet();
    }

    @AfterAll
    static void stopKafka() {
        kafka.destroy();
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void whatKafkaDoesNotTakeOfOneSubscriptionHoldsBackNoOther(CapturedOutput log) throws Exception {
        KafkaEventTopics topics = new KafkaEventTopics("refused-");
        String small = topics.eventTopic(ConformanceWorld.SETUP_EVENT);
        AclBinding denied = new AclBinding(
            new ResourcePattern(ResourceType.GROUP, topics.consumerGroup(COMMANDS), PatternType.LITERAL),
            new AccessControlEntry("User:ANONYMOUS", "*", AclOperation.ALL, AclPermissionType.DENY));
        try (Host host = host(topics)) {
            host.admin.createTopics(List.of(new NewTopic(small, 3, (short) 1))).all().get();
            host.admin.createAcls(List.of(denied)).all().get();
            host.subscriptions.start();
            host.sender.publish(world.publish("event-1", "member-1", ConformanceWorld.TENANT, 1));
            host.sender.publish(world.submit("command-1", "order-7"));

            await("the event is handled", () -> world.handledIds().equals(List.of("event-1")));
            await("each refusal was met twice", () -> log.getOut().contains("subscription=" + FANOUT + " again=")
                && log.getOut().contains("subscription=" + COMMANDS.name() + " again="));
            Health waiting = host.health.health();
            assertThat(waiting.getStatus()).isEqualTo(Status.DOWN);
            assertThat(String.valueOf(waiting.getDetails().get("failures")))
                .contains(FANOUT + ": ").contains(small + " (3)")
                .contains(COMMANDS.name() + ": ").contains("GroupAuthorizationException")
                .doesNotContain(TAKEN);
            assertThat(gauges.get(TAKEN).getAsBoolean()).isTrue();
            assertThat(gauges.get(FANOUT).getAsBoolean()).isFalse();
            assertThat(gauges.get(COMMANDS.name()).getAsBoolean()).isFalse();
            assertThat(world.handledCommands()).isEmpty();

            host.admin.deleteAcls(List.of(denied.toFilter())).all().get();
            host.admin.createPartitions(Map.of(small, NewPartitions.increaseTo(12))).all().get();

            await("the command sent meanwhile is done", () -> world.handledCommands().equals(List.of("command-1")));
            host.sender.publish(world.publishSetupCompleted("setup-1", 77L));
            await("the setup is handled", () -> world.handledIds().contains("setup-1"));
            clock.advance(STEADY);
            await("all are consumed", () -> host.health.health().getStatus().equals(Status.UP));
            assertThat(gauges.values()).allMatch(BooleanSupplier::getAsBoolean);
        }
    }

    /**
     * Without the right to read its topic a subscription joins its group at every try and fails only then. Neither its gauge
     * nor the host's health may look well in between: the alert waits for five minutes without.
     */
    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void aSubscriptionThatMayNoLongerReadItsTopicDoesNotLookWellBetweenItsTries(CapturedOutput log) throws Exception {
        KafkaEventTopics topics = new KafkaEventTopics("unreadable-");
        AclBinding onlyWrite = new AclBinding(
            new ResourcePattern(ResourceType.TOPIC, topics.eventTopic(ConformanceWorld.EVENT), PatternType.LITERAL),
            new AccessControlEntry("User:ANONYMOUS", "*", AclOperation.WRITE, AclPermissionType.ALLOW));
        try (Host host = host(topics)) {
            host.subscriptions.start();
            host.sender.publish(world.publish("event-1", "member-1", ConformanceWorld.TENANT, 1));
            await("the event is handled", () -> world.handledIds().equals(List.of("event-1")));
            await("all are consumed", () -> host.health.health().getStatus().equals(Status.UP));

            host.admin.createAcls(List.of(onlyWrite)).all().get();
            await("the first refusal", () -> log.getOut().contains("event=event.consumer_failed subscription=" + TAKEN));
            host.sender.publish(world.publish("event-2", "member-1", ConformanceWorld.TENANT, 2));
            await("two more refusals", () -> {
                assertThat(gauges.get(TAKEN).getAsBoolean()).isFalse();
                assertThat(host.health.health().getStatus()).isEqualTo(Status.DOWN);
                assertThat(String.valueOf(host.health.health().getDetails().get("failures")))
                    .contains(TAKEN + ": ").contains("TopicAuthorizationException");
                return occurrences(log.getOut(), "subscription=" + TAKEN + " again=") >= 2;
            });

            host.admin.deleteAcls(List.of(onlyWrite.toFilter())).all().get();
            await("the event sent meanwhile is handled", () -> world.handledIds().equals(List.of("event-1", "event-2")));
            clock.advance(STEADY);
            await("all are consumed again", () -> host.health.health().getStatus().equals(Status.UP));
            assertThat(gauges.get(TAKEN).getAsBoolean()).isTrue();
        }
    }

    private static int occurrences(String text, String part) {
        return text.split(Pattern.quote(part), -1).length - 1;
    }

    private Host host(KafkaEventTopics topics) {
        return new Host(Map.of(CommonClientConfigs.BOOTSTRAP_SERVERS_CONFIG, kafka.getBrokersAsString()), topics, world,
            clock, gauges);
    }

    /** A host under the production profile that consumes the world's subscriptions from the broker, and a sender. */
    static final class Host implements AutoCloseable {

        final Admin admin;
        final KafkaEventSubscriptionTransport transport;
        final CanonicalKafkaOutboxTransport sender;
        final EventDelivery delivery;
        final EventSubscriptionGroup subscriptions;
        final EventSubscriptionsHealthIndicator health;
        private final KafkaEventBroker broker;
        private final DefaultKafkaProducerFactory<String, String> producers;

        Host(Map<String, Object> client, KafkaEventTopics topics, ConformanceWorld world, Clock clock,
                Map<String, BooleanSupplier> gauges) {
            KafkaEventSettings settings = new KafkaEventSettings(12, (short) 1, (short) 1, Duration.ofDays(7), 10,
                Duration.ofMillis(100), Duration.ofMillis(200), Duration.ofSeconds(10), Duration.ofSeconds(10));
            ObjectMapper json = JsonMapper.builder().configureForJackson2()
                .disable(DateTimeFeature.WRITE_DATES_AS_TIMESTAMPS).build();
            admin = Admin.create(client);
            producers = new DefaultKafkaProducerFactory<>(client, new StringSerializer(), new StringSerializer());
            KafkaTemplate<String, String> template = new KafkaTemplate<>(producers);
            broker = new KafkaEventBroker(Admin.create(client), topics, settings, true, Clock.systemUTC());
            transport = new KafkaEventSubscriptionTransport(broker, topics, settings, client, template, json, clock);
            sender = new CanonicalKafkaOutboxTransport(template, topics, broker, json, Duration.ofSeconds(10));
            delivery = world.newDelivery();
            subscriptions = new EventSubscriptionGroup(properties(), world.policy(), () -> delivery, () -> transport,
                subscription -> metrics(subscription, gauges));
            health = new EventSubscriptionsHealthIndicator(subscriptions);
        }

        @Override
        public void close() {
            subscriptions.stop();
            transport.close();
            broker.close();
            producers.destroy();
            admin.close();
        }
    }

    /** The system's clock, which a test can put forward. */
    private static final class LeapingClock extends Clock {

        private volatile Duration ahead = Duration.ZERO;

        void advance(Duration duration) {
            ahead = ahead.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return Instant.now().plus(ahead);
        }
    }

    private static EventSubscriptionMetrics metrics(String subscription, Map<String, BooleanSupplier> gauges) {
        return new EventSubscriptionMetrics() {
            @Override
            public void watch(Supplier<Duration> handlingFor, BooleanSupplier running) {
                gauges.put(subscription, running);
            }
        };
    }

    private static OutboxRelayProperties properties() {
        OutboxRelayProperties properties = new OutboxRelayProperties();
        properties.setOwner("refused");
        properties.setTransport("kafka");
        properties.setPollDelay(Duration.ofMillis(50));
        properties.setLeaseDuration(Duration.ofSeconds(10));
        return properties;
    }

    static void await(String what, BooleanSupplier condition) throws InterruptedException {
        // A subscription that fails once, as it may on a busy machine, counts as consumed again 35 seconds later.
        long until = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > until) {
                fail("not in time: " + what);
            }
            Thread.sleep(5);
        }
    }
}
