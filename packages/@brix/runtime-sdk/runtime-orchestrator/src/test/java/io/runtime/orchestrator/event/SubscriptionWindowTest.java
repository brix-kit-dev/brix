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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockMakers;

import io.runtime.orchestrator.event.SubscriptionDelivery.Outcome;
import io.runtime.orchestrator.event.SubscriptionDelivery.Waited;
import io.runtime.orchestrator.invocation.RunningCall;
import io.runtime.orchestrator.invocation.RuntimeInvocation;
import io.runtime.orchestrator.invocation.RuntimeInvocations;
import io.runtime.orchestrator.outbox.CanonicalOutboxMessage;
import io.runtime.sdk.plugin.AccessDecision;
import io.runtime.sdk.plugin.CallerIdentity;
import io.runtime.sdk.plugin.InvocationScope;

/**
 * What a subscription has read on a host and not finished: which message is next, which position is kept, and what
 * happens when a handler does not come back, a partition moves or the host stands still (waits and connections design
 * §3.2, D387).
 */
class SubscriptionWindowTest {

    private static final ConsumedSubscription INVOICES =
        new ConsumedSubscription("app-billing", "invoice.v1", "OrderPlaced", ConsumedSubscription.EVENT);
    private static final Duration STANDSTILL = Duration.ofSeconds(45);
    private static final String FAILED = EventDelivery.HANDLER_FAILED;
    private static final String AWAY = SubscriptionDelivery.OWNER_UNAVAILABLE;

    private final MovedClock clock = new MovedClock();
    /** The class is final, which this module's usual stand-ins cannot be. */
    private final SubscriptionDelivery delivery =
        mock(SubscriptionDelivery.class, withSettings().mockMaker(MockMakers.INLINE));
    private final SubscriptionWindow window = new SubscriptionWindow(INVOICES, delivery, STANDSTILL, clock);
    /** What the handler answers for a message, in this order, the last one ever after. Any other message it handles. */
    private final Map<String, Deque<Supplier<Outcome>>> handler = new ConcurrentHashMap<>();
    /** The deliveries as {@code id#attempt}, with {@code ~times/seconds} when the message has waited. */
    private final List<String> delivered = new CopyOnWriteArrayList<>();
    /** What the parking place was given, as {@code id code attempts}. */
    private final List<String> parked = new CopyOnWriteArrayList<>();
    private volatile BooleanSupplier parkingRefused = () -> false;
    private final CountDownLatch end = new CountDownLatch(1);

    @BeforeEach
    void handle() {
        when(delivery.receive(any(), anyInt(), any())).thenAnswer(call -> {
            String id = call.<CanonicalOutboxMessage>getArgument(0).messageId();
            Waited waited = call.getArgument(2);
            delivered.add(id + "#" + call.getArgument(1)
                + (waited.times() == 0 ? "" : "~" + waited.times() + "/" + waited.sofar().toSeconds()));
            Deque<Supplier<Outcome>> answers = handler.get(id);
            if (answers == null) {
                return Outcome.DELIVERED;
            }
            return (answers.size() > 1 ? answers.poll() : answers.peek()).get();
        });
    }

    @AfterEach
    void end() {
        end.countDown();
        window.close();
    }

    @Test
    void thePositionIsThatOfTheFirstMessageThatIsNotDone() throws Exception {
        CountDownLatch second = holds("evt-2");

        window.read(List.of(at(0, 5, "evt-1"), at(0, 6, "evt-2"), at(0, 7, "evt-3")));

        await(() -> delivered.size() == 2);
        assertEquals(Map.of(0, 6L), window.positions());
        window.kept(Map.of(0, 6L));
        assertEquals(Map.of(), window.positions(), "the broker keeps it already");
        second.countDown();
        await(() -> !window.isAtWork());
        assertEquals(Map.of(0, 8L), window.positions());
        assertEquals(List.of("evt-1#1", "evt-2#1", "evt-3#1"), delivered);
    }

    @Test
    void withoutAMessageDoneThereIsNoPositionToKeep() throws Exception {
        holds("evt-1");

        window.read(List.of(at(0, 5, "evt-1")));

        await(() -> delivered.size() == 1);
        assertEquals(Map.of(), window.positions());
    }

