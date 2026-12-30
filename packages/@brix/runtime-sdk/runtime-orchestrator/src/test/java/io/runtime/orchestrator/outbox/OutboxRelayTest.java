/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.outbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;

import org.junit.jupiter.api.Test;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import io.runtime.orchestrator.event.conformance.InMemoryOutboxStore;
import io.runtime.orchestrator.event.conformance.RecordingMessageTracing;
import io.runtime.orchestrator.event.conformance.TestStores;
import io.runtime.orchestrator.tracing.MessageTracing;

class OutboxRelayTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-07-28T01:00:00Z"), ZoneOffset.UTC);
    private static final OutboxRelayPolicy POLICY = new OutboxRelayPolicy(
        10,
        3,
        Duration.ofSeconds(30),
        Duration.ofSeconds(5),
        Duration.ZERO, OutboxRelayPolicy.DEFAULT_RETRY_BACKOFF_MAX, OutboxRelayPolicy.DEFAULT_MAX_WAIT);

    @Test
    void publishesClaimedMessageAndFinalizesPublishedStatus() {
        InMemoryStore store = new InMemoryStore();
        store.add("m-1", 0);
        AtomicReference<CanonicalOutboxMessage> published = new AtomicReference<>();
        OutboxRelay relay = relay(store, published::set);

        OutboxRelayRunResult result = relay.processDueBatch();

        assertEquals(new OutboxRelayRunResult(1, 1, 0, 0), result);
        assertEquals("PUBLISHED", store.status("m-1"));
        assertTrue(store.claimOwner("m-1").startsWith("relay-a:"), "claimed under a token of the pass");
        assertSame(published.get(), store.claimedMessage("m-1"));
        assertEquals("event-m-1", published.get().eventId());
    }

    @Test
    void aMessageIsSentWithTheTraceContextOfItsProducerSpan() {
        // Root BRX-RS-OTEL-002: the relay sends each message in a PRODUCER span, a child of the context it carries.
        InMemoryStore store = new InMemoryStore();
        store.add("m-1", 0);
        AtomicReference<CanonicalOutboxMessage> published = new AtomicReference<>();
        RecordingMessageTracing tracing = new RecordingMessageTracing();
        OutboxRelay relay = new OutboxRelay("relay-a", store, published::set, POLICY, CLOCK, ignored -> Duration.ZERO,
            OutboxRelayMetrics.NOOP, tracing);

        relay.processDueBatch();

        RecordingMessageTracing.Recorded span = tracing.spans(RecordingMessageTracing.PRODUCER).get(0);
        assertEquals("00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01", span.parent());
        assertEquals(span.traceparent(), published.get().traceparent());
        assertFalse(span.failed());
        assertEquals("PUBLISHED", store.status("m-1"));
    }

    @Test
    void aFailedSendMarksItsProducerSpanFailed() {
        InMemoryStore store = new InMemoryStore();
        store.add("m-2", 0);
        RecordingMessageTracing tracing = new RecordingMessageTracing();
        OutboxRelay relay = new OutboxRelay("relay-a", store, ignored -> {
            throw new OutboxTransportException("KAFKA_TIMEOUT", "timeout", null);
        }, POLICY, CLOCK, ignored -> Duration.ZERO, OutboxRelayMetrics.NOOP, tracing);

        relay.processDueBatch();

        assertTrue(tracing.spans(RecordingMessageTracing.PRODUCER).get(0).failed());
        assertEquals("PENDING", store.status("m-2"));
    }

    @Test
    void transientTransportFailureReleasesForBackoffRetry() {
        InMemoryStore store = new InMemoryStore();
        store.add("m-2", 0);
        OutboxRelay relay = relay(store, ignored -> {
            throw new OutboxTransportException("KAFKA_TIMEOUT", "timeout", null);
        });

        OutboxRelayRunResult result = relay.processDueBatch();

        assertEquals(new OutboxRelayRunResult(1, 0, 1, 0), result);
        assertEquals("PENDING", store.status("m-2"));
        assertEquals("KAFKA_TIMEOUT", store.error("m-2"));
        assertFalse(store.availableAt("m-2").isBefore(OffsetDateTime.now(CLOCK).plusSeconds(5)));
    }

    @Test
    void aFailedMessageHoldsBackTheLaterMessagesOfItsKeyWithoutSpendingTheirAttempts() {
        // Root BRX-RS-MESSAGE-027: the messages of one type and partition key leave in their order.
        InMemoryStore store = new InMemoryStore();
        OffsetDateTime now = OffsetDateTime.now(CLOCK);
        store.add("m-a", "key-1", now.minusSeconds(3));
        store.add("m-b", "key-1", now.minusSeconds(2));
        store.add("m-c", "key-2", now.minusSeconds(1));
        List<String> published = new ArrayList<>();
        OutboxRelay relay = relay(store, message -> {
            if (message.messageId().equals("m-a")) {
                throw new OutboxTransportException("KAFKA_TIMEOUT", "timeout", null);
            }
            published.add(message.messageId());
        });

        OutboxRelayRunResult result = relay.processDueBatch();

        assertEquals(new OutboxRelayRunResult(3, 1, 1, 0), result);
        assertEquals(List.of("m-c"), published, "the other key goes on");
        assertEquals("PENDING", store.status("m-a"));
        assertEquals("PENDING", store.status("m-b"));
        assertEquals(0, store.attempts("m-b"), "m-b was handed back untried");
    }

    @Test
    void aMessageWhoseClaimWasLostHoldsBackTheLaterOnesOfItsTypeAndKey() {
        // Its lease ran out while the send went on, and another relay has it now. The later one must not leave from here
        // before that relay has sent the earlier one.
        InMemoryStore store = new InMemoryStore() {
            @Override
            public void releaseForRetry(String relayOwner, String messageId, OffsetDateTime availableAt, String errorCode) {
                throw new IllegalStateException("message is not owned by relay");
            }
        };
        OffsetDateTime now = OffsetDateTime.now(CLOCK);
        store.add("m-a", "key-1", now.minusSeconds(3));
        store.add("m-b", "key-1", now.minusSeconds(2));
        store.add("m-c", "key-2", now.minusSeconds(1));
        List<String> tried = new ArrayList<>();
        OutboxRelay relay = relay(store, message -> {
            tried.add(message.messageId());
            if (message.messageId().equals("m-a")) {
                throw new OutboxTransportException("KAFKA_TIMEOUT", "timeout", null);
            }
        });

        relay.processDueBatch();

        assertEquals(List.of("m-a", "m-c"), tried);
        assertEquals("PENDING", store.status("m-b"));
        assertEquals(0, store.attempts("m-b"), "m-b was handed back untried");
    }

    @Test
    void retryBudgetExhaustedParksMessageWithStableError() {
        InMemoryStore store = new InMemoryStore();
        store.add("m-3", 2);
        OutboxRelay relay = relay(store, ignored -> {
            throw new OutboxTransportException("KAFKA_TIMEOUT", "timeout", null);
        });

        OutboxRelayRunResult result = relay.processDueBatch();

        assertEquals(new OutboxRelayRunResult(1, 0, 0, 1), result);
        assertEquals("PARKED", store.status("m-3"));
        assertEquals("KAFKA_TIMEOUT", store.error("m-3"));
    }

    @Test
    void permanentTransportFailureParksBeforeRetryBudget() {
        InMemoryStore store = new InMemoryStore();
        store.add("m-4", 0);
        OutboxRelay relay = relay(store, ignored -> {
            throw new OutboxTransportException("SCHEMA_INCOMPATIBLE", "bad schema", null, true);
        });

        OutboxRelayRunResult result = relay.processDueBatch();

        assertEquals(new OutboxRelayRunResult(1, 0, 0, 1), result);
        assertEquals("PARKED", store.status("m-4"));
        assertEquals("SCHEMA_INCOMPATIBLE", store.error("m-4"));
    }

    @Test
    void aTransportThatIsNotReadyGetsNothingAndCostsNoAttempt() {
        InMemoryStore store = new InMemoryStore();
        store.add("m-7", 0);
        AtomicBoolean ready = new AtomicBoolean();
        AtomicReference<CanonicalOutboxMessage> published = new AtomicReference<>();
        OutboxRelay relay = relay(store, new OutboxTransport() {
            @Override
            public void publish(CanonicalOutboxMessage message) {
                published.set(message);
            }

            @Override
            public boolean ready() {
                return ready.get();
            }
        });

        OutboxRelayRunResult waiting = relay.processDueBatch();

        assertEquals(new OutboxRelayRunResult(0, 0, 0, 0), waiting);
        assertEquals("PENDING", store.status("m-7"));
        assertEquals(null, store.claimOwner("m-7"));

        ready.set(true);
        OutboxRelayRunResult delivered = relay.processDueBatch();

        assertEquals(new OutboxRelayRunResult(1, 1, 0, 0), delivered);
        assertEquals(1, published.get().attemptCount());
    }

    @Test
    void aQueueTooLongToBeCountedInTimeIsStillSent() {
        InMemoryStore store = new InMemoryStore() {
            @Override
            public OutboxBacklogSnapshot readBacklog(OffsetDateTime now) {
                throw new IllegalStateException("canceling statement due to user request");
            }
        };
        store.add("m-9", 0);

        OutboxRelayRunResult result = relay(store, message -> { }).processDueBatch();

        assertEquals(new OutboxRelayRunResult(1, 1, 0, 0), result);
        assertEquals("PUBLISHED", store.status("m-9"));
    }

    @Test
    void everyPassClaimsUnderATokenOfItsOwn() {
        // Kafka design §14 K12: a relay finalizes only what it claimed in that pass, so relays may share an outbox.
        InMemoryStore store = new InMemoryStore();
        store.add("m-1", 0);
        OutboxRelay relay = relay(store, ignored -> {
        });
        relay.processDueBatch();
        store.add("m-2", 0);
        relay.processDueBatch();

        assertTrue(store.claimOwner("m-2").startsWith("relay-a:"));
        assertFalse(store.claimOwner("m-1").equals(store.claimOwner("m-2")), "two passes, two claims");
    }

    @Test
    void theRetryWaitDoublesUpToItsBound() {
        // Root BRX-RS-RESILIENCE-002: exponential backoff with a bound.
        OutboxRelayPolicy policy = new OutboxRelayPolicy(10, 9, Duration.ofSeconds(30), Duration.ofSeconds(5),
            Duration.ZERO, Duration.ofSeconds(12), OutboxRelayPolicy.DEFAULT_MAX_WAIT);
        InMemoryStore store = new InMemoryStore();
        OffsetDateTime occurred = OffsetDateTime.now(CLOCK).minusSeconds(1);
        store.append(message("m-1", 0, "key-1", occurred));
        store.append(message("m-2", 1, "key-2", occurred));
        store.append(message("m-3", 2, "key-3", occurred));
        OutboxRelay relay = new OutboxRelay("relay-a", store, ignored -> {
            throw new OutboxTransportException("KAFKA_TIMEOUT", "timeout", null);
        }, policy, CLOCK, ignored -> Duration.ZERO, OutboxRelayMetrics.NOOP, MessageTracing.NOOP);

        relay.processDueBatch();

        OffsetDateTime now = OffsetDateTime.now(CLOCK);
        assertEquals(now.plusSeconds(5), store.availableAt("m-1"), "after the first attempt");
        assertEquals(now.plusSeconds(10), store.availableAt("m-2"), "after the second attempt");
        assertEquals(now.plusSeconds(12), store.availableAt("m-3"), "bounded");
    }

    @Test
    void aTransportLostDuringAPassHandsTheRestBackUntried() {
        // Kafka design D21: once the broker is gone, the rest of the pass spends no attempts.
        InMemoryStore store = new InMemoryStore();
        OffsetDateTime now = OffsetDateTime.now(CLOCK);
        store.add("m-a", "key-1", now.minusSeconds(3));
        store.add("m-b", "key-2", now.minusSeconds(2));
        store.add("m-c", "key-3", now.minusSeconds(1));
        AtomicBoolean ready = new AtomicBoolean(true);
        List<String> published = new ArrayList<>();
        OutboxRelay relay = relay(store, new OutboxTransport() {
            @Override
            public void publish(CanonicalOutboxMessage message) {
                ready.set(false);
                throw new OutboxTransportException("KAFKA_SEND_TIMEOUT", "timeout", null);
            }

            @Override
            public boolean ready() {
                return ready.get();
            }
        });

        OutboxRelayRunResult result = relay.processDueBatch();

        assertEquals(new OutboxRelayRunResult(3, 0, 1, 0), result);
        assertEquals(1, store.attempts("m-a"), "the timed-out send counts");
        assertEquals("PENDING", store.status("m-b"));
        assertEquals(0, store.attempts("m-b"), "handed back untried");
        assertEquals(0, store.attempts("m-c"), "handed back untried");
        assertEquals(List.of(), published);
    }

    @Test
    void aMessageTheTransportCannotTakeSpendsNoAttemptAndItsTypeWaitsWhileTheOthersGoOn() {
        // Standard-link plan §10.28: one try of the refused type in this pass, and the rest of the pass goes on.
        InMemoryStore store = new InMemoryStore();
        OffsetDateTime now = OffsetDateTime.now(CLOCK);
        store.append(typed("m-a", "Refused", "key-1", now.minusSeconds(3)));
        store.append(typed("m-b", "Refused", "key-2", now.minusSeconds(2)));
        store.append(typed("m-c", "Taken", "key-3", now.minusSeconds(1)));
        List<String> tried = new ArrayList<>();
        List<String> waits = new ArrayList<>();
        OutboxRelay relay = new OutboxRelay("relay-a", store, refusing("Refused", tried), POLICY, CLOCK,
            ignored -> Duration.ZERO, new OutboxRelayMetrics() {
                @Override
                public void recordWait(String messageType, String errorCode) {
                    waits.add(messageType + " " + errorCode);
                }
            }, MessageTracing.NOOP);

        OutboxRelayRunResult result = relay.processDueBatch();

        assertEquals(List.of("m-a", "m-c"), tried);
        assertEquals(List.of("Refused KAFKA_ACCESS_DENIED"), waits);
        assertEquals(new OutboxRelayRunResult(3, 1, 0, 0), result);
        assertEquals("PENDING", store.status("m-a"));
        assertEquals(0, store.attempts("m-a"), "the refusal costs no attempt");
        assertEquals("KAFKA_ACCESS_DENIED", store.error("m-a"));
        assertEquals(now.plusSeconds(5), store.availableAt("m-a"));
        assertEquals("PENDING", store.status("m-b"));
        assertEquals(0, store.attempts("m-b"), "handed back untried");
        assertEquals("PUBLISHED", store.status("m-c"));
    }

    @Test
    void aMessageThatDoesNotLeaveHoldsBackNoOtherTypeOfItsKey() {
        // Root BRX-RS-MESSAGE-027 orders the messages of one key within their type, and EventBusCapability promises no more:
        // one type the broker refuses must not keep all that a tenant or an order sends from leaving.
        InMemoryStore store = new InMemoryStore();
        OffsetDateTime now = OffsetDateTime.now(CLOCK);
        store.append(typed("refused", "Refused", "key-1", now.minusSeconds(6)));
        store.append(typed("other-1", "Taken", "key-1", now.minusSeconds(5)));
        store.append(typed("failed", "Failing", "key-2", now.minusSeconds(4)));
        store.append(typed("other-2", "Taken", "key-2", now.minusSeconds(3)));
        store.append(typed("behind", "Failing", "key-2", now.minusSeconds(2)));
        List<String> tried = new ArrayList<>();
        OutboxRelay relay = relay(store, message -> {
            tried.add(message.messageId());
            if (message.messageType().equals("Refused")) {
                throw OutboxTransportException.typeUnavailable("KAFKA_ACCESS_DENIED", "denied", null);
            }
            if (message.messageType().equals("Failing")) {
                throw new OutboxTransportException("KAFKA_TIMEOUT", "timeout", null);
            }
        });

        relay.processDueBatch();

        assertEquals(List.of("refused", "other-1", "failed", "other-2"), tried, "a later one of the same type still waits");
        assertEquals("PUBLISHED", store.status("other-1"));
        assertEquals("PUBLISHED", store.status("other-2"));
        assertEquals(0, store.attempts("behind"));
    }

    @Test
    void aTypeThatWaitsTakesNoPlaceInTheBatchUntilItsWaitEnds() {
        // Standard-link plan §10.28, D87: messages that wait no longer leave by being parked, so a backlog of a refused
        // type must not fill every batch and hold the other types back.
        InMemoryStore store = new InMemoryStore();
        OffsetDateTime now = OffsetDateTime.now(CLOCK);
        for (int i = 1; i <= 4; i++) {
            store.append(typed("m-" + i, "Refused", "key-" + i, now.minusSeconds(10 - i)));
        }
        store.append(typed("m-taken", "Taken", "key-5", now.minusSeconds(1)));
        MovingClock clock = new MovingClock();
        List<String> tried = new ArrayList<>();
        OutboxRelay relay = relay(store, refusing("Refused", tried), new OutboxRelayPolicy(2, 3, Duration.ofSeconds(30),
            Duration.ofSeconds(5), Duration.ZERO, OutboxRelayPolicy.DEFAULT_RETRY_BACKOFF_MAX,
                OutboxRelayPolicy.DEFAULT_MAX_WAIT), clock);

        relay.processDueBatch();
        clock.forward(Duration.ofSeconds(1));
        relay.processDueBatch();

        assertEquals(List.of("m-1", "m-taken"), tried, "the second pass claims past the backlog");
        assertEquals("PUBLISHED", store.status("m-taken"));

        clock.forward(Duration.ofSeconds(4));
        relay.processDueBatch();

        assertEquals(List.of("m-1", "m-taken", "m-2"), tried, "when the wait ends the type's next message gets its try");
    }

    @Test
    void typesWhoseSendsTimeOutDoNotKeepTheOthersFromTheirTurn() {
        // Point 7a of the 22: while one of two such types was tried, the pause of the other one ended. The backlogs of the
        // two filled every batch in turn, and a message of a healthy type left after more than an hour.
        Duration waited = firstHealthyLeavesAfter(message -> true);

        assertTrue(waited.toSeconds() <= 21, "after one try of each, but it took " + waited);
    }

    @Test
    void typesThatKafkaTakesInPartDoNotKeepTheOthersFromTheirTurnEither() {
        // One broker answers nothing: a third of the partitions of each topic. Each of the two types comes back with the
        // first of its messages that leaves.
        Duration waited = firstHealthyLeavesAfter(message -> message.partitionKey().hashCode() % 3 == 0);

        assertTrue(waited.toSeconds() <= 60, "it took " + waited);
    }

    /** Two types with 200 older messages each, some or all of which run into a time limit of 10 seconds. */
    private static Duration firstHealthyLeavesAfter(Predicate<CanonicalOutboxMessage> timesOut) {
        InMemoryOutboxStore store = new InMemoryOutboxStore();
        MovingClock clock = new MovingClock();
        OffsetDateTime start = OffsetDateTime.now(clock);
        for (int i = 0; i < 200; i++) {
            store.append(typed("slow-a-" + i, "SlowA", "key-" + i, start.minusSeconds(600 - i)));
            store.append(typed("slow-b-" + i, "SlowB", "key-" + i, start.minusSeconds(600 - i)));
        }
        store.append(typed("healthy", "Healthy", "key-1", start.minusSeconds(1)));
        AtomicReference<Duration> left = new AtomicReference<>();
        OutboxRelay relay = new OutboxRelay("relay-a", store, message -> {
            if (message.messageType().equals("Healthy")) {
                left.set(Duration.between(start, OffsetDateTime.now(clock)));
            } else if (timesOut.test(message)) {
                clock.forward(Duration.ofSeconds(10));
                throw OutboxTransportException.typeUnavailable("KAFKA_SEND_TIMEOUT", "timeout", null);
            }
        }, POLICY, clock, ignored -> Duration.ZERO, OutboxRelayMetrics.NOOP, MessageTracing.NOOP);
        for (int pass = 0; pass < 1_000 && left.get() == null; pass++) {
            relay.processDueBatch();
            clock.forward(Duration.ofSeconds(1));
        }
        return left.get();
    }

    @Test
    void thePausesOfATypeGrowWithItsRefusalsAndNotWithThoseOfOneMessage() {
        // Each try falls on another key, whose message has not been refused before.
        InMemoryStore store = new InMemoryStore();
        OffsetDateTime now = OffsetDateTime.now(CLOCK);
        for (int i = 1; i <= 7; i++) {
            store.append(typed("m-" + i, "Refused", "key-" + i, now.minusSeconds(10 - i)));
        }
        MovingClock clock = new MovingClock();
        List<Long> triedAfter = new ArrayList<>();
        OutboxRelay relay = relay(store, message -> {
            triedAfter.add(Duration.between(now, OffsetDateTime.now(clock)).toSeconds());
            throw OutboxTransportException.typeUnavailable("KAFKA_ACCESS_DENIED", "refused", null);
        }, POLICY, clock);

        for (int second = 0; second <= 200; second++) {
            relay.processDueBatch();
            clock.forward(Duration.ofSeconds(1));
        }

        assertEquals(List.of(0L, 5L, 15L, 35L, 75L, 135L, 195L), triedAfter);
    }

    @Test
    void aRefusedTypeWhoseMessageIsDueAMomentLaterGetsItsNextTurnSoon() {
        // The pause of the type and that of the message carry a jitter each.
        InMemoryStore store = new InMemoryStore();
        OffsetDateTime start = OffsetDateTime.now(CLOCK);
        store.append(typed("m-1", "Refused", "key-1", start));
        MovingClock clock = new MovingClock();
        List<Long> triedAfter = new ArrayList<>();
        OutboxRelay relay = relay(store, message -> {
            triedAfter.add(Duration.between(start, OffsetDateTime.now(clock)).toSeconds());
            throw OutboxTransportException.typeUnavailable("KAFKA_ACCESS_DENIED", "refused", null);
        }, POLICY, clock);

        for (int second = 0; second <= 160; second++) {
            if (second == 76) {
                store.dueAgain("m-1", start.plusSeconds(137));
            }
            relay.processDueBatch();
            clock.forward(Duration.ofSeconds(1));
        }

        assertEquals(List.of(0L, 5L, 15L, 35L, 75L, 140L), triedAfter);
    }

    @Test
    void aTryDuringWhichTheClockJumpsKeepsTheTypeNoLongerThanAMinute() {
        // A host that was suspended while it sent counts that time as the try's.
        InMemoryStore store = new InMemoryStore();
        OffsetDateTime start = OffsetDateTime.now(CLOCK);
        store.append(typed("m-1", "Refused", "key-1", start));
        MovingClock clock = new MovingClock();
        List<Long> triedAfter = new ArrayList<>();
        OutboxRelay relay = relay(store, message -> {
            triedAfter.add(Duration.between(start, OffsetDateTime.now(clock)).toSeconds());
            if (triedAfter.size() == 1) {
                clock.forward(Duration.ofHours(1));
            }
            throw OutboxTransportException.typeUnavailable("KAFKA_SEND_TIMEOUT", "timeout", null);
        }, POLICY, clock);

        for (int pass = 0; pass <= 62; pass++) {
            relay.processDueBatch();
            clock.forward(Duration.ofSeconds(1));
        }

        assertEquals(List.of(0L, 3660L), triedAfter);
    }

    @Test
    void aQuickRefusalDoesNotCutShortWhatTheOthersGetForALongOne() {
        InMemoryStore store = new InMemoryStore();
        OffsetDateTime start = OffsetDateTime.now(CLOCK);
        store.append(typed("m-slow", "Slow", "key-1", start.minusSeconds(2)));
        store.append(typed("m-quick", "Quick", "key-2", start.minusSeconds(1)));
        MovingClock clock = new MovingClock();
        List<Long> triedAfter = new ArrayList<>();
        OutboxRelay relay = relay(store, message -> {
            triedAfter.add(Duration.between(start, OffsetDateTime.now(clock)).toSeconds());
            if (message.messageId().equals("m-slow")) {
                clock.forward(Duration.ofSeconds(30));
            }
            throw OutboxTransportException.typeUnavailable("KAFKA_BROKER_UNAVAILABLE", "refused", null);
        }, POLICY, clock);

        relay.processDueBatch();
        while (triedAfter.size() < 3) {
            clock.forward(Duration.ofSeconds(1));
            relay.processDueBatch();
        }

        assertEquals(List.of(0L, 30L, 60L), triedAfter);
    }

    @Test
    void aRefusedTypeGoesWithTheOthersAgainOnceOneOfItsMessagesLeaves() {
        InMemoryStore store = new InMemoryStore();
        OffsetDateTime now = OffsetDateTime.now(CLOCK);
        for (int i = 1; i <= 5; i++) {
            store.append(typed("m-" + i, "Refused", "key-" + i, now.minusSeconds(10 - i)));
        }
        MovingClock clock = new MovingClock();
        AtomicBoolean refusing = new AtomicBoolean(true);
        List<String> left = new ArrayList<>();
        OutboxRelay relay = relay(store, message -> {
            if (refusing.get()) {
                throw OutboxTransportException.typeUnavailable("KAFKA_ACCESS_DENIED", "refused", null);
            }
            left.add(message.messageId());
        }, new OutboxRelayPolicy(2, 3, Duration.ofSeconds(30), Duration.ofSeconds(5), Duration.ZERO,
            OutboxRelayPolicy.DEFAULT_RETRY_BACKOFF_MAX, OutboxRelayPolicy.DEFAULT_MAX_WAIT), clock);

        relay.processDueBatch();
        refusing.set(false);
        clock.forward(Duration.ofSeconds(4));
        relay.processDueBatch();
        assertEquals(List.of(), left, "its pause is not over");

        clock.forward(Duration.ofSeconds(1));
        relay.processDueBatch();
        assertEquals(List.of("m-2", "m-3"), left, "a batch of its own");

        relay.processDueBatch();
        relay.processDueBatch();
        assertEquals(List.of("m-2", "m-3", "m-4", "m-5", "m-1"), left, "without a pause");
    }

    @Test
    void aRefusedTypeIsNotTriedInAPassThatLostItsTransport() {
        // Kafka design D21: once the broker is gone, a try would only run into its time limit.
        InMemoryStore store = new InMemoryStore();
        OffsetDateTime now = OffsetDateTime.now(CLOCK);
        store.append(typed("m-refused", "Refused", "key-1", now.minusSeconds(3)));
        MovingClock clock = new MovingClock();
        AtomicBoolean ready = new AtomicBoolean(true);
        List<String> tried = new ArrayList<>();
        OutboxRelay relay = relay(store, new OutboxTransport() {
            @Override
            public void publish(CanonicalOutboxMessage message) {
                tried.add(message.messageId());
                ready.set(!message.messageType().equals("Last"));
                throw OutboxTransportException.typeUnavailable("KAFKA_BROKER_UNAVAILABLE", "gone", null);
            }

            @Override
            public boolean ready() {
                return ready.get();
            }
        }, POLICY, clock);

        relay.processDueBatch();
        clock.forward(Duration.ofSeconds(5));
        store.append(typed("m-last", "Last", "key-2", now));
        relay.processDueBatch();

        assertEquals(List.of("m-refused", "m-last"), tried);
    }

    @Test
    void aMessageThatWaitsDoesNotKeepTheOtherKeysOfItsTypeFromTheirTurn() {
        // Standard-link plan §10.28, D87: one partition of a topic refuses writes and the others do not. The refused
        // message goes behind the others, or the oldest message would take every try and freeze the whole type.
        InMemoryStore store = new InMemoryStore();
        OffsetDateTime now = OffsetDateTime.now(CLOCK);
        store.append(typed("m-refused", "Partly", "key-1", now.minusSeconds(3)));
        store.append(typed("m-b", "Partly", "key-2", now.minusSeconds(2)));
        store.append(typed("m-c", "Partly", "key-3", now.minusSeconds(1)));
        MovingClock clock = new MovingClock();
        List<String> tried = new ArrayList<>();
        OutboxRelay relay = relay(store, message -> {
            tried.add(message.messageId());
            if ("m-refused".equals(message.messageId())) {
                throw OutboxTransportException.typeUnavailable("KAFKA_BROKER_UNAVAILABLE", "too few replicas", null);
            }
        }, POLICY, clock);

        relay.processDueBatch();
        clock.forward(Duration.ofSeconds(5));
        relay.processDueBatch();

        assertEquals(List.of("m-refused", "m-b", "m-c", "m-refused"), tried);
        assertEquals("PUBLISHED", store.status("m-b"));
        assertEquals("PUBLISHED", store.status("m-c"));
        assertEquals("PENDING", store.status("m-refused"));
    }

    @Test
    void aDeliveryOnlyTheSubscriberCannotTakeHoldsBackItsKeyAndNotItsType() {
        // Kafka design §14 K11: what one subscriber cannot take says nothing about the other messages of the type.
        InMemoryStore store = new InMemoryStore();
        OffsetDateTime now = OffsetDateTime.now(CLOCK);
        store.append(typed("m-a", "Partly", "key-1", now.minusSeconds(2)));
        store.append(typed("m-b", "Partly", "key-2", now.minusSeconds(1)));
        OutboxRelay relay = relay(store, message -> {
            if ("m-a".equals(message.messageId())) {
                throw OutboxTransportException.unavailable("EVENT_OWNER_UNAVAILABLE", "database down", null);
            }
        });

        relay.processDueBatch();

        assertEquals("PENDING", store.status("m-a"));
        assertEquals(0, store.attempts("m-a"));
        assertEquals("PUBLISHED", store.status("m-b"));
    }

    @Test
    void aMessageThatWaitsSpendsNoAttemptAndLeavesWhenTheTransportTakesIt() {
        InMemoryStore store = new InMemoryStore();
        store.append(typed("m-a", "Refused", "key-1", OffsetDateTime.now(CLOCK).minusSeconds(1)));
        MovingClock clock = new MovingClock();
        AtomicBoolean refusing = new AtomicBoolean(true);
        List<String> tried = new ArrayList<>();
        OutboxTransport refusal = refusing("Refused", tried);
        OutboxRelay relay = relay(store, new OutboxTransport() {
            @Override
            public void publish(CanonicalOutboxMessage message) {
                if (refusing.get()) {
                    refusal.publish(message);
                }
            }
        }, POLICY, clock);

        for (int times = 1; times <= POLICY.maxAttempts() + 2; times++) {
            relay.processDueBatch();
            clock.forward(POLICY.waitAfter(times));
        }

        assertEquals(POLICY.maxAttempts() + 2, tried.size());
        assertEquals("PENDING", store.status("m-a"));
        assertEquals(0, store.attempts("m-a"));

        refusing.set(false);
        relay.processDueBatch();

        assertEquals("PUBLISHED", store.status("m-a"));
        assertEquals(1, store.attempts("m-a"), "the send that succeeded is the only attempt");
    }

    @Test
    void thePausesOfAWaitGrowAndCarryJitter() {
        // Root BRX-RS-RESILIENCE-002: a wait costs no attempt, so its tries need the backoff and the jitter themselves.
        InMemoryStore store = new InMemoryStore();
        store.append(typed("m-a", "Refused", "key-1", OffsetDateTime.now(CLOCK).minusSeconds(1)));
        MovingClock clock = new MovingClock();
        OutboxRelay relay = new OutboxRelay("relay-a", store, refusing("Refused", new ArrayList<>()), POLICY, clock,
            times -> Duration.ofMillis(times), OutboxRelayMetrics.NOOP, MessageTracing.NOOP);

        for (int times = 1; times <= 7; times++) {
            relay.processDueBatch();

            Duration pause = POLICY.waitAfter(times).plusMillis(times);
            assertEquals(OffsetDateTime.now(clock).plus(pause), store.availableAt("m-a"), "after wait " + times);
            clock.forward(pause);
        }
        assertEquals(Duration.ofMinutes(1), POLICY.waitAfter(7), "the pauses reached their bound");
    }

    @Test
    void aMessageThatHasWaitedItsLimitIsParkedWithWhatItWaitedFor() {
        // Root BRX-RS-RESILIENCE-002, MESSAGE-028 (standard-link plan D91).
        InMemoryStore store = new InMemoryStore();
        store.append(typed("m-a", "Refused", "key-1", OffsetDateTime.now(CLOCK).minusSeconds(1)));
        MovingClock clock = new MovingClock();
        OutboxRelay relay = relay(store, refusing("Refused", new ArrayList<>()), waitingAMinute(), clock);

        relay.processDueBatch();
        clock.forward(Duration.ofSeconds(59));
        OutboxRelayRunResult beforeTheLimit = relay.processDueBatch();

        assertEquals(0, beforeTheLimit.parked());
        assertEquals("PENDING", store.status("m-a"));

        clock.forward(Duration.ofSeconds(10));
        OutboxRelayRunResult atTheLimit = relay.processDueBatch();

        assertEquals(1, atTheLimit.parked());
        assertEquals("PARKED", store.status("m-a"));
        assertEquals("KAFKA_ACCESS_DENIED", store.error("m-a"));
    }

    @Test
    void aWaitCountsFromTheFirstRefusalNotFromTheMessagesAge() {
        // A message that sat in a backlog has not waited: it was never refused.
        InMemoryStore store = new InMemoryStore();
        store.append(typed("m-a", "Refused", "key-1", OffsetDateTime.now(CLOCK).minusDays(3)));
        OutboxRelay relay = relay(store, refusing("Refused", new ArrayList<>()), waitingAMinute(), new MovingClock());

        relay.processDueBatch();

        assertEquals("PENDING", store.status("m-a"));
    }

    @Test
    void theLaterMessagesOfAKeyHaveNotWaitedSoALongOutageParksOneMessageOfAKeyPerLimit() {
        // Standard-link plan D91: the message behind has not been refused, and leaves by itself once the outage ends.
        // The type keeps waiting too: the refusal says the same of the next message, which gets its try after the pause.
        InMemoryStore store = new InMemoryStore();
        OffsetDateTime now = OffsetDateTime.now(CLOCK);
        store.append(typed("m-a", "Refused", "key-1", now.minusSeconds(2)));
        MovingClock clock = new MovingClock();
        List<String> tried = new ArrayList<>();
        OutboxRelay relay = relay(store, refusing("Refused", tried), waitingAMinute(), clock);

        relay.processDueBatch();
        // Written while the first one waits: this store hands out what has been due longest, whatever its key.
        store.append(typed("m-b", "Refused", "key-1", now.plusSeconds(30)));
        store.dueAgain("m-b", now.plusSeconds(30));
        clock.forward(Duration.ofMinutes(1));
        relay.processDueBatch();

        assertEquals("PARKED", store.status("m-a"));
        assertEquals("PENDING", store.status("m-b"));
        assertEquals(0, store.attempts("m-b"));
        assertEquals(List.of("m-a", "m-a"), tried, "the type still waits");

        clock.forward(waitingAMinute().waitAfter(2));
        relay.processDueBatch();

        assertEquals(List.of("m-a", "m-a", "m-b"), tried);
        assertEquals("PENDING", store.status("m-b"), "its own wait starts with its first refusal");
    }

    @Test
    void aMessageParkedAtItsLimitHoldsNothingBack() {
        // Root BRX-RS-MESSAGE-028: as any parked message, it is passed by the later messages of its key.
        InMemoryStore store = new InMemoryStore();
        OffsetDateTime now = OffsetDateTime.now(CLOCK);
        store.append(typed("m-a", "Partly", "key-1", now.minusSeconds(2)));
        store.append(typed("m-b", "Partly", "key-1", now.minusSeconds(1)));
        MovingClock clock = new MovingClock();
        OutboxRelay relay = relay(store, message -> {
            if ("m-a".equals(message.messageId())) {
                throw OutboxTransportException.unavailable("EVENT_OWNER_UNAVAILABLE", "database down", null);
            }
        }, waitingAMinute(), clock);

        relay.processDueBatch();
        assertEquals("PENDING", store.status("m-b"), "it waits behind the earlier message of its key");
        store.dueAgain("m-b", now.plusSeconds(30));
        clock.forward(Duration.ofMinutes(1));
        relay.processDueBatch();

        assertEquals("PARKED", store.status("m-a"));
        assertEquals("PUBLISHED", store.status("m-b"), "in the pass that parked the earlier one");
    }

    @Test
    void aTransportLostAsAMessageReachesItsLimitHandsTheRestBackUntried() {
        InMemoryStore store = new InMemoryStore();
        OffsetDateTime now = OffsetDateTime.now(CLOCK);
        store.append(typed("m-a", "Partly", "key-1", now.minusSeconds(2)));
        MovingClock clock = new MovingClock();
        AtomicBoolean ready = new AtomicBoolean(true);
        List<String> tried = new ArrayList<>();
        OutboxRelay relay = relay(store, new OutboxTransport() {
            @Override
            public void publish(CanonicalOutboxMessage message) {
                tried.add(message.messageId());
                ready.set(tried.size() == 1);
                throw OutboxTransportException.unavailable("EVENT_OWNER_UNAVAILABLE", "database down", null);
            }

            @Override
            public boolean ready() {
                return ready.get();
            }
        }, waitingAMinute(), clock);

        relay.processDueBatch();
        store.append(typed("m-b", "Partly", "key-2", now.plusSeconds(30)));
        store.dueAgain("m-b", now.plusSeconds(30));
        clock.forward(Duration.ofMinutes(1));
        relay.processDueBatch();

        assertEquals("PARKED", store.status("m-a"));
        assertEquals(List.of("m-a", "m-a"), tried, "the later one only waits for the transport");
        assertEquals("PENDING", store.status("m-b"));
    }

    @Test
    void aPauseOfTheTransportCountsAgainstNoMessage() {
        // Kafka design D21: nothing is tried while the transport is gone, however long, so nothing may be parked for it.
        InMemoryStore store = new InMemoryStore();
        store.append(typed("m-a", "Refused", "key-1", OffsetDateTime.now(CLOCK).minusSeconds(1)));
        MovingClock clock = new MovingClock();
        AtomicBoolean ready = new AtomicBoolean(true);
        OutboxTransport refusal = refusing("Refused", new ArrayList<>());
        OutboxRelay relay = relay(store, new OutboxTransport() {
            @Override
            public void publish(CanonicalOutboxMessage message) {
                refusal.publish(message);
            }

            @Override
            public boolean ready() {
                return ready.get();
            }
        }, waitingAMinute(), clock);

        relay.processDueBatch();
        ready.set(false);
        relay.processDueBatch();
        clock.forward(Duration.ofHours(30));
        ready.set(true);
        relay.processDueBatch();

        assertEquals("PENDING", store.status("m-a"));
    }

    @Test
    void aMomentWithoutTheTransportDoesNotStartAWaitAgain() {
        // A probe that fails once says nothing about what keeps refusing the message: a broker that flaps must not keep
        // the wait from its limit. Only the moment itself is left out.
        InMemoryStore store = new InMemoryStore();
        store.append(typed("m-a", "Refused", "key-1", OffsetDateTime.now(CLOCK).minusSeconds(1)));
        MovingClock clock = new MovingClock();
        AtomicBoolean ready = new AtomicBoolean(true);
        OutboxTransport refusal = refusing("Refused", new ArrayList<>());
        OutboxRelay relay = relay(store, new OutboxTransport() {
            @Override
            public void publish(CanonicalOutboxMessage message) {
                refusal.publish(message);
            }

            @Override
            public boolean ready() {
                return ready.get();
            }
        }, waitingAMinute(), clock);

        relay.processDueBatch();
        clock.forward(Duration.ofSeconds(50));
        ready.set(false);
        relay.processDueBatch();
        clock.forward(Duration.ofSeconds(20));
        ready.set(true);
        relay.processDueBatch();
        assertEquals("PENDING", store.status("m-a"), "it has waited 50 seconds: the 20 without the transport do not count");

        clock.forward(Duration.ofSeconds(10));
        relay.processDueBatch();

        assertEquals("PARKED", store.status("m-a"));
    }

    @Test
    void aTransportLostInAPassLeavesTheTimeUntilItIsBackOutOfTheWaitToo() {
        InMemoryStore store = new InMemoryStore();
        store.append(typed("m-a", "Refused", "key-1", OffsetDateTime.now(CLOCK).minusSeconds(1)));
        MovingClock clock = new MovingClock();
        AtomicBoolean ready = new AtomicBoolean(true);
        AtomicBoolean losing = new AtomicBoolean();
        OutboxTransport refusal = refusing("Refused", new ArrayList<>());
        OutboxRelay relay = relay(store, new OutboxTransport() {
            @Override
            public void publish(CanonicalOutboxMessage message) {
                if (losing.get()) {
                    ready.set(false);
                }
                refusal.publish(message);
            }

            @Override
            public boolean ready() {
                return ready.get();
            }
        }, waitingAMinute(), clock);

        relay.processDueBatch();
        clock.forward(Duration.ofSeconds(50));
        losing.set(true);
        relay.processDueBatch();
        losing.set(false);
        clock.forward(Duration.ofSeconds(20));
        ready.set(true);
        relay.processDueBatch();
        assertEquals("PENDING", store.status("m-a"), "it has waited 50 seconds: the 20 without the transport do not count");

        clock.forward(Duration.ofSeconds(20));
        relay.processDueBatch();

        assertEquals("PARKED", store.status("m-a"), "the 50 seconds it waited before still count");
    }

    @Test
    void aMessageThatLeftOrWasParkedStartsAnyLaterWaitAgain() {
        // A replay brings the same message back: the time it waited before must not park it at its first refusal.
        InMemoryStore store = new InMemoryStore();
        store.append(typed("m-parked", "Refused", "key-1", OffsetDateTime.now(CLOCK).minusSeconds(2)));
        store.append(typed("m-sent", "Partly", "key-2", OffsetDateTime.now(CLOCK).minusSeconds(1)));
        MovingClock clock = new MovingClock();
        AtomicBoolean refusing = new AtomicBoolean(true);
        OutboxRelay relay = relay(store, message -> {
            boolean always = "Refused".equals(message.messageType());
            if (always || refusing.get()) {
                throw OutboxTransportException.unavailable("EVENT_OWNER_UNAVAILABLE", "database down", null);
            }
        }, waitingAMinute(), clock);

        relay.processDueBatch();
        clock.forward(Duration.ofMinutes(1));
        refusing.set(false);
        relay.processDueBatch();
        assertEquals("PARKED", store.status("m-parked"));
        assertEquals("PUBLISHED", store.status("m-sent"));

        store.dueAgain("m-parked", OffsetDateTime.now(clock));
        store.dueAgain("m-sent", OffsetDateTime.now(clock));
        clock.forward(Duration.ofMinutes(1));
        refusing.set(true);
        relay.processDueBatch();

        assertEquals("PENDING", store.status("m-parked"));
        assertEquals("PENDING", store.status("m-sent"));
    }

    @Test
    void aTransportLostWhileAMessageWaitsHandsTheRestBackUntried() {
        // Kafka design D21 with a send that timed out, which no longer costs an attempt (standard-link plan D86).
        InMemoryStore store = new InMemoryStore();
        OffsetDateTime now = OffsetDateTime.now(CLOCK);
        store.append(typed("m-a", "Refused", "key-1", now.minusSeconds(3)));
        store.append(typed("m-b", "Taken", "key-2", now.minusSeconds(2)));
        AtomicBoolean ready = new AtomicBoolean(true);
        List<String> tried = new ArrayList<>();
        OutboxRelay relay = relay(store, new OutboxTransport() {
            @Override
            public void publish(CanonicalOutboxMessage message) {
                tried.add(message.messageId());
                ready.set(false);
                throw OutboxTransportException.typeUnavailable("KAFKA_SEND_TIMEOUT", "timeout", null);
            }

            @Override
            public boolean ready() {
                return ready.get();
            }
        });

        relay.processDueBatch();

        assertEquals(List.of("m-a"), tried, "the other type is not tried: the transport is gone");
        assertEquals(0, store.attempts("m-a"));
        assertEquals(0, store.attempts("m-b"));
        assertEquals("PENDING", store.status("m-b"));
    }

    @Test
    void aPassCutShortByStoppingCostsNoAttempt() {
        InMemoryStore store = new InMemoryStore();
        OffsetDateTime now = OffsetDateTime.now(CLOCK);
        store.add("m-a", "key-1", now.minusSeconds(2));
        store.add("m-b", "key-2", now.minusSeconds(1));
        OutboxRelay relay = relay(store, message -> {
            Thread.currentThread().interrupt();
            throw new OutboxTransportException("KAFKA_SEND_INTERRUPTED", "interrupted", null);
        });

        try {
            OutboxRelayRunResult result = relay.processDueBatch();

            assertEquals(new OutboxRelayRunResult(2, 0, 0, 0), result);
            assertEquals("PENDING", store.status("m-a"));
            assertEquals(0, store.attempts("m-a"), "an interrupted send is not a failed attempt");
            assertEquals(0, store.attempts("m-b"));
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void aRelayWhosePassesHangOrFailShowsNoProgress() {
        // Hardening item 12: the gauges a pass writes stand still then, at values that look well, and no alert fired.
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        MovingClock clock = new MovingClock();
        AtomicReference<RuntimeException> database = new AtomicReference<>();
        InMemoryStore store = new InMemoryStore() {
            @Override
            public List<CanonicalOutboxMessage> claimDue(String relayOwner, OffsetDateTime now, Duration leaseDuration,
                    int batchSize, Set<String> leftOutTypes) {
                if (database.get() != null) {
                    throw database.get();
                }
                return super.claimDue(relayOwner, now, leaseDuration, batchSize, leftOutTypes);
            }
        };
        store.add("m-1", 0);
        store.add("m-2", 0);
        List<Double> whileSending = new ArrayList<>();
        OutboxRelay relay = new OutboxRelay("relay-a", store, message -> {
            whileSending.add(lastPass(registry));
            clock.forward(Duration.ofSeconds(30));
        }, POLICY, clock, ignored -> Duration.ZERO,
            MicrometerOutboxRelayMetrics.factory(() -> registry).forOutbox("orders_outbox"), MessageTracing.NOOP);
        double start = clock.instant().getEpochSecond();

        relay.processDueBatch();

        assertEquals(List.of(start, start + 30), whileSending, "each message of a long pass is progress");
        assertEquals(start + 60, lastPass(registry), "so is the end of a pass");

        database.set(new IllegalStateException("permission denied for table orders_outbox"));
        clock.forward(Duration.ofMinutes(5));
        assertThrows(IllegalStateException.class, relay::processDueBatch);
        assertEquals(start + 60, lastPass(registry), "a pass that fails is none");

        database.set(null);
        relay.processDueBatch();
        assertEquals(start + 360, lastPass(registry));
    }

    private static double lastPass(MeterRegistry registry) {
        Gauge gauge = registry.find("brix.outbox.relay.last.pass").tag("outbox", "orders_outbox").gauge();
        return gauge == null ? Double.NaN : gauge.value();
    }

    @Test
    void drainStopsNewClaims() {
        InMemoryStore store = new InMemoryStore();
        store.add("m-5", 0);
        OutboxRelay relay = relay(store, ignored -> {
        });

        relay.drain();
        OutboxRelayRunResult result = relay.processDueBatch();

        assertEquals(new OutboxRelayRunResult(0, 0, 0, 0), result);
        assertEquals("PENDING", store.status("m-5"));
    }

    @Test
    void secondRelayCannotClaimMessageWithActiveLease() {
        InMemoryStore store = new InMemoryStore();
        store.add("m-6", 0);

        List<CanonicalOutboxMessage> firstClaim =
            store.claimDue("relay-a", OffsetDateTime.now(CLOCK), Duration.ofSeconds(30), 1, Set.of());
        List<CanonicalOutboxMessage> secondClaim =
            store.claimDue("relay-b", OffsetDateTime.now(CLOCK).plusSeconds(1), Duration.ofSeconds(30), 1, Set.of());

        assertEquals(1, firstClaim.size());
        assertTrue(secondClaim.isEmpty());
        assertEquals("relay-a", store.claimOwner("m-6"));
    }

    private static OutboxRelay relay(InMemoryStore store, OutboxTransport transport) {
        return relay(store, transport, POLICY, CLOCK);
    }

    private static OutboxRelayPolicy waitingAMinute() {
        return new OutboxRelayPolicy(10, 3, Duration.ofSeconds(30), Duration.ofSeconds(5), Duration.ZERO,
            OutboxRelayPolicy.DEFAULT_RETRY_BACKOFF_MAX, Duration.ofMinutes(1));
    }

    private static OutboxRelay relay(InMemoryStore store, OutboxTransport transport, OutboxRelayPolicy policy, Clock clock) {
        return new OutboxRelay("relay-a", store, transport, policy, clock, ignored -> Duration.ZERO,
            OutboxRelayMetrics.NOOP, MessageTracing.NOOP);
    }

    /** A transport that takes every type but one, and records what it was asked to send. */
    private static OutboxTransport refusing(String refusedType, List<String> tried) {
        return message -> {
            tried.add(message.messageId());
            if (refusedType.equals(message.messageType())) {
                throw OutboxTransportException.typeUnavailable("KAFKA_ACCESS_DENIED", "refused", null);
            }
        };
    }

    private static CanonicalOutboxMessage typed(String id, String type, String partitionKey, OffsetDateTime occurredAt) {
        CanonicalOutboxMessage message = message(id, 0, partitionKey, occurredAt);
        return new CanonicalOutboxMessage(message.messageId(), message.eventId(), message.messageKind(), type,
            message.schemaVersion(), message.reliability(), message.producerPluginId(), message.scope(),
            message.tenantId(), partitionKey, occurredAt, message.correlationId(), message.causationId(),
            message.traceparent(), message.tracestate(), message.payload(), 0);
    }

    private static CanonicalOutboxMessage message(String id, int attemptCount, String partitionKey,
            OffsetDateTime occurredAt) {
        CanonicalOutboxMessage message = message(id, attemptCount);
        return new CanonicalOutboxMessage(message.messageId(), message.eventId(), message.messageKind(),
            message.messageType(), message.schemaVersion(), message.reliability(), message.producerPluginId(),
            message.scope(), message.tenantId(), partitionKey, occurredAt, message.correlationId(),
            message.causationId(), message.traceparent(), message.tracestate(), message.payload(), attemptCount);
    }

    private static CanonicalOutboxMessage attempt(CanonicalOutboxMessage message, int attemptCount) {
        return new CanonicalOutboxMessage(message.messageId(), message.eventId(), message.messageKind(),
            message.messageType(), message.schemaVersion(), message.reliability(), message.producerPluginId(),
            message.scope(), message.tenantId(), message.partitionKey(), message.occurredAt(), message.correlationId(),
            message.causationId(), message.traceparent(), message.tracestate(), message.payload(), attemptCount);
    }

    private static CanonicalOutboxMessage message(String id, int attemptCount) {
        return new CanonicalOutboxMessage(
            id,
            "event-" + id,
            "EVENT",
            "TenantFirstOwnerAccepted",
            "1.0.0",
            "CRITICAL",
            "platform-tenant",
            "TENANT",
            100L,
            "100",
            OffsetDateTime.now(CLOCK),
            "corr-" + id,
            null,
            "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01",
            null,
            "{\"tenantId\":100}",
            attemptCount);
    }

    private static class InMemoryStore implements TestStores.Outbox {

        private final Map<String, StoredMessage> records = new HashMap<>();

        void add(String id, int attemptCount) {
            records.put(id, new StoredMessage(message(id, attemptCount)));
        }

        void add(String id, String partitionKey, OffsetDateTime occurredAt) {
            records.put(id, new StoredMessage(message(id, 0, partitionKey, occurredAt)));
        }

        int attempts(String id) {
            return records.get(id).message.attemptCount();
        }

        String status(String id) {
            return records.get(id).status;
        }

        String claimOwner(String id) {
            return records.get(id).claimOwner;
        }

        String error(String id) {
            return records.get(id).lastErrorCode;
        }

        /** Brings a message back, as an operator's replay does. */
        void dueAgain(String id, OffsetDateTime availableAt) {
            StoredMessage record = records.get(id);
            record.status = "PENDING";
            record.availableAt = availableAt;
        }

        OffsetDateTime availableAt(String id) {
            return records.get(id).availableAt;
        }

        CanonicalOutboxMessage claimedMessage(String id) {
            return records.get(id).claimedMessage;
        }

        void append(CanonicalOutboxMessage message) {
            records.put(message.messageId(), new StoredMessage(message));
        }

        @Override
        public List<CanonicalOutboxMessage> claimDue(
                String relayOwner,
                OffsetDateTime now,
                Duration leaseDuration,
                int batchSize,
                Set<String> leftOutTypes) {
            return claim(relayOwner, now, leaseDuration, batchSize, type -> !leftOutTypes.contains(type));
        }

        @Override
        public List<CanonicalOutboxMessage> claimDueOf(String relayOwner, OffsetDateTime now, Duration leaseDuration,
                int batchSize, String messageType) {
            return claim(relayOwner, now, leaseDuration, batchSize, messageType::equals);
        }

        private List<CanonicalOutboxMessage> claim(String relayOwner, OffsetDateTime now, Duration leaseDuration,
                int batchSize, Predicate<String> types) {
            List<StoredMessage> due = records.values().stream()
                .filter(record -> types.test(record.message.messageType()))
                .filter(record -> ("PENDING".equals(record.status) && !record.availableAt.isAfter(now))
                    || ("IN_FLIGHT".equals(record.status) && record.claimUntil.isBefore(now)))
                .sorted(Comparator.comparing((StoredMessage record) -> record.availableAt)
                    .thenComparing(record -> record.message.occurredAt())
                    .thenComparing(record -> record.message.messageId()))
                .limit(batchSize)
                .toList();
            List<CanonicalOutboxMessage> claimed = new ArrayList<>();
            for (StoredMessage record : due) {
                record.status = "IN_FLIGHT";
                record.claimOwner = relayOwner;
                record.claimUntil = now.plus(leaseDuration);
                record.message = attempt(record.message, record.message.attemptCount() + 1);
                record.claimedMessage = record.message;
                claimed.add(record.message);
            }
            return claimed;
        }

        @Override
        public void markPublished(String relayOwner, String messageId, OffsetDateTime publishedAt) {
            StoredMessage record = requireOwned(relayOwner, messageId);
            record.status = "PUBLISHED";
            record.publishedAt = publishedAt;
        }

        @Override
        public void releaseForRetry(String relayOwner, String messageId, OffsetDateTime availableAt, String errorCode) {
            StoredMessage record = requireOwned(relayOwner, messageId);
            record.status = "PENDING";
            record.availableAt = availableAt;
            record.lastErrorCode = errorCode;
        }

        @Override
        public void releaseUntried(String relayOwner, String messageId) {
            StoredMessage record = requireOwned(relayOwner, messageId);
            record.status = "PENDING";
            record.claimOwner = null;
            record.message = attempt(record.message, Math.max(0, record.message.attemptCount() - 1));
        }

        @Override
        public void releaseWaiting(String relayOwner, String messageId, OffsetDateTime availableAt, String errorCode) {
            releaseUntried(relayOwner, messageId);
            StoredMessage record = records.get(messageId);
            record.availableAt = availableAt;
            record.lastErrorCode = errorCode;
        }

        @Override
        public void park(String relayOwner, String messageId, String errorCode, OffsetDateTime parkedAt) {
            StoredMessage record = requireOwned(relayOwner, messageId);
            record.status = "PARKED";
            record.lastErrorCode = errorCode;
        }

        @Override
        public OutboxBacklogSnapshot readBacklog(OffsetDateTime now) {
            long pending = records.values().stream().filter(record -> "PENDING".equals(record.status)).count();
            long inFlight = records.values().stream().filter(record -> "IN_FLIGHT".equals(record.status)).count();
            long parked = records.values().stream().filter(record -> "PARKED".equals(record.status)).count();
            return new OutboxBacklogSnapshot(pending, inFlight, parked, Duration.ZERO, Duration.ZERO);
        }

        @Override
        public List<ParkedOutboxMessage> listParked(int limit) {
            return List.of();
        }

        @Override
        public boolean replayParked(String eventId, OffsetDateTime now) {
            return false;
        }

        private StoredMessage requireOwned(String relayOwner, String messageId) {
            StoredMessage record = records.get(messageId);
            if (record == null || !relayOwner.equals(record.claimOwner) || !"IN_FLIGHT".equals(record.status)) {
                throw new IllegalStateException("message is not owned by relay");
            }
            return record;
        }
    }

    /** A clock the test moves on. */
    private static final class MovingClock extends Clock {

        private Instant now = CLOCK.instant();

        void forward(Duration by) {
            now = now.plus(by);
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
            return now;
        }
    }

    private static final class StoredMessage {

        private CanonicalOutboxMessage message;
        private CanonicalOutboxMessage claimedMessage;
        private String status = "PENDING";
        private String claimOwner;
        private OffsetDateTime claimUntil = OffsetDateTime.MIN;
        private OffsetDateTime availableAt = OffsetDateTime.now(CLOCK);
        private OffsetDateTime publishedAt;
        private String lastErrorCode;

        StoredMessage(CanonicalOutboxMessage message) {
            this.message = message;
        }
    }
}
