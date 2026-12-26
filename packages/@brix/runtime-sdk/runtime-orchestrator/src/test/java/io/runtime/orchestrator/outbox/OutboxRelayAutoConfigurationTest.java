/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.outbox;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;

import io.runtime.orchestrator.event.BestEffortEventSender;
import io.runtime.orchestrator.event.ConsumedSubscription;
import io.runtime.orchestrator.event.EventDelivery;
import io.runtime.orchestrator.event.EventDeliveryProvider;
import io.runtime.orchestrator.event.EventDeliveryScopes;
import io.runtime.orchestrator.event.EventSubscribers;
import io.runtime.orchestrator.event.EventSubscriptionGroup;
import io.runtime.orchestrator.event.EventSubscriptionMetricsFactory;
import io.runtime.orchestrator.event.EventSubscriptionTransport;
import io.runtime.orchestrator.event.EventsEndpoint;
import io.runtime.orchestrator.event.InProcessEventTransport;
import io.runtime.orchestrator.event.ParkedEvent;
import io.runtime.orchestrator.event.QueuedBestEffortSender;
import io.runtime.orchestrator.event.SubscriptionDelivery;
import io.runtime.orchestrator.event.conformance.TestStores;
import io.runtime.orchestrator.tracing.MessageTracing;

/**
 * Contract tests for the Spring Host path that assembles the L2B relay.
 *
 * @author Runtime SDK Team
 * @since 3.0.10
 */
class OutboxRelayAutoConfigurationTest {

    /** The policy of a host that sets nothing. */
    private static final OutboxRelayPolicy POLICY =
        new OutboxRelayAutoConfiguration().outboxRelayPolicy(new OutboxRelayProperties());

    @Test
    void theLimitOfAWaitComesFromThePropertiesAndHasADefault() {
        OutboxRelayProperties properties = properties();
        assertEquals(OutboxRelayPolicy.DEFAULT_MAX_WAIT, new OutboxRelayAutoConfiguration().outboxRelayPolicy(properties).maxWait());

        properties.setMaxWait(Duration.ofMinutes(90));

        assertEquals(Duration.ofMinutes(90), new OutboxRelayAutoConfiguration().outboxRelayPolicy(properties).maxWait());
    }

    @Test
    void oneRelayRunsForEachOwnerOutbox() {
        OutboxRelayProperties properties = properties();
        OutboxRelayPolicy policy = new OutboxRelayAutoConfiguration().outboxRelayPolicy(properties);
        List<String> metered = new ArrayList<>();
        OutboxRelayGroup group = new OutboxRelayGroup(properties, policy,
            () -> () -> java.util.Map.of("platform_tenant_outbox", new EmptyOutboxMessageStore(),
                "platform_identity_outbox", new EmptyOutboxMessageStore()),
            () -> ignored -> {
            },
            outbox -> {
                metered.add(outbox);
                return OutboxRelayMetrics.NOOP;
            }, MessageTracing.NOOP);

        assertEquals(25, policy.batchSize());
        assertDoesNotThrow(group::start);
        assertTrue(group.isRunning());
        assertEquals(Set.of("platform_tenant_outbox", "platform_identity_outbox"), Set.copyOf(metered));
        group.stop();
        assertFalse(group.isRunning());
    }

    @Test
    void stoppingTheGroupTellsRunningDeliveriesToStop() {
        AtomicBoolean stopped = new AtomicBoolean();
        OutboxTransport transport = new OutboxTransport() {
            @Override
            public void publish(CanonicalOutboxMessage message) {
            }

            @Override
            public void stop() {
                stopped.set(true);
            }
        };
        OutboxRelayGroup group = new OutboxRelayGroup(properties(), POLICY,
            () -> () -> java.util.Map.of("platform_tenant_outbox", new EmptyOutboxMessageStore()), () -> transport,
            OutboxRelayMetricsFactory.NOOP, MessageTracing.NOOP);
        group.start();

        group.stop();

        assertTrue(stopped.get());
    }