    @Test
    void aMessageThatFailsComesAgainBeforeTheNextOfItsPartitionAndHoldsNoOtherPartition() throws Exception {
        answers("evt-1", () -> new Outcome(SubscriptionDelivery.Kind.RETRY, FAILED, Duration.ofSeconds(1)),
            () -> new Outcome(SubscriptionDelivery.Kind.WAIT, AWAY, Duration.ofSeconds(2)),
            () -> new Outcome(SubscriptionDelivery.Kind.WAIT, AWAY, Duration.ofSeconds(4)), () -> Outcome.DELIVERED);

        window.read(List.of(at(0, 0, "evt-1"), at(0, 1, "evt-2"), at(1, 0, "evt-3")));

        await(() -> !window.isAtWork());
        assertFalse(window.reads(0), "a partition is not read on while its first message is failing");
        assertTrue(window.reads(1));
        assertFalse(window.isFull(), "and there is no room to wait for");
        later(Duration.ofMillis(999));
        assertFalse(window.isAtWork(), "its delay is not over");
        later(Duration.ofMillis(1));
        await(() -> !window.isAtWork());
        later(Duration.ofSeconds(2));
        await(() -> !window.isAtWork());
        assertEquals(Duration.ofSeconds(3), window.state().failingFor());
        later(Duration.ofSeconds(4));
        await(() -> !window.isAtWork());

        assertEquals(List.of("evt-1#1", "evt-3#1", "evt-1#2", "evt-1#2~1/3", "evt-1#2~2/7", "evt-2#1"), delivered,
            "waiting for the subscriber costs no attempt");
        assertEquals(new SubscriptionWindow.State(0, 0, Duration.ZERO, Duration.ZERO, 0), window.state());
        assertTrue(window.reads(0));
    }

    @Test
    void thePartitionsTakeTurnsWhileOneMessageGoesAtATime() throws Exception {
        CountDownLatch first = holds("evt-1");

        window.read(List.of(at(0, 0, "evt-1"), at(0, 1, "evt-2"), at(0, 2, "evt-3"), at(1, 0, "evt-4"),
            at(1, 1, "evt-5"), at(2, 0, "evt-6")));

        await(() -> delivered.size() == 1);
        clock.advance(Duration.ofSeconds(9));
        assertEquals(new SubscriptionWindow.State(6, 1, Duration.ofSeconds(9), Duration.ZERO, 0), window.state());
        first.countDown();
        await(() -> !window.isAtWork());
        assertEquals(List.of("evt-1#1", "evt-4#1", "evt-6#1", "evt-2#1", "evt-5#1", "evt-3#1"), delivered);
    }

    @Test
    void whatItsParkingPlaceDoesNotTakeIsOfferedAgainFiveSecondsLaterAndNotDeliveredAgain() throws Exception {
        answers("evt-1", () -> new Outcome(SubscriptionDelivery.Kind.PARK, FAILED, Duration.ZERO));
        parkingRefused = () -> true;

        window.read(List.of(at(0, 0, "evt-1"), at(0, 1, "evt-2")));

        await(() -> !window.isAtWork());
        parkingRefused = () -> false;
        later(SubscriptionWindow.PARK_RETRY.minusMillis(1));
        assertFalse(window.isAtWork());
        assertFalse(window.reads(0), "its partition waits until it is parked");
        assertEquals(Map.of(), window.positions());
        later(Duration.ofMillis(1));
        await(() -> !window.isAtWork());

        assertEquals(List.of("evt-1#1", "evt-2#1"), delivered);
        assertEquals(List.of("evt-1 refused", "evt-1 " + FAILED + " 1"), parked);
        verify(delivery).parked("OrderPlaced", "evt-1", FAILED, 1);
        assertEquals(Map.of(0, 2L), window.positions());
    }

