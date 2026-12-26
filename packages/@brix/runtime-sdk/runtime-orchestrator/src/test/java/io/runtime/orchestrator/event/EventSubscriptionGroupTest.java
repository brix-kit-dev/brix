/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.event;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.Status;

import io.runtime.orchestrator.event.conformance.ConformanceWorld;
import io.runtime.orchestrator.outbox.CanonicalOutboxMessage;
import io.runtime.orchestrator.outbox.OutboxRelayProperties;

/**
 * The runtime consumes the declared subscriptions only once the plugins have started and the broker answers
 * (root BRX-RS-A-5, MANIFEST-029; Kafka design §4.2).
 */
class EventSubscriptionGroupTest {

    private static final String SUBSCRIPTION = ConformanceWorld.SUBSCRIBER + "." + ConformanceWorld.HANDLER;

    private final ConformanceWorld world = new ConformanceWorld();
    private final RecordingBroker broker = new RecordingBroker();
    private final EventSubscriptionGroup group = new EventSubscriptionGroup(properties(), world.policy(), world::newDelivery,
        () -> broker, EventSubscriptionMetricsFactory.NOOP);

    @AfterEach
    void stopGroup() {
        group.stop();
    }

    @Test
    void nothingIsConsumedBeforeThePluginsStartAndTheBrokerAnswers() {
        world.pluginsStarted(false);
        broker.reachable = false;
        group.start();

        pause(Duration.ofMillis(300));
        assertEquals(List.of(), broker.calls, "the plugins have not started");
        world.pluginsStarted(true);
        pause(Duration.ofMillis(300));
        assertEquals(List.of(), broker.calls, "the broker does not answer yet");
        assertEquals(Status.UP, new EventSubscriptionsHealthIndicator(group).health().getStatus(),
            "waiting for the broker is not a failure (Kafka design D21)");
        broker.reachable = true;

        await(group::isReady);
        // Kafka design §14 K22: the provided command is consumed like a subscription.
        String command = ConformanceWorld.SUBSCRIBER + ".command." + ConformanceWorld.COMMAND_HANDLER;
        String fanout = ConformanceWorld.SETUP_SUBSCRIBER + "." + ConformanceWorld.SETUP_HANDLER;
        assertEquals(List.of("prepare [" + ConformanceWorld.SETUP_EVENT + ", " + ConformanceWorld.EVENT + "] ["
                + SUBSCRIPTION + ", " + fanout + ", " + command + "]",
            "consume " + SUBSCRIPTION, "consume " + fanout, "consume " + command), broker.calls);

        group.stop();
        assertTrue(broker.calls.contains("stop " + SUBSCRIPTION));
        assertTrue(broker.calls.contains("stop " + command));
        assertTrue(broker.calls.contains("stop " + fanout));
        assertFalse(group.isRunning());
    }

    @Test
    void aWaitThatWouldOutlastTheBrokersRetentionStopsTheHost() {
        // Standard-link plan D91: the broker would take the record before the wait parks it.
        broker.retention = world.policy().maxWait();

        IllegalStateException refused = assertThrows(IllegalStateException.class, group::start);

        assertTrue(refused.getMessage().contains("brix.outbox.relay.max-wait"), refused.getMessage());
    }

    @Test
    void aWaitWithinTheBrokersRetentionStarts() {
        broker.retention = world.policy().maxWait().plusSeconds(1);

        group.start();

        await(group::isReady);
    }

    @Test
    void aBrokerThatCannotBePreparedIsAskedAgain() {
        broker.refusals.set(1);

        group.start();

        await(group::isReady);
        assertEquals(2, broker.calls.stream().filter(call -> call.startsWith("prepare")).count());
        assertTrue(broker.calls.contains("consume " + SUBSCRIPTION));
    }

    @Test
    void aBrokerThatRefusesItsConfigurationShowsInTheHealthUntilItIsFixed() {
        // Standard-link plan point 5: topics with too few partitions under the production profile. Unlike an outage,
        // the refusal makes the host's health DOWN; once the operator has fixed it, the next preparation succeeds.
        broker.configurationRefusals.set(1);

        group.start();

        await(() -> group.state().refusal() != null);
        Health refused = new EventSubscriptionsHealthIndicator(group).health();
        assertEquals(Status.DOWN, refused.getStatus());
        assertTrue(String.valueOf(refused.getDetails().get("refused")).contains("3 partitions"), refused.toString());
        assertFalse(group.isReady());

        await(group::isReady);
        assertNull(group.state().refusal());
        assertEquals(Status.UP, new EventSubscriptionsHealthIndicator(group).health().getStatus());
        assertTrue(broker.calls.contains("consume " + SUBSCRIPTION));
    }