    @Test
    void aHostWithMicrometerAndActuatorGetsTheRelayMetersAndTheManagementEndpoints() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("relay", Map.of(
                "brix.outbox.relay.enabled", "true",
                "brix.outbox.relay.owner", "enterprise-shell",
                "brix.outbox.relay.transport", "kafka",
                "brix.outbox.relay.subscriptions-without-pause", "app-a.handler.v1, app-b.handler.v1")));
            context.registerBean(MeterRegistry.class, SimpleMeterRegistry::new);
            context.registerBean(OutboxStoreRegistry.class,
                () -> () -> Map.of("platform_tenant_outbox", new EmptyOutboxMessageStore()));
            context.registerBean(OutboxTransport.class, () -> message -> {
            });
            context.registerBean(EventSubscriptionTransport.class, UnreachableBroker::new);
            context.registerBean(EventDeliveryProvider.class, () -> new EventDeliveryProvider(
                OutboxRelayAutoConfigurationTest::pluginsNotStarted));
            context.register(OutboxRelayAutoConfiguration.class);
            context.refresh();

            assertEquals(List.of("app-a.handler.v1", "app-b.handler.v1"),
                context.getBean(OutboxRelayProperties.class).getSubscriptionsWithoutPause());
            assertTrue(context.getBean(OutboxRelayGroup.class).isRunning());
            assertTrue(context.getBean(EventSubscriptionGroup.class).isRunning());
            assertFalse(context.getBean(EventSubscriptionGroup.class).isReady(), "nothing is consumed before the plugins start");
            assertNotNull(context.getBean(OutboxEndpoint.class));
            assertNotNull(context.getBean(EventsEndpoint.class));
            assertTrue(context.getBean(MessageRetention.class).isRunning(), "the messaging tables are cleaned");
            assertNotNull(context.getBean(EventSubscriptionMetricsFactory.class));
            assertNotNull(context.getBean(MeterRegistry.class).find(MicrometerOutboxRelayMetrics.MESSAGES)
                .tags("outbox", "platform_tenant_outbox", "status", "parked").gauge());
            assertNotNull(context.getBean(MeterRegistry.class).find(MicrometerOutboxRelayMetrics.WAITING)
                .tags("outbox", "platform_tenant_outbox").gauge());
        }
    }

    @Test
    void anInboxRetentionShorterThanTheOutboxsPlusTheBrokersStopsTheHost() {
        // Kafka design D34: a message republished late could otherwise arrive after its inbox record is gone.
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("relay", Map.of(
                "brix.outbox.relay.enabled", "true",
                "brix.outbox.relay.owner", "enterprise-shell",
                "brix.outbox.relay.transport", "kafka",
                "brix.outbox.relay.retention.inbox", "20d")));
            context.registerBean(OutboxStoreRegistry.class,
                () -> () -> Map.of("platform_tenant_outbox", new EmptyOutboxMessageStore()));
            context.registerBean(OutboxTransport.class, () -> message -> {
            });
            context.registerBean(EventSubscriptionTransport.class, () -> new UnreachableBroker() {
                @Override
                public Duration retention() {
                    return Duration.ofDays(7);
                }
            });
            context.registerBean(EventDeliveryProvider.class, () -> new EventDeliveryProvider(
                OutboxRelayAutoConfigurationTest::pluginsNotStarted));
            context.register(OutboxRelayAutoConfiguration.class);

            Throwable refused = assertThrows(Exception.class, context::refresh);
            while (refused.getCause() != null) {
                refused = refused.getCause();
            }
            assertTrue(refused.getMessage().contains("brix.outbox.relay.retention.inbox"), refused.getMessage());
        }
    }

    @Test
    void aBrokerTransportWithoutAnAdapterThatConsumesStopsTheHost() {
        // Kafka design §4.3: events sent to a broker nobody reads from would wait there unseen.
        OutboxRelayProperties properties = properties();
        properties.setTransport("kafka");
        EventSubscriptionGroup group = new EventSubscriptionGroup(properties, POLICY,
            OutboxRelayAutoConfigurationTest::pluginsNotStarted, () -> null, EventSubscriptionMetricsFactory.NOOP);

        assertTrue(assertThrows(IllegalStateException.class, group::start).getMessage()
            .contains("no adapter consumes them"));
    }

    @Test
    void withTheInProcessTransportTheRelayDeliversAndNoSubscriptionIsConsumed() {
        OutboxRelayProperties properties = properties();
        properties.setTransport(OutboxRelayAutoConfiguration.IN_PROCESS);
        EventSubscriptionGroup group = new EventSubscriptionGroup(properties, POLICY,
            () -> null, () -> null, EventSubscriptionMetricsFactory.NOOP);

        assertDoesNotThrow(group::start);
        assertFalse(group.isRunning());
    }

    @Test
    void enabledRelayRequiresStableOwnerIdentity() {
        OutboxRelayGroup group = new OutboxRelayGroup(new OutboxRelayProperties(), POLICY,
            () -> java.util.Map::of, () -> ignored -> {
            }, OutboxRelayMetricsFactory.NOOP, MessageTracing.NOOP);

        IllegalStateException failure = assertThrows(IllegalStateException.class, group::start);

        assertEquals("brix.outbox.relay.owner must be configured when the relay is enabled", failure.getMessage());
    }

    @Test
    void anEnabledRelayWithoutOutboxesOrTransportStopsTheHost() {
        OutboxRelayGroup withoutStores = new OutboxRelayGroup(properties(), POLICY, () -> null,
            () -> ignored -> {
            }, OutboxRelayMetricsFactory.NOOP, MessageTracing.NOOP);
        OutboxRelayGroup withoutTransport = new OutboxRelayGroup(properties(), POLICY,
            () -> java.util.Map::of, () -> null, OutboxRelayMetricsFactory.NOOP, MessageTracing.NOOP);

        assertTrue(assertThrows(IllegalStateException.class, withoutStores::start).getMessage()
            .contains("brix.outbox.relay.persistence"));
        assertTrue(assertThrows(IllegalStateException.class, withoutTransport::start).getMessage()
            .contains("transport 'kafka' is not available"));
    }

    @Test
    void theTransportIsKafkaUnlessSaidOtherwise() {
        // Standard-link plan D250: deployed environments use the Kafka transport only.
        assertEquals("kafka", new OutboxRelayProperties().getTransport());
        assertEquals(OutboxRelayAutoConfiguration.KAFKA, new OutboxRelayProperties().getTransport());
    }

    @Test
    void aHostThatSetsNoTransportRelaysToTheBrokerAndConsumesFromIt() {
        try (AnnotationConfigApplicationContext context = relayContext(Map.of())) {
            context.registerBean(OutboxTransport.class, () -> message -> {
            });
            context.registerBean(EventSubscriptionTransport.class, UnreachableBroker::new);
            context.refresh();

            assertTrue(context.getBean(OutboxRelayGroup.class).isRunning());
            assertTrue(context.getBean(EventSubscriptionGroup.class).isRunning(), "the subscriptions are consumed");
        }
    }

    @Test
    void aHostSetToTheInProcessTransportDoesNotStart() {
        // Standard-link plan D250, D253: the in-process transport is a test double; no host has it.
        try (AnnotationConfigApplicationContext context = relayContext(Map.of(
                "brix.outbox.relay.transport", "in-process"))) {
            Throwable refused = assertThrows(Exception.class, context::refresh);
            while (refused.getCause() != null) {
                refused = refused.getCause();
            }
            assertTrue(refused.getMessage().contains("brix.outbox.relay.transport=in-process")
                && refused.getMessage().contains("test double") && refused.getMessage().contains("D250"),
                refused.getMessage());
        }
    }

    @Test
    void aTestThatRegistersTheInProcessDoubleRunsOnIt() {
        try (AnnotationConfigApplicationContext context = relayContext(Map.of(
                "brix.outbox.relay.transport", "in-process"))) {
            context.registerBean(OutboxTransport.class, () -> new InProcessEventTransport(pluginsNotStarted()));
            context.refresh();

            assertTrue(context.getBean(OutboxRelayGroup.class).isRunning(), "the relay delivers through the double");
            assertFalse(context.getBean(EventSubscriptionGroup.class).isRunning(), "no subscription is consumed");
        }
    }

    @Test
    void bestEffortEventsLeaveFromTheHostsQueueWhichRunsWithTheHostAndCountsWhatItDrops() {
        List<String> sent = new CopyOnWriteArrayList<>();
        QueuedBestEffortSender queue;
        MeterRegistry meters = new SimpleMeterRegistry();
        CanonicalOutboxMessage event = new CanonicalOutboxMessage("event-1", "event-1", "EVENT", "Heartbeat", "1.0.0",
            "BEST_EFFORT", "test-owner", "PLATFORM", null, "heartbeat",
            OffsetDateTime.parse("2026-12-25T03:00:00Z"), "correlation-1", null, null, null, "{}", 0);
        try (AnnotationConfigApplicationContext context = relayContext(Map.of())) {
            context.registerBean(OutboxTransport.class, () -> message -> sent.add(message.eventId()));
            context.registerBean(EventSubscriptionTransport.class, UnreachableBroker::new);
            context.registerBean(MeterRegistry.class, () -> meters);
            context.refresh();

            BestEffortEventSender sender = context.getBean(BestEffortEventSender.class);
            queue = context.getBean(QueuedBestEffortSender.class);
            assertTrue(sender == queue && queue.isRunning());
            assertEquals(0, meters.get("brix.event.best_effort.oldest.age").gauge().value());
            sender.send(event);
        }

        assertEquals(List.of("event-1"), sent, "the stopping host sent what it held");
        assertFalse(queue.isRunning());
        queue.send(event);
        assertEquals(1, meters.get("brix.event.best_effort.dropped").tags("type", "Heartbeat", "code",
            "BEST_EFFORT_HOST_STOPPING").counter().count());
    }

    @Test
    void theInProcessTransportComesFromTheTestClassesOnly() throws Exception {
        // Standard-link plan D253: the class is in runtime-orchestrator's test sources and its tests jar.
        String from = InProcessEventTransport.class.getProtectionDomain().getCodeSource().getLocation().toString();
        String main = OutboxRelayAutoConfiguration.class.getProtectionDomain().getCodeSource().getLocation().toString();

        assertTrue(from.endsWith("/test-classes/") || from.endsWith("-tests.jar"), from);
        assertFalse(from.equals(main), main);
        assertFalse(java.nio.file.Files.exists(java.nio.file.Path.of(
            "src/main/java/io/runtime/orchestrator/event/InProcessEventTransport.java")));
    }

    private static AnnotationConfigApplicationContext relayContext(Map<String, Object> more) {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        Map<String, Object> values = new java.util.HashMap<>(Map.of(
            "brix.outbox.relay.enabled", "true",
            "brix.outbox.relay.owner", "enterprise-shell"));
        values.putAll(more);
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("relay", values));
        context.registerBean(OutboxStoreRegistry.class,
            () -> () -> Map.of("platform_tenant_outbox", new EmptyOutboxMessageStore()));
        context.registerBean(EventDeliveryProvider.class, () -> new EventDeliveryProvider(
            OutboxRelayAutoConfigurationTest::pluginsNotStarted));
        context.register(OutboxRelayAutoConfiguration.class);
        return context;
    }

    private static OutboxRelayProperties properties() {
        OutboxRelayProperties properties = new OutboxRelayProperties();
        properties.setOwner("enterprise-shell");
        properties.setPollDelay(Duration.ofMillis(100));
        return properties;
    }

    private static EventDelivery pluginsNotStarted() {
        EventSubscribers subscribers = new EventSubscribers() {
            @Override
            public boolean ready() {
                return false;
            }

            @Override
            public Optional<String> publisherOf(String eventType) {
                return Optional.empty();
            }

            @Override
            public List<DeclaredSubscriber> subscribersOf(String eventType) {
                return List.of();
            }

            @Override
            public List<DeclaredSubscriber> subscriptions() {
                return List.of();
            }

            @Override
            public Set<String> publishedEventTypes() {
                return Set.of();
            }
        };
        return new EventDelivery(subscribers, owner -> Optional.empty(),
            (TestStores.Inbox) (owner, handlerId, message) -> true, Clock.systemUTC(), Duration.ofSeconds(15),
            EventDeliveryScopes.ENVELOPE, MessageTracing.NOOP, TestStores.noCommands());
    }

    /** A broker that cannot be reached, so the subscription group keeps waiting. */
    private static class UnreachableBroker implements EventSubscriptionTransport {

        @Override
        public boolean ready() {
            return false;
        }

        @Override
        public void prepare(Set<String> eventTypes, List<ConsumedSubscription> subscriptions) {
            throw new IllegalStateException("unreachable");
        }

        @Override
        public Consumption consume(ConsumedSubscription subscription, SubscriptionDelivery delivery) {
            throw new IllegalStateException("unreachable");
        }

        @Override
        public Map<String, List<ParkedEvent>> parked(int limit) {
            return Map.of();
        }

        @Override
        public Optional<ParkedEvent> parkedEvent(ConsumedSubscription subscription, String eventId) {
            return Optional.empty();
        }

        @Override
        public Optional<CanonicalOutboxMessage> parkedMessage(ConsumedSubscription subscription, String eventId) {
            return Optional.empty();
        }

        @Override
        public void release(ConsumedSubscription subscription, String eventId) {
        }
    }

    private static final class EmptyOutboxMessageStore implements TestStores.Outbox {

        private final List<CanonicalOutboxMessage> appended = new ArrayList<>();

        void append(CanonicalOutboxMessage message) {
            appended.add(message);
        }

        @Override
        public List<CanonicalOutboxMessage> claimDue(
                String relayOwner,
                OffsetDateTime now,
                Duration leaseDuration,
                int batchSize,
                Set<String> leftOutTypes) {
            return List.of();
        }

        @Override
        public void markPublished(String relayOwner, String messageId, OffsetDateTime publishedAt) {
        }

        @Override
        public void releaseForRetry(String relayOwner, String messageId, OffsetDateTime availableAt, String errorCode) {
        }

        @Override

        public void releaseUntried(String relayOwner, String messageId) {

        }


        @Override
        public void park(String relayOwner, String messageId, String errorCode, OffsetDateTime parkedAt) {
        }

        @Override
        public OutboxBacklogSnapshot readBacklog(OffsetDateTime now) {
            return new OutboxBacklogSnapshot(appended.size(), 0L, 0L, Duration.ZERO);
        }

        @Override
        public List<ParkedOutboxMessage> listParked(int limit) {
            return List.of();
        }

        @Override
        public boolean replayParked(String eventId, OffsetDateTime now) {
            return false;
        }
    }
}