    @Test
    void whatItsParkingPlaceDoesNotTakeWaitsForItsTurnSoThatTheOtherPartitionsGoOn() throws Exception {
        List.of("evt-1", "evt-2").forEach(id ->
            answers(id, () -> new Outcome(SubscriptionDelivery.Kind.PARK, FAILED, Duration.ZERO)));
        parkingRefused = () -> {
            // Each try takes so long that the other message is due again when it is over.
            clock.advance(SubscriptionWindow.PARK_RETRY);
            return !delivered.contains("evt-3#1");
        };

        window.read(List.of(at(0, 0, "evt-1"), at(1, 0, "evt-2"), at(2, 0, "evt-3")));

        await(() -> delivered.contains("evt-3#1"));
        await(() -> !window.isAtWork());
        assertEquals(List.of("evt-1 refused", "evt-2 refused", "evt-1 " + FAILED + " 1", "evt-2 " + FAILED + " 1"), parked);
        assertEquals(Map.of(0, 1L, 1, 1L, 2, 1L), window.positions());
    }

    @Test
    void aRecordThatIsNoMessageIsParkedWithoutADelivery() throws Exception {
        window.read(List.of(at(0, 3, null), at(0, 4, "evt-2")));

        await(() -> !window.isAtWork());
        assertEquals(List.of("evt-2#1"), delivered);
        assertEquals(List.of("0-3 " + SubscriptionDelivery.ENVELOPE_INVALID + " 1"), parked);
        verify(delivery).parked(null, "0-3", SubscriptionDelivery.ENVELOPE_INVALID, 1);
        assertEquals(Map.of(0, 5L), window.positions());
    }

    @Test
    void aPartitionIsReadNoFurtherThanItsPartOfTheWindow() throws Exception {
        CountDownLatch first = holds("evt-0");
        List<ReceivedRecord> records = new ArrayList<>();
        for (int offset = 0; offset < SubscriptionWindow.READ_AHEAD; offset++) {
            records.add(at(0, offset, "evt-" + offset));
        }

        window.read(records.subList(0, SubscriptionWindow.READ_AHEAD - 1));
        assertTrue(window.reads(0));
        window.read(records.subList(SubscriptionWindow.READ_AHEAD - 1, SubscriptionWindow.READ_AHEAD));

        assertFalse(window.reads(0));
        assertTrue(window.isFull());
        assertTrue(window.reads(1), "another partition is read on");
        first.countDown();
        await(() -> !window.isAtWork());
        assertTrue(window.reads(0));
        assertFalse(window.isFull());
    }

    @Test
    void thePartitionsShareWhatTheMessagesHereMayHoldTogether() throws Exception {
        CountDownLatch first = holds("evt-1");
        int half = SubscriptionWindow.MEGABYTES * 1024 * 1024 / 2;

        window.read(List.of(at(0, 0, "evt-1", half)));
        assertTrue(window.reads(0));
        window.read(List.of(at(1, 0, "evt-2", half - 1)));

        assertFalse(window.reads(0), "with two partitions, each has half");
        assertTrue(window.isFull());
        assertTrue(window.reads(1));
        first.countDown();
        await(() -> !window.isAtWork());
        assertTrue(window.reads(0));
        assertFalse(window.isFull());
    }

    @Test
    void whatIsUnderWayHasAMomentToEndWhenItsPartitionMovesAndNothingMoreOfItStarts() throws Exception {
        CountDownLatch first = holds("evt-1");
        window.read(List.of(at(0, 0, "evt-1"), at(0, 1, "evt-2")));
        await(() -> delivered.size() == 1);

        new Thread(first::countDown).start();
        window.handOver(List.of(0), Duration.ofSeconds(5));

        assertFalse(window.isAtWork());
        assertEquals(Map.of(0, 1L), window.positions(), "the next host begins with the second one");
        assertEquals(List.of("evt-1#1"), delivered);
    }

    @Test
    void nothingOfAPartitionIsParkedOnceItsPositionIsTheNextHosts() throws Exception {
        CountDownLatch first = new CountDownLatch(1);
        answers("evt-1", () -> {
            waitFor(first);
            return new Outcome(SubscriptionDelivery.Kind.PARK, FAILED, Duration.ZERO);
        });
        window.read(List.of(at(0, 0, "evt-1")));
        await(() -> delivered.size() == 1);

        window.handOver(List.of(0), Duration.ofMillis(100));
        Map<Integer, Long> positions = window.positions();
        first.countDown();
        await(() -> !window.isAtWork());

        assertEquals(Map.of(), positions, "the next host begins with this message");
        assertEquals(List.of(), parked);
    }