    @Test
    void aSubscriptionTheHostHasLeftIsListedAndTheHostStaysUp() {
        // Waits and connections design §3.2: the plugin is broken, not the host, and other hosts go on with it.
        group.start();
        await(group::isReady);
        EventSubscriptionsHealthIndicator health = new EventSubscriptionsHealthIndicator(group);
        assertEquals(List.of(), health.health().getDetails().get("left"));

        broker.left.add(SUBSCRIPTION);
        assertEquals(Status.UP, health.health().getStatus());
        assertEquals(List.of(SUBSCRIPTION), health.health().getDetails().get("left"));

        broker.dead.add(ConformanceWorld.SETUP_SUBSCRIBER + "." + ConformanceWorld.SETUP_HANDLER);
        assertEquals(Status.DOWN, health.health().getStatus(), "a consumer that stopped by itself still counts");
    }

    @Test
    void aSubscriptionOnTheListDoesNotPauseAndANameNobodyHasDoesNotKeepTheHostFromStarting() {
        // Waits and connections design §3.2, D394.
        OutboxRelayProperties properties = properties();
        properties.setSubscriptionsWithoutPause(List.of("app-gone.handler.v1", "", SUBSCRIPTION));
        EventSubscriptionGroup listed = new EventSubscriptionGroup(properties, world.policy(), world::newDelivery,
            () -> broker, EventSubscriptionMetricsFactory.NOOP);
        Logger log = (Logger) LoggerFactory.getLogger(EventSubscriptionGroup.class);
        ListAppender<ILoggingEvent> logged = new ListAppender<>();
        logged.start();
        log.addAppender(logged);
        log.setLevel(Level.INFO);
        try {
            listed.start();
            await(listed::isReady);
        } finally {
            log.setLevel(null);
            log.detachAppender(logged);
            listed.stop();
        }

        assertEquals(Set.of(SUBSCRIPTION), broker.withoutPause);
        List<String> warnings = logged.list.stream().filter(event -> event.getLevel() == Level.WARN)
            .map(ILoggingEvent::getFormattedMessage).toList();
        assertEquals(1, warnings.size(), warnings.toString());
        assertTrue(warnings.get(0).contains("names=[app-gone.handler.v1]"), warnings.get(0));
        assertTrue(logged.list.stream().map(ILoggingEvent::getFormattedMessage)
            .anyMatch(line -> line.endsWith(" without_pause=[" + SUBSCRIPTION + "]")), "so an operator sees who is on it");
    }

    private static OutboxRelayProperties properties() {
        OutboxRelayProperties properties = new OutboxRelayProperties();
        properties.setOwner("test");
        properties.setTransport("kafka");
        properties.setPollDelay(Duration.ofMillis(20));
        properties.setLeaseDuration(Duration.ofSeconds(2));
        return properties;
    }

    private static void await(BooleanSupplier condition) {
        long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                fail("timed out");
            }
            pause(Duration.ofMillis(20));
        }
    }

    private static void pause(Duration duration) {
        try {
            Thread.sleep(duration.toMillis());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            fail("interrupted");
        }
    }

    /** A broker that records what the group asks of it. */
    private static final class RecordingBroker implements EventSubscriptionTransport {

        private final List<String> calls = new CopyOnWriteArrayList<>();
        private final AtomicInteger refusals = new AtomicInteger();
        private final AtomicInteger configurationRefusals = new AtomicInteger();
        private final Set<String> left = ConcurrentHashMap.newKeySet();
        private final Set<String> dead = ConcurrentHashMap.newKeySet();
        /** The subscriptions that go on however many of their messages are not done. */
        private final Set<String> withoutPause = ConcurrentHashMap.newKeySet();
        private volatile boolean reachable = true;
        private volatile Duration retention = Duration.ZERO;

        @Override
        public boolean ready() {
            return reachable;
        }

        @Override
        public Duration retention() {
            return retention;
        }

        @Override
        public void prepare(Set<String> eventTypes, List<ConsumedSubscription> subscriptions) {
            calls.add("prepare " + eventTypes + " " + subscriptions.stream().map(ConsumedSubscription::name).toList());
            if (refusals.getAndUpdate(left -> Math.max(0, left - 1)) > 0) {
                throw new IllegalStateException("the broker refuses for now");
            }
            if (configurationRefusals.getAndUpdate(left -> Math.max(0, left - 1)) > 0) {
                throw new EventTransportRefusedException("brix.event." + ConformanceWorld.EVENT + " has 3 partitions");
            }
        }

        @Override
        public Consumption consume(ConsumedSubscription subscription, SubscriptionDelivery delivery) {
            calls.add("consume " + subscription.name());
            if (!delivery.pauses()) {
                withoutPause.add(subscription.name());
            }
            return new Consumption() {
                private volatile boolean running = true;

                @Override
                public boolean running() {
                    return running && !away() && !dead.contains(subscription.name());
                }

                @Override
                public boolean away() {
                    return left.contains(subscription.name());
                }

                @Override
                public void stop(Duration timeout) {
                    running = false;
                    calls.add("stop " + subscription.name());
                }
            };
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
}
