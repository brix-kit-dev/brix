/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.event;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.time.Duration;
import java.time.OffsetDateTime;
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
import org.junit.jupiter.api.Timeout;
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
    private static final String FANOUT = ConformanceWorld.SETUP_SUBSCRIBER + "." + ConformanceWorld.SETUP_HANDLER;
    /** Kafka design §14 K22: the provided command is consumed like a subscription. */
    private static final String COMMAND = ConformanceWorld.SUBSCRIBER + ".command." + ConformanceWorld.COMMAND_HANDLER;
    private static final String PREPARED = "prepare [" + ConformanceWorld.UNHEARD_EVENT + "]";

    private final ConformanceWorld world = new ConformanceWorld();
    private final RecordingBroker broker = new RecordingBroker();
    private final Map<String, Integer> parkedNow = new ConcurrentHashMap<>();
    private final EventSubscriptionGroup group = new EventSubscriptionGroup(properties(), world.policy(), world::newDelivery,
        () -> broker, subscription -> new EventSubscriptionMetrics() {
            @Override
            public void recordParkedNow(int count) {
                parkedNow.put(subscription, count);
            }
        });

    /** On a thread of its own: a group whose lock is never given back fails its test and does not hold up the build. */
    @AfterEach
    @Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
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
        assertEquals(Status.UP, health().getStatus(), "waiting for the broker is not a failure (Kafka design D21)");
        broker.reachable = true;

        await(() -> group.isReady() && broker.calls.contains(PREPARED));
        assertEquals(List.of("consume " + SUBSCRIPTION, "consume " + FANOUT, "consume " + COMMAND, PREPARED), broker.calls);

        broker.calls.clear();
        group.stop();
        assertEquals(List.of("tell " + SUBSCRIPTION, "tell " + FANOUT, "tell " + COMMAND, "stop " + SUBSCRIPTION,
            "stop " + FANOUT, "stop " + COMMAND), broker.calls, "none is waited for before all know that they have to stop");
        assertFalse(group.isRunning());
    }

    @Test
    void allSubscriptionsTogetherHaveTheLeaseToStopNotEachOfThem() {
        group.start();
        await(group::isReady);
        broker.stopTakes = Duration.ofMillis(400);

        group.stop();

        assertEquals(3, broker.timesToStop.size());
        assertTrue(broker.timesToStop.get(2).compareTo(properties().getLeaseDuration().minusMillis(800)) <= 0,
            broker.timesToStop.toString());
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
    void anEventTypeTheBrokerDoesNotTakeHoldsBackNoSubscriptionAndShowsInTheHealthUntilItDoes() {
        // Standard-link plan point 5: topics with too few partitions under the production profile, which an operator raises.
        broker.refusals.set(2);

        group.start();

        await(() -> !group.state().failures().isEmpty());
        assertTrue(group.isReady());
        assertEquals(Status.DOWN, health().getStatus());
        assertEquals(List.of("the broker refuses: java.lang.IllegalArgumentException: it has 3 partitions"),
            health().getDetails().get("failures"));

        await(() -> health().getStatus().equals(Status.UP));
        assertEquals(3, broker.calls.stream().filter(PREPARED::equals).count());
        assertEquals(List.of(), group.state().failures());
    }

    @Test
    void whatTheBrokerDidNotTakeIsNotForgottenWhileItCannotBeReached() {
        broker.refusals.set(1);
        group.start();
        await(() -> !group.state().failures().isEmpty());

        broker.reachable = false;
        pause(EventSubscriptionGroup.RETRY.plusSeconds(1));

        assertEquals(1, group.state().failures().size());
        broker.reachable = true;
        await(() -> health().getStatus().equals(Status.UP));
    }

    @Test
    void aSubscriptionThatIsNotConsumedIsListedWithWhatKeepsItFromIt() {
        // Kafka design §14 K15: one the broker does not take holds back no other, and the host does not say that it is well.
        group.start();
        await(group::isReady);

        broker.failures.put(FANOUT, new IllegalStateException("The consumer group could not be placed",
            new IllegalArgumentException("Not authorized to access group")));

        assertEquals(Status.DOWN, health().getStatus());
        assertEquals(List.of(FANOUT + ": The consumer group could not be placed: java.lang.IllegalArgumentException: "
            + "Not authorized to access group"), health().getDetails().get("failures"));
        assertEquals(2, health().getDetails().get("running"));
        broker.failures.clear();
        assertEquals(Status.UP, health().getStatus());
    }

    @Test
    void whatKeepsASubscriptionFromItsPlaceIsToldAlsoWhenItsCausesAreALoop() {
        // Point 2b of the 22: whoever asked for the health followed them for good, holding the lock that the host needs
        // to start the others and to stop.
        group.start();
        await(group::isReady);
        IllegalStateException failure = new IllegalStateException("The consumer group could not be placed");
        failure.initCause(new IllegalArgumentException("Not authorized to access group", failure));
        broker.failures.put(FANOUT, failure);

        assertEquals(Status.DOWN, assertTimeoutPreemptively(Duration.ofSeconds(10), () -> health().getStatus()));
    }

    @Test
    void aSubscriptionThatCannotBeStartedNowHoldsBackNoOtherAndNoneIsStartedTwice() {
        broker.unstartable.add(FANOUT);
        broker.parked = Map.of(SUBSCRIPTION, List.of(new ParkedEvent(SUBSCRIPTION, "event-1", ConformanceWorld.EVENT,
            EventDelivery.HANDLER_FAILED, 3, OffsetDateTime.now(), "test", null, null)));

        group.start();

        await(() -> !group.state().failures().isEmpty());
        assertEquals(Status.DOWN, health().getStatus());
        assertEquals(List.of("These subscriptions could not be started: [" + FANOUT + "]: java.lang.OutOfMemoryError: "
            + "unable to create native thread"), group.state().failures());
        assertEquals(List.of("consume " + SUBSCRIPTION, "consume " + COMMAND), broker.calls);
        assertEquals(Map.of(SUBSCRIPTION, 1), parkedNow, "what the others park is counted, or its alert does not fire");
        broker.unstartable.clear();
        await(() -> group.isReady() && broker.calls.contains(PREPARED));
        assertEquals(List.of("consume " + SUBSCRIPTION, "consume " + COMMAND, "consume " + FANOUT, PREPARED), broker.calls);
        assertEquals(Status.UP, health().getStatus());
    }

    @Test
    void aSubscriptionTheHostHasLeftIsListedAndTheHostStaysUp() {
        // Waits and connections design §3.2: the plugin is broken, not the host, and other hosts go on with it.
        group.start();
        await(group::isReady);
        assertEquals(List.of(), health().getDetails().get("left"));

        broker.left.add(SUBSCRIPTION);
        assertEquals(Status.UP, health().getStatus());
        assertEquals(List.of(SUBSCRIPTION), health().getDetails().get("left"));

        broker.dead.add(FANOUT);
        assertEquals(Status.DOWN, health().getStatus(), "a consumer that stopped by itself still counts");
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

    private Health health() {
        return new EventSubscriptionsHealthIndicator(group).health();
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
        /** The subscriptions whose consumer cannot be started now. */
        private final Set<String> unstartable = ConcurrentHashMap.newKeySet();
        /** What keeps a subscription that was started from being consumed. */
        private final Map<String, Throwable> failures = new ConcurrentHashMap<>();
        private final Set<String> left = ConcurrentHashMap.newKeySet();
        private final Set<String> dead = ConcurrentHashMap.newKeySet();
        /** The subscriptions that go on however many of their messages are not done. */
        private final Set<String> withoutPause = ConcurrentHashMap.newKeySet();
        private volatile boolean reachable = true;
        private volatile Duration retention = Duration.ZERO;
        private volatile Map<String, List<ParkedEvent>> parked = Map.of();
        /** How long each consumption takes to stop, and how long the group gives it. */
        private volatile Duration stopTakes = Duration.ZERO;
        private final List<Duration> timesToStop = new CopyOnWriteArrayList<>();

        @Override
        public boolean ready() {
            return reachable;
        }

        @Override
        public Duration retention() {
            return retention;
        }

        @Override
        public void prepare(Set<String> eventTypes) {
            calls.add("prepare " + eventTypes);
            if (refusals.getAndUpdate(left -> Math.max(0, left - 1)) > 0) {
                // Each the other's cause (point 2b of the 22), which the group compares with what failed before.
                IllegalStateException refused = new IllegalStateException("the broker refuses");
                refused.initCause(new IllegalArgumentException("it has 3 partitions", refused));
                throw refused;
            }
        }

        @Override
        public Consumption consume(ConsumedSubscription subscription, SubscriptionDelivery delivery) {
            if (unstartable.contains(subscription.name())) {
                throw new OutOfMemoryError("unable to create native thread");
            }
            calls.add("consume " + subscription.name());
            if (!delivery.pauses()) {
                withoutPause.add(subscription.name());
            }
            return new Consumption() {
                private volatile boolean running = true;

                @Override
                public boolean running() {
                    return running && !away() && !dead.contains(subscription.name()) && failure() == null;
                }

                @Override
                public Throwable failure() {
                    return failures.get(subscription.name());
                }

                @Override
                public boolean away() {
                    return left.contains(subscription.name());
                }

                @Override
                public void beginStop() {
                    calls.add("tell " + subscription.name());
                }

                @Override
                public void stop(Duration timeout) {
                    running = false;
                    calls.add("stop " + subscription.name());
                    timesToStop.add(timeout);
                    pause(stopTakes);
                }
            };
        }

        @Override
        public Map<String, List<ParkedEvent>> parked(int limit) {
            return parked;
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