    @Test
    void whatComesOfAMessageWhosePartitionHasMovedDoesNotCountAlsoWhenThePartitionIsBack() throws Exception {
        CountDownLatch first = new CountDownLatch(1);
        answers("evt-1", () -> {
            waitFor(first);
            return new Outcome(SubscriptionDelivery.Kind.PARK, FAILED, Duration.ZERO);
        }, () -> Outcome.DELIVERED);
        window.read(List.of(at(0, 0, "evt-1"), at(0, 1, "evt-2")));
        await(() -> delivered.size() == 1);

        window.handOver(List.of(0), Duration.ofMillis(100));
        assertTrue(window.isAtWork(), "its moment was over before it was");
        window.drop(List.of(0));
        window.read(List.of(at(0, 0, "evt-1")));
        first.countDown();
        await(() -> !window.isAtWork());

        assertEquals(List.of(), parked);
        assertEquals(List.of("evt-1#1", "evt-1#1"), delivered);
        assertEquals(Map.of(0, 1L), window.positions());
    }

    @Test
    void aHostThatStoodStillStartsAndParksNothingUntilTheBrokerHasTakenAPosition() throws Exception {
        CountDownLatch first = new CountDownLatch(1);
        answers("evt-1", () -> {
            waitFor(first);
            return new Outcome(SubscriptionDelivery.Kind.PARK, FAILED, Duration.ZERO);
        });
        window.read(List.of(at(0, 0, "evt-1"), at(1, 0, "evt-2")));
        await(() -> delivered.size() == 1);

        clock.advance(STANDSTILL.plusMillis(1));
        first.countDown();
        await(() -> !window.isAtWork());
        window.read(List.of());

        assertFalse(window.isAtWork(), "another host may have the partitions by now");
        assertEquals(List.of(), parked);
        assertEquals(Map.of(0, 0L, 1, 0L), window.positions(), "a position it takes proves that they are this host's");
        window.kept(window.positions());
        await(() -> !window.isAtWork());
        assertEquals(List.of("evt-1 " + FAILED + " 1"), parked);
        assertEquals(List.of("evt-1#1", "evt-2#1"), delivered);
    }

    @Test
    void aStandstillWithoutAMessageHereNeedsNoProof() throws Exception {
        clock.advance(STANDSTILL.multipliedBy(2));

        window.read(List.of());
        window.read(List.of(at(0, 0, "evt-1")));

        await(() -> !window.isAtWork());
        assertEquals(List.of("evt-1#1"), delivered);
    }

    @Test
    void whatEscapesADeliveryReachesTheReaderWhichBeginsAgainFromThePositionsKept() throws Exception {
        answers("evt-1", () -> {
            throw new OutOfMemoryError("Java heap space");
        }, () -> Outcome.DELIVERED);
        window.read(List.of(at(0, 0, "evt-1"), at(1, 0, "evt-2")));
        await(() -> !window.isAtWork());

        assertEquals(List.of("evt-1#1"), delivered, "nothing more starts before the reader knows");
        assertThrows(OutOfMemoryError.class, () -> window.read(List.of()));
        window.begin();
        assertEquals(Map.of(), window.positions());
        window.read(List.of(at(0, 0, "evt-1")));
        await(() -> !window.isAtWork());

        assertEquals(List.of("evt-1#1", "evt-1#1"), delivered);
        assertEquals(Map.of(0, 1L), window.positions());
    }

    @Test
    void whatIsStillUnderWayWhenTheReaderBeginsAgainEndsFirstAndDoesNotCount() throws Exception {
        CountDownLatch first = new CountDownLatch(1);
        answers("evt-1", () -> {
            waitFor(first);
            return new Outcome(SubscriptionDelivery.Kind.PARK, FAILED, Duration.ZERO);
        }, () -> Outcome.DELIVERED);
        window.read(List.of(at(0, 0, "evt-1")));
        await(() -> delivered.size() == 1);

        window.begin();
        window.read(List.of(at(0, 0, "evt-1")));
        assertEquals(List.of("evt-1#1"), delivered, "still one message at a time");
        first.countDown();
        await(() -> !window.isAtWork());

        assertEquals(List.of("evt-1#1", "evt-1#1"), delivered);
        assertEquals(List.of(), parked);
        assertEquals(Map.of(0, 1L), window.positions());
    }

    @Test
    void aHandlerThatLeavesItsThreadInterruptedDoesNotDisturbTheNextMessage() throws Exception {
        List<Boolean> interrupted = new CopyOnWriteArrayList<>();
        answers("evt-1", () -> {
            Thread.currentThread().interrupt();
            return Outcome.DELIVERED;
        });
        answers("evt-2", () -> {
            interrupted.add(Thread.currentThread().isInterrupted());
            return Outcome.DELIVERED;
        });

        window.read(List.of(at(0, 0, "evt-1"), at(0, 1, "evt-2")));

        await(() -> !window.isAtWork());
        assertEquals(List.of(false), interrupted);
    }

    @Test
    void whatIsUnderWayEndsWhenTheHostStopsAndNothingMoreStarts() throws Exception {
        CountDownLatch first = holds("evt-1");
        window.read(List.of(at(0, 0, "evt-1"), at(0, 1, "evt-2")));
        await(() -> delivered.size() == 1);

        window.stop();
        assertTrue(window.isAtWork());
        first.countDown();
        await(() -> !window.isAtWork());

        assertEquals(List.of("evt-1#1"), delivered);
        assertEquals(Map.of(0, 1L), window.positions());
    }

    @Test
    void aMessageWhoseHandlerDoesNotComeBackIsParkedAndTheNextOnesGoOnWithoutItsThread() throws Exception {
        neverReturns("evt-1");
        CountDownLatch third = holds("evt-3");

        window.read(List.of(at(0, 0, "evt-1"), at(0, 1, "evt-2"), at(1, 0, "evt-3")));

        await(() -> delivered.size() == 2);
        assertEquals(List.of("evt-1 " + EventDelivery.HANDLER_STUCK + " 1"), parked, "at once, before the next one starts");
        third.countDown();
        await(() -> !window.isAtWork());
        assertEquals(List.of("evt-1#1", "evt-3#1", "evt-2#1"), delivered);
        assertEquals(Map.of(0, 2L, 1, 1L), window.positions());
        assertEquals(1, window.state().givenUp());
        assertTrue(window.mayJoin());

        end.countDown();
        clock.advance(SubscriptionWindow.COUNTS_FOR);
        await(() -> window.mayJoin() && window.state().givenUp() == 0);
        assertEquals(1, parked.size(), "what comes of it in the end does not count");
    }

    @Test
    void aThreadGivenUpAfterItsPartitionHasMovedCountsAndItsMessageIsTheNextHosts() throws Exception {
        neverReturns("evt-1");
        window.read(List.of(at(0, 0, "evt-1"), at(1, 0, "evt-2")));
        await(() -> delivered.size() == 1);

        window.drop(List.of(0));

        await(() -> delivered.size() == 2);
        await(() -> !window.isAtWork());
        assertEquals(1, window.state().givenUp());
        assertEquals(List.of(), parked);
        assertEquals(Map.of(1, 1L), window.positions());
    }

    @Test
    void aSubscriptionIsLeftToTheOtherHostsAlsoWhenItsParkingPlaceDoesNotTakeTheLastMessage() throws Exception {
        List.of("evt-1", "evt-2", "evt-3", "evt-4").forEach(this::neverReturns);
        parkingRefused = () -> delivered.size() == 4;

        window.read(List.of(at(0, 0, "evt-1"), at(0, 1, "evt-2"), at(0, 2, "evt-3"), at(0, 3, "evt-4")));

        await(window::isToLeave);
        assertEquals("evt-4 refused", parked.get(3));
        assertEquals(Map.of(0, 3L), window.positions(), "the next host begins with it");
    }

    @Test
    void aSubscriptionThatHasGivenUpFourThreadsIsLeftToTheOtherHostsUntilTheyAreBackAndAnHourHasPassed() throws Exception {
        List.of("evt-1", "evt-2", "evt-3", "evt-4").forEach(this::neverReturns);

        window.read(List.of(at(0, 0, "evt-1"), at(0, 1, "evt-2"), at(0, 2, "evt-3"), at(0, 3, "evt-4"), at(0, 4, "evt-5")));

        await(window::isToLeave);
        assertEquals(List.of("evt-1#1", "evt-2#1", "evt-3#1", "evt-4#1"), delivered, "the fifth is another host's");
        assertEquals(4, parked.size());
        assertEquals(Map.of(0, 4L), window.positions());
        assertEquals(4, window.state().givenUp());
        clock.advance(SubscriptionWindow.COUNTS_FOR);
        assertFalse(window.mayJoin(), "none is back");

        end.countDown();
        await(window::mayJoin);
        window.begin();
        window.read(List.of(at(0, 4, "evt-5")));
        await(() -> !window.isAtWork());
        assertEquals("evt-5#1", delivered.get(4));
    }

    private void later(Duration by) {
        clock.advance(by);
        window.read(List.of());
    }

    @SafeVarargs
    private void answers(String id, Supplier<Outcome>... answers) {
        handler.put(id, new ArrayDeque<>(List.of(answers)));
    }

    /** The handler of this message returns once the latch is open. */
    private CountDownLatch holds(String id) {
        CountDownLatch open = new CountDownLatch(1);
        answers(id, () -> {
            waitFor(open);
            return Outcome.DELIVERED;
        });
        return open;
    }

    /** The handler of this message ignores that its time is up, so that the runtime gives its thread up. */
    private void neverReturns(String id) {
        RuntimeInvocation call = new RuntimeInvocation(CallerIdentity.service(INVOICES.pluginId()),
            RuntimeInvocation.Kind.EVENT, Set.of(), InvocationScope.platform(), AccessDecision.none(), Optional.empty(),
            Instant.now(), () -> false, 0);
        answers(id, () -> RuntimeInvocations.watched(call, INVOICES.handlerId(), Duration.ofMillis(100),
            IllegalStateException::new, () -> RunningCall.handle(() -> {
                waitFor(end);
                return new Outcome(SubscriptionDelivery.Kind.PARK, FAILED, Duration.ZERO);
            })));
    }

    private static void waitFor(CountDownLatch open) {
        boolean interrupted = false;
        while (true) {
            try {
                open.await();
                break;
            } catch (InterruptedException ignored) {
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                fail("timed out");
            }
            Thread.sleep(5);
        }
    }

    private ReceivedRecord at(int partition, long offset, String id) {
        return at(partition, offset, id, 100);
    }

    private ReceivedRecord at(int partition, long offset, String id, int size) {
        CanonicalOutboxMessage message = id == null ? null : new CanonicalOutboxMessage(id, id, "EVENT", "OrderPlaced",
            "1.0.0", "STANDARD", "app-orders", "TENANT", 42L, "order-" + partition,
            OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC), "corr-1", null, null, null, "{}", 1);
        return new ReceivedRecord() {
            @Override
            public int partition() {
                return partition;
            }

            @Override
            public long offset() {
                return offset;
            }

            @Override
            public int size() {
                return size;
            }

            @Override
            public CanonicalOutboxMessage message() {
                return message;
            }

            @Override
            public String park(CanonicalOutboxMessage given, String errorCode, int attempts) {
                String parkedAs = given == null ? partition + "-" + offset : given.messageId();
                if (parkingRefused.getAsBoolean()) {
                    parked.add(parkedAs + " refused");
                    throw new IllegalStateException("the broker does not answer");
                }
                parked.add(parkedAs + " " + errorCode + " " + attempts);
                return parkedAs;
            }
        };
    }

    /** A clock the test moves forward. */
    private static final class MovedClock extends Clock {

        private volatile Instant now = Instant.parse("2026-12-26T00:00:00Z");

        void advance(Duration by) {
            now = now.plus(by);
        }

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }
}
