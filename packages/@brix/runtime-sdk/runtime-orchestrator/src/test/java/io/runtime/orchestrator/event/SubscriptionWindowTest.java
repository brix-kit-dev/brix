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

import java.lang.ref.WeakReference;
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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.stream.IntStream;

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
 * What a subscription has read on a host and not finished: which message is next, which position is kept, how far a
 * partition is read, and what happens when a handler does not come back, a partition moves or the host stands still
 * (waits and connections design §3.2, D387, D395).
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
    private final DeliveryPlaces places = new DeliveryPlaces(() -> 17);
    /** How many tasks the windows' workers have, and how many of these never end. */
    private final AtomicInteger tasks = new AtomicInteger();
    private final AtomicInteger stuck = new AtomicInteger();
    private final SubscriptionWindow window = window(true);
    /** What the handler answers for a message, in this order, the last one ever after, and for all others. */
    private final Map<String, Deque<Supplier<Outcome>>> handler = new ConcurrentHashMap<>();
    private volatile Outcome others = Outcome.DELIVERED;
    /** The deliveries as {@code id#attempt}, with {@code ~times/seconds} when the message has waited. */
    private final List<String> delivered = new CopyOnWriteArrayList<>();
    /** What the parking place was given, as {@code id code attempts}. */
    private final List<String> parked = new CopyOnWriteArrayList<>();
    /** What was parked before this host got the partitions. */
    private final Set<String> parkedBefore = ConcurrentHashMap.newKeySet();
    private volatile BooleanSupplier parkingRefused = () -> false;
    private volatile BooleanSupplier noThread = () -> false;
    private final CountDownLatch end = new CountDownLatch(1);

    @BeforeEach
    void handle() {
        has(window, 0, 1, 2);
        when(delivery.receive(any(), anyInt(), any())).thenAnswer(call -> {
            String id = call.<CanonicalOutboxMessage>getArgument(0).messageId();
            Waited waited = call.getArgument(2);
            delivered.add(id + "#" + call.getArgument(1)
                + (waited.times() == 0 ? "" : "~" + waited.times() + "/" + waited.sofar().toSeconds()));
            Deque<Supplier<Outcome>> answers = handler.get(id);
            if (answers == null) {
                return others;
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
        awaitRest();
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
    void aMessageThatFailsComesAgainBeforeTheNextOfItsKey() throws Exception {
        answers("evt-1", () -> new Outcome(SubscriptionDelivery.Kind.RETRY, FAILED, Duration.ofSeconds(1)),
            () -> new Outcome(SubscriptionDelivery.Kind.WAIT, AWAY, Duration.ofSeconds(2)),
            () -> new Outcome(SubscriptionDelivery.Kind.WAIT, AWAY, Duration.ofSeconds(4)), () -> Outcome.DELIVERED);

        window.read(List.of(at(0, 0, "evt-1"), at(0, 1, "evt-2"), at(1, 0, "evt-3")));

        awaitRest();
        assertTrue(window.reads(0), "a failing message does not stop its partition");
        later(Duration.ofMillis(999));
        assertFalse(window.isAtWork(), "its delay is not over");
        later(Duration.ofMillis(1));
        awaitRest();
        later(Duration.ofSeconds(2));
        awaitRest();
        assertEquals(Duration.ofSeconds(3), window.state().failingFor());
        later(Duration.ofSeconds(4));
        awaitRest();

        assertEquals(List.of("evt-1#1", "evt-1#2", "evt-1#2~1/3", "evt-1#2~2/7", "evt-2#1"),
            delivered.stream().filter(message -> !message.equals("evt-3#1")).toList(),
            "waiting for the subscriber costs no attempt");
        assertEquals(new SubscriptionWindow.State(0, 0, Duration.ZERO, Duration.ZERO, 0, false), window.state());
    }

    @Test
    void aMessageThatAlwaysFailsKeepsOnlyItsOwnKeyWaiting() throws Exception {
        List<Supplier<Outcome>> failures = new ArrayList<>();
        for (int attempt = 1; attempt < 6; attempt++) {
            failures.add(() -> new Outcome(SubscriptionDelivery.Kind.RETRY, FAILED, Duration.ofSeconds(1)));
        }
        failures.add(() -> new Outcome(SubscriptionDelivery.Kind.PARK, FAILED, Duration.ZERO));
        handler.put("evt-0", new ArrayDeque<>(failures));
        List<ReceivedRecord> records = new ArrayList<>(List.of(at(0, 0, "evt-0", "order-0"), at(0, 1, "next", "order-0")));
        for (int other = 1; other <= 20; other++) {
            records.add(at(0, other + 1, "evt-" + other, "order-" + other));
        }

        window.read(records);

        awaitRest();
        assertEquals(21, delivered.size(), "all the others are done before its second try");
        assertFalse(delivered.contains("next#1"));
        assertEquals(Map.of(), window.positions(), "the position is still that of the failing one");
        for (int attempt = 2; attempt <= 6; attempt++) {
            later(Duration.ofSeconds(1));
            awaitRest();
        }
        assertEquals(List.of("evt-0 " + FAILED + " 6"), parked);
        assertEquals("next#1", delivered.get(delivered.size() - 1), "the next one of its key comes after it is parked");
        assertEquals(Map.of(0, 22L), window.positions());
    }

    @Test
    void aMessageWhoseHandlerDoesNotComeBackKeepsOnlyItsOwnKeyWaiting() throws Exception {
        neverReturns("evt-0");
        List<ReceivedRecord> records = new ArrayList<>(List.of(at(0, 0, "evt-0", "order-0"), at(0, 1, "next", "order-0")));
        for (int other = 1; other <= 20; other++) {
            records.add(at(0, other + 1, "evt-" + other, "order-" + other));
        }

        window.read(records);

        await(() -> delivered.contains("next#1") && !window.isAtWork());
        assertEquals(22, delivered.size());
        assertEquals("next#1", delivered.get(21), "after the others, which did not wait");
        assertEquals(List.of("evt-0 " + EventDelivery.HANDLER_STUCK + " 1"), parked);
        assertEquals(Map.of(0, 22L), window.positions());
    }

    @Test
    void aMessageWithoutAKeyWaitsForNoOther() throws Exception {
        CountDownLatch first = holds("evt-1");

        window.read(List.of(at(0, 0, "evt-1", null), at(0, 1, "evt-2", null)));

        await(() -> delivered.contains("evt-2#1"));
        first.countDown();
        awaitRest();
        assertEquals(Map.of(0, 2L), window.positions());
    }

    @Test
    void severalMessagesAreInHandlersAtOnceTheOldestFirst() throws Exception {
        CountDownLatch open = new CountDownLatch(1);
        List<ReceivedRecord> records = new ArrayList<>();
        for (int number = 1; number <= 6; number++) {
            answers("evt-" + number, () -> {
                waitFor(open);
                return Outcome.DELIVERED;
            });
            // Those of the second partition are older.
            records.add(sentAt(1000 - number, at(number % 2, number, "evt-" + number, "order-" + number)));
        }

        window.read(records);

        await(() -> delivered.size() == 4);
        assertEquals(Set.of("evt-6#1", "evt-5#1", "evt-4#1", "evt-3#1"), Set.copyOf(delivered));
        clock.advance(Duration.ofSeconds(9));
        assertEquals(new SubscriptionWindow.State(6, 4, Duration.ofSeconds(9), Duration.ZERO, 0, false),
            window.state());
        open.countDown();
        awaitRest();
        assertEquals(6, delivered.size());
    }

    @Test
    void messagesThatHaveFailedLeaveRoomForNewOnesAlsoWhenTwoSubscriptionsOfAPluginHaveThem() throws Exception {
        SubscriptionWindow another = window(true);
        has(another, 0);
        CountDownLatch open = new CountDownLatch(1);
        for (String id : List.of("evt-1", "evt-2", "evt-3", "other-1", "other-2", "other-3")) {
            answers(id, () -> new Outcome(SubscriptionDelivery.Kind.RETRY, FAILED, Duration.ofSeconds(1)), () -> {
                waitFor(open);
                return Outcome.DELIVERED;
            });
        }
        try {
            window.read(List.of(at(0, 0, "evt-1", "1"), at(0, 1, "evt-2", "2"), at(0, 2, "evt-3", "3")));
            another.read(List.of(at(0, 0, "other-1", "1"), at(0, 1, "other-2", "2"), at(0, 2, "other-3", "3")));
            awaitRest();
            assertEquals(6, delivered.size());
            later(Duration.ofSeconds(1));
            another.read(List.of());
            await(() -> delivered.size() == 8);

            window.read(List.of(at(1, 0, "evt-4", "4"), at(1, 1, "evt-5", "5"), at(1, 2, "evt-6", "6")));

            await(() -> delivered.size() == 11);
            assertEquals(2, window.state().handling() + another.state().handling(), "two failed ones, of the plugin's four");
            open.countDown();
            awaitRest();
            assertEquals(15, delivered.size());
        } finally {
            open.countDown();
            another.close();
        }
    }

    @Test
    void whatIsParkedAlreadyIsLeftOutWithoutATryAndTheNextOfItsKeyComesOnlyThen() throws Exception {
        parkedBefore.add("evt-1");
        parkedBefore.add("0-2");

        window.read(List.of(at(0, 0, "evt-1"), at(0, 1, "evt-2"), at(0, 2, null), at(0, 3, "evt-3")));

        awaitRest();
        assertEquals(List.of("evt-2#1", "evt-3#1"), delivered);
        assertEquals(List.of(), parked);
        assertEquals(Map.of(0, 4L), window.positions());
    }

    @Test
    void nothingOfAPartitionStartsBeforeItIsKnownWhatIsParkedAndTheOthersGoOn() throws Exception {
        window.assigned(List.of(3));

        window.read(List.of(at(3, 0, "evt-1"), at(0, 0, "evt-2")));

        awaitRest();
        assertEquals(List.of("evt-2#1"), delivered);
        assertTrue(window.reads(3), "it is read meanwhile");
        parkedBefore.add("evt-1");
        window.parkedKnown(List.of(3));
        awaitRest();
        assertEquals(List.of("evt-2#1"), delivered);
        assertEquals(Map.of(0, 1L, 3, 1L), window.positions());
    }

    @Test
    void whatItsParkingPlaceDoesNotTakeIsOfferedAgainFiveSecondsLaterAndNotDeliveredAgain() throws Exception {
        answers("evt-1", () -> new Outcome(SubscriptionDelivery.Kind.PARK, FAILED, Duration.ZERO));
        parkingRefused = () -> true;

        window.read(List.of(at(0, 0, "evt-1"), at(0, 1, "evt-2"), at(1, 0, "evt-3")));

        awaitRest();
        parkingRefused = () -> false;
        later(SubscriptionWindow.PARK_RETRY.minusMillis(1));
        assertFalse(window.isAtWork());
        assertEquals(Map.of(1, 1L), window.positions(), "only its key waits until it is parked");
        later(Duration.ofMillis(1));
        awaitRest();

        assertEquals(Set.of("evt-1#1", "evt-3#1"), Set.copyOf(delivered.subList(0, 2)));
        assertEquals(List.of("evt-2#1"), delivered.subList(2, delivered.size()));
        assertEquals(List.of("evt-1 refused", "evt-1 " + FAILED + " 1"), parked);
        verify(delivery).parked("OrderPlaced", "evt-1", FAILED, 1);
        assertEquals(Map.of(0, 2L, 1, 1L), window.positions());
    }

    @Test
    void aRecordThatIsNoMessageIsParkedWithoutADelivery() throws Exception {
        window.read(List.of(at(0, 3, null), at(0, 4, "evt-2")));

        awaitRest();
        assertEquals(List.of("evt-2#1"), delivered);
        assertEquals(List.of("0-3 " + SubscriptionDelivery.ENVELOPE_INVALID + " 1"), parked);
        verify(delivery).parked(null, "0-3", SubscriptionDelivery.ENVELOPE_INVALID, 1);
        assertEquals(Map.of(0, 5L), window.positions());
    }

    @Test
    void aPartitionIsReadSoManyRecordsPastItsFirstUnfinishedOneAndGoesOnOnceThatIsParked() throws Exception {
        answers("evt-0", () -> new Outcome(SubscriptionDelivery.Kind.RETRY, FAILED, Duration.ofSeconds(1)),
            () -> new Outcome(SubscriptionDelivery.Kind.PARK, FAILED, Duration.ZERO));
        List<ReceivedRecord> records = new ArrayList<>();
        for (int offset = 0; offset < SubscriptionWindow.AHEAD; offset++) {
            records.add(at(0, offset, "evt-" + offset, "order-" + offset));
        }

        window.read(records.subList(0, SubscriptionWindow.AHEAD - 1));
        assertTrue(window.reads(0));
        window.read(records.subList(SubscriptionWindow.AHEAD - 1, SubscriptionWindow.AHEAD));
        awaitRest();

        assertEquals(1, window.state().unfinished(), "the others are done");
        assertFalse(window.reads(0));
        assertTrue(window.isFull());
        assertTrue(window.reads(1), "another partition is read on");
        later(Duration.ofSeconds(1));
        awaitRest();
        assertTrue(window.reads(0));
        assertFalse(window.isFull());
        assertEquals(Map.of(0, (long) SubscriptionWindow.AHEAD), window.positions());
    }

    @Test
    void withoutAnInboxAPartitionIsReadAHundredRecordsAheadSinceTheyWouldBeHandledAgain() throws Exception {
        SubscriptionWindow bestEffort = window(false);
        has(bestEffort, 0);
        CountDownLatch first = holds("evt-0");
        List<ReceivedRecord> records = new ArrayList<>();
        for (int offset = 0; offset < SubscriptionWindow.AHEAD_WITHOUT_INBOX; offset++) {
            records.add(at(0, offset, "evt-" + offset, "order-" + offset));
        }
        try {
            bestEffort.read(records.subList(0, SubscriptionWindow.AHEAD_WITHOUT_INBOX - 1));
            assertTrue(bestEffort.reads(0));
            bestEffort.read(records.subList(SubscriptionWindow.AHEAD_WITHOUT_INBOX - 1, SubscriptionWindow.AHEAD_WITHOUT_INBOX));
            assertFalse(bestEffort.reads(0));
            first.countDown();
            awaitRest();
        } finally {
            first.countDown();
            bestEffort.close();
        }
    }

    @Test
    void thePartitionsShareTwelveMegabytesAndEachMayHoldOneMessage() throws Exception {
        CountDownLatch first = holds("evt-1");
        CountDownLatch second = holds("evt-2");
        int share = SubscriptionWindow.MEGABYTES * 1024 * 1024 / 3;

        window.read(List.of(sized(share - 1, at(0, 0, "evt-1")), sized(2 * share, at(1, 0, "evt-2"))));

        assertTrue(window.reads(0));
        assertFalse(window.reads(1), "it holds one message, which is larger than its share");
        assertTrue(window.reads(2));
        window.read(List.of(sized(1, at(0, 1, "evt-3"))));
        assertFalse(window.reads(0));
        window.drop(List.of(2));
        assertTrue(window.reads(0), "of two partitions each has half");
        assertFalse(window.reads(1));
        first.countDown();
        second.countDown();
        awaitRest();
        assertTrue(window.reads(1));
        assertEquals(new SubscriptionWindow.State(0, 0, Duration.ZERO, Duration.ZERO, 0, false), window.state());
    }

    @Test
    void whereTheBrokerGoesOnFromAnEarlierPositionThePartitionBeginsAgainThere() throws Exception {
        CountDownLatch old = holds("evt-9");
        window.read(List.of(at(0, 9, "evt-9")));
        await(() -> delivered.size() == 1);

        window.read(List.of(at(0, 2, "evt-2")));

        await(() -> delivered.contains("evt-2#1"));
        old.countDown();
        awaitRest();
        assertEquals(Map.of(0, 3L), window.positions(), "what comes of the one read before does not count");
    }

    @Test
    void whatIsUnderWayHasAMomentToEndWhenItsPartitionMovesAndNothingMoreOfItStarts() throws Exception {
        CountDownLatch first = holds("evt-1");
        window.read(List.of(at(0, 0, "evt-1"), at(0, 1, "evt-2")));
        await(() -> delivered.size() == 1);

        Thread adapter = Thread.currentThread();
        new Thread(() -> {
            while (adapter.getState() != Thread.State.TIMED_WAITING) {
                Thread.onSpinWait();
            }
            first.countDown();
        }).start();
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
        answers("evt-2", () -> new Outcome(SubscriptionDelivery.Kind.PARK, FAILED, Duration.ZERO));
        parkingRefused = () -> true;
        window.read(List.of(at(0, 0, "evt-1"), at(0, 1, "evt-2", "another order")));
        await(() -> parked.equals(List.of("evt-2 refused")));

        window.handOver(List.of(0), Duration.ofMillis(100));
        Map<Integer, Long> positions = window.positions();
        parkingRefused = () -> false;
        first.countDown();
        later(SubscriptionWindow.PARK_RETRY);
        awaitRest();

        assertEquals(Map.of(), positions, "the next host begins with these two");
        assertEquals(List.of("evt-2 refused"), parked);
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
        has(window, 0);
        window.read(List.of(at(0, 0, "evt-1")));
        first.countDown();
        awaitRest();

        assertEquals(List.of(), parked);
        assertEquals(List.of("evt-1#1", "evt-1#1"), delivered);
        assertEquals(1L, window.positions().get(0));
    }

    @Test
    void aHostThatStoodStillStartsAndParksNothingUntilTheBrokerHasTakenAPosition() throws Exception {
        CountDownLatch first = new CountDownLatch(1);
        answers("evt-1", () -> {
            waitFor(first);
            return new Outcome(SubscriptionDelivery.Kind.PARK, FAILED, Duration.ZERO);
        });
        window.read(List.of(at(0, 0, "evt-1"), at(1, 0, "evt-2")));
        await(() -> delivered.size() == 2 && window.state().handling() == 1);
        window.kept(window.positions());

        clock.advance(STANDSTILL.plusMillis(1));
        window.read(List.of(at(1, 1, "evt-3")));
        first.countDown();
        awaitRest();
        window.read(List.of());

        assertFalse(window.isAtWork(), "another host may have the partitions by now");
        assertEquals(List.of(), parked);
        assertEquals(Map.of(0, 0L, 1, 1L), window.positions(), "a position it takes proves that they are this host's");
        window.kept(window.positions());
        awaitRest();
        assertEquals(List.of("evt-1 " + FAILED + " 1"), parked);
        assertEquals("evt-3#1", delivered.get(2));
    }

    @Test
    void aStandstillWithoutAMessageHereNeedsNoProof() throws Exception {
        clock.advance(STANDSTILL.multipliedBy(2));

        window.read(List.of());
        window.read(List.of(at(0, 0, "evt-1")));

        awaitRest();
        assertEquals(List.of("evt-1#1"), delivered);
    }

    @Test
    void whatEscapesADeliveryReachesTheReaderWhichBeginsAgainFromThePositionsKept() throws Exception {
        answers("evt-1", () -> {
            throw new OutOfMemoryError("Java heap space");
        }, () -> Outcome.DELIVERED);
        window.read(List.of(at(0, 0, "evt-1"), at(0, 1, "evt-2")));
        awaitRest();

        assertEquals(List.of("evt-1#1"), delivered, "nothing more starts before the reader knows");
        assertThrows(OutOfMemoryError.class, () -> window.read(List.of()));
        window.begin();
        assertEquals(Map.of(), window.positions());
        has(window, 0);
        window.read(List.of(at(0, 0, "evt-1")));
        awaitRest();

        assertEquals(List.of("evt-1#1", "evt-1#1"), delivered);
        assertEquals(Map.of(0, 1L), window.positions());
    }

    @Test
    void aHandlerThatLeavesItsThreadInterruptedDoesNotDisturbTheNextMessageOnThatThread() throws Exception {
        Set<Thread> threads = ConcurrentHashMap.newKeySet();
        List<String> interrupted = new CopyOnWriteArrayList<>();
        for (int offset = 0; offset < 20; offset++) {
            String id = "evt-" + offset;
            answers(id, () -> {
                threads.add(Thread.currentThread());
                if (Thread.currentThread().isInterrupted()) {
                    interrupted.add(id);
                }
                Thread.currentThread().interrupt();
                return Outcome.DELIVERED;
            });

            window.read(List.of(at(0, offset, id)));
            awaitRest();
        }

        assertEquals(List.of(), interrupted);
        assertTrue(threads.size() < 20, "a thread has taken another message");
    }

    @Test
    void whatIsUnderWayEndsWhenTheHostStopsAndNothingMoreStarts() throws Exception {
        CountDownLatch first = holds("evt-1");
        window.read(List.of(at(0, 0, "evt-1"), at(0, 1, "evt-2")));
        await(() -> delivered.size() == 1);

        window.stop();
        assertTrue(window.isAtWork());
        first.countDown();
        awaitRest();

        assertEquals(List.of("evt-1#1"), delivered);
        assertEquals(Map.of(0, 1L), window.positions());
    }

    @Test
    void aMessageWhoseHandlerDoesNotComeBackIsParkedAndTheNextOnesGoOnWithoutItsThread() throws Exception {
        neverReturns("evt-1");

        window.read(List.of(at(0, 0, "evt-1"), at(0, 1, "evt-2"), at(1, 0, "evt-3")));

        awaitRest();
        assertEquals(List.of("evt-1 " + EventDelivery.HANDLER_STUCK + " 1"), parked);
        assertEquals("evt-2#1", delivered.get(2));
        assertEquals(Map.of(0, 2L, 1, 1L), window.positions());
        assertEquals(1, window.state().timesStuck());
        assertTrue(window.mayJoin());

        end.countDown();
        clock.advance(SubscriptionWindow.COUNTS_FOR);
        await(() -> window.mayJoin() && window.state().timesStuck() == 0);
        assertEquals(1, parked.size(), "what comes of it in the end does not count");
    }

    @Test
    void aThreadThatDoesNotComeBackKeepsNoMessageButItsOwn() throws Exception {
        neverReturns("evt-1");
        WeakReference<TestRecord> later = new WeakReference<>(at(0, 1, "evt-2"));

        window.read(List.of(at(0, 0, "evt-1"), later.get()));

        awaitRest();
        assertEquals(Map.of(0, 2L), window.positions());
        await(() -> {
            System.gc();
            return later.get() == null;
        });
    }

    @Test
    void aThreadGivenUpAfterItsPartitionHasMovedCountsAndItsMessageIsTheNextHosts() throws Exception {
        neverReturns("evt-1");
        window.read(List.of(at(0, 0, "evt-1")));
        await(() -> delivered.size() == 1);

        window.drop(List.of(0));

        await(() -> window.state().timesStuck() == 1);
        awaitRest();
        assertEquals(List.of(), parked);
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
    void aHandlerThatHasNotComeBackFourTimesLeavesItsSubscriptionToTheOtherHostsUntilItsThreadsAreBackAndAnHourHasPassed()
            throws Exception {
        List.of("evt-1", "evt-2", "evt-3", "evt-4").forEach(this::neverReturns);

        window.read(List.of(at(0, 0, "evt-1"), at(0, 1, "evt-2"), at(0, 2, "evt-3"), at(0, 3, "evt-4"), at(0, 4, "evt-5")));

        await(window::isToLeave);
        assertEquals(List.of("evt-1#1", "evt-2#1", "evt-3#1", "evt-4#1"), delivered, "the fifth is another host's");
        assertEquals(4, parked.size());
        assertEquals(Map.of(0, 4L), window.positions());
        assertEquals(4, window.state().timesStuck());
        clock.advance(SubscriptionWindow.COUNTS_FOR);
        assertFalse(window.mayJoin(), "none is back");

        end.countDown();
        await(window::mayJoin);
        window.begin();
        has(window, 0);
        window.read(List.of(at(0, 4, "evt-5")));
        awaitRest();
        assertEquals("evt-5#1", delivered.get(4));
    }

    @Test
    void threadsOfMessagesThatWereInTheirHandlerTogetherCountOnce() throws Exception {
        // What all four wait for is away for a moment, such as a service that answers nobody.
        List.of("evt-1", "evt-2", "evt-3", "evt-4").forEach(this::neverReturns);

        window.read(List.of(at(0, 0, "evt-1", "order-1"), at(0, 1, "evt-2", "order-2"), at(1, 0, "evt-3", "order-3"),
            at(2, 0, "evt-4", "order-4"), at(2, 1, "evt-5", "order-5")));

        awaitRest();
        assertEquals(List.of("evt-1", "evt-2", "evt-3", "evt-4"),
            parked.stream().map(message -> message.split(" ")[0]).sorted().toList());
        assertEquals("evt-5#1", delivered.get(4), "it had no place before, and goes on");
        assertEquals(1, window.state().timesStuck());
        assertTrue(window.mayJoin());

        neverReturns("evt-6");
        window.read(List.of(at(0, 2, "evt-6", "order-6")));
        awaitRest();
        assertEquals(2, window.state().timesStuck(), "it began after the others had been given up");
        end.countDown();
        clock.advance(SubscriptionWindow.COUNTS_FOR);
        await(() -> window.mayJoin() && window.state().timesStuck() == 0);
    }

    @Test
    void aDeliveryThatGetsNoThreadReachesTheReaderAndKeepsNoPlace() throws Exception {
        for (int each = 0; each < 5; each++) {
            noThread = () -> true;
            window.read(List.of(at(0, 0, "evt-1")));
            assertEquals("unable to create native thread",
                assertThrows(OutOfMemoryError.class, () -> window.read(List.of())).getMessage());
            window.begin();
            has(window, 0);
        }
        noThread = () -> false;

        // A plugin has four places, and none of the five is lost.
        window.read(List.of(at(0, 0, "evt-1")));
        awaitRest();
        assertEquals(List.of("evt-1#1"), delivered);
    }

    @Test
    void aMessageThatIsToBeParkedAndGetsNoThreadReachesTheReaderAndIsParkedLater() throws Exception {
        answers("evt-1", () -> {
            noThread = () -> true;
            return new Outcome(SubscriptionDelivery.Kind.PARK, FAILED, Duration.ZERO);
        }, () -> new Outcome(SubscriptionDelivery.Kind.PARK, FAILED, Duration.ZERO));
        window.read(List.of(at(0, 0, "evt-1")));
        awaitRest();

        assertThrows(OutOfMemoryError.class, () -> window.read(List.of()));
        noThread = () -> false;
        window.begin();
        has(window, 0);
        window.read(List.of(at(0, 0, "evt-1")));
        awaitRest();

        assertEquals(List.of("evt-1 " + FAILED + " 1"), parked);
        assertEquals(Map.of(0, 1L), window.positions());
    }

    @Test
    void afterTenMessagesThatWereNotDoneOneIsTriedAtATimeUntilOneIsDone() throws Exception {
        pauses();
        others = new Outcome(SubscriptionDelivery.Kind.RETRY, FAILED, Duration.ofSeconds(1));
        readOneByOne(0, 9);
        assertFalse(window.state().paused());
        readOneByOne(9, 10);
        assertTrue(window.state().paused());

        window.read(List.of(at(1, 0, "evt-1", "1"), at(1, 1, "evt-2", "2"), at(1, 2, "evt-3", "3")));
        later(Duration.ofMillis(4999));
        assertFalse(window.isAtWork(), "neither a new one starts nor one whose time has come");
        later(Duration.ofMillis(1));
        awaitRest();
        assertEquals(11, delivered.size());

        others = new Outcome(SubscriptionDelivery.Kind.WAIT, AWAY, Duration.ofSeconds(1));
        later(Duration.ofSeconds(10));
        awaitRest();
        assertEquals(12, delivered.size());

        others = Outcome.DELIVERED;
        later(Duration.ofMillis(19_999));
        assertFalse(window.isAtWork());
        later(Duration.ofMillis(1));
        awaitRest();
        assertFalse(window.state().paused());
        assertEquals(12 + 13, delivered.size(), "with the one that was done all go on");
        assertEquals(Map.of(0, 10L, 1, 3L), window.positions());
    }

    @Test
    void whatIsInItsHandlerWhenAPauseBeginsEndsAndIsATryToo() throws Exception {
        pauses();
        CountDownLatch slow = holds("slow");
        window.read(List.of(at(1, 0, "slow")));
        others = new Outcome(SubscriptionDelivery.Kind.RETRY, FAILED, Duration.ofSeconds(1));
        IntStream.range(0, 10)
            .forEach(offset -> window.read(List.of(at(0, offset, "evt-" + offset, "order-" + offset))));
        await(() -> window.state().paused());
        others = Outcome.DELIVERED;

        later(Duration.ofSeconds(5));
        assertEquals(1, window.state().handling(), "nothing is tried beside it");

        slow.countDown();
        awaitRest();
        assertFalse(window.state().paused());
        assertEquals(1 + 10 + 10, delivered.size());
    }

    @Test
    void whatIsParkedAtOnceNeitherCountsNorBeginsTheRowAnew() throws Exception {
        pauses();
        others = new Outcome(SubscriptionDelivery.Kind.RETRY, FAILED, Duration.ofHours(1));
        readOneByOne(0, 9);

        window.read(IntStream.range(0, 12).<ReceivedRecord>mapToObj(offset -> at(1, offset, null)).toList());
        awaitRest();
        assertEquals(12, parked.size());
        assertFalse(window.state().paused());

        readOneByOne(9, 10);
        assertTrue(window.state().paused());
    }

    @Test
    void aTryThatIsParkedAtOnceOrDoesNotComeBackWasInVain() throws Exception {
        pauses();
        others = new Outcome(SubscriptionDelivery.Kind.RETRY, FAILED, Duration.ofHours(1));
        readOneByOne(0, 10);
        others = Outcome.DELIVERED;
        neverReturns("evt-2");
        window.read(List.of(at(1, 0, null, "1"), at(1, 1, "evt-2", "2"), at(1, 2, "evt-3", "3")));

        later(Duration.ofSeconds(5));
        awaitRest();
        assertEquals(List.of("1-0 " + SubscriptionDelivery.ENVELOPE_INVALID + " 1"), parked);
        later(Duration.ofMillis(9999));
        assertFalse(window.isAtWork());

        later(Duration.ofMillis(1));
        awaitRest();
        assertEquals("evt-2 " + EventDelivery.HANDLER_STUCK + " 1", parked.get(1));
        later(Duration.ofMillis(19_999));
        assertFalse(window.isAtWork());

        later(Duration.ofMillis(1));
        awaitRest();
        assertEquals("evt-3#1", delivered.get(delivered.size() - 1));
        assertFalse(window.state().paused());
    }

    @Test
    void theRowStaysWhenPartitionsMoveAndAnotherIsTriedWhenTheTriedOneIsTheNextHostsOrParkedAlready() throws Exception {
        pauses();
        others = new Outcome(SubscriptionDelivery.Kind.RETRY, FAILED, Duration.ofHours(1));
        readOneByOne(0, 9);
        window.drop(List.of(0));
        has(window, 0);
        readOneByOne(0, 9);
        assertFalse(window.state().paused(), "they are the same nine messages");
        readOneByOne(9, 10);
        assertTrue(window.state().paused());

        parkedBefore.add("evt-1");
        CountDownLatch moves = holds("evt-2");
        CountDownLatch next = holds("evt-3");
        window.read(List.of(at(1, 0, "evt-1", "1"), at(1, 1, "evt-2", "2"), at(2, 0, "evt-3", "3")));
        later(Duration.ofSeconds(5));
        await(() -> delivered.contains("evt-2#1"));
        window.drop(List.of(1));
        moves.countDown();
        await(() -> delivered.contains("evt-3#1"));

        assertTrue(window.state().paused(), "what came of the one before does not count");
        assertFalse(delivered.contains("evt-1#1"));
        next.countDown();
        awaitRest();
        assertFalse(window.state().paused());
    }

    @Test
    void aPauseHoldsBackNoOtherSubscriptionOfThePlugin() throws Exception {
        pauses();
        SubscriptionWindow another = window(true);
        has(another, 0);
        others = new Outcome(SubscriptionDelivery.Kind.RETRY, FAILED, Duration.ofHours(1));
        readOneByOne(0, 10);
        others = Outcome.DELIVERED;
        try {
            another.read(List.of(at(0, 0, "other-1", "1"), at(0, 1, "other-2", "2")));

            await(() -> delivered.contains("other-1#1") && delivered.contains("other-2#1"));
            assertTrue(window.state().paused());
        } finally {
            another.close();
        }
    }

    @Test
    void inAPauseNewMessagesAndThoseThatFailedTakeTurnsWhateverTheOthersOfThePluginDo() throws Exception {
        pauses();
        SubscriptionWindow another = window(true);
        has(another, 0);
        others = new Outcome(SubscriptionDelivery.Kind.RETRY, FAILED, Duration.ofSeconds(1));
        readOneByOne(0, 10);
        window.read(IntStream.range(0, 5).<ReceivedRecord>mapToObj(each -> at(1, each, "new-" + each, "new-" + each))
            .toList());
        try {
            for (int waits = 0; waits < 4; waits++) {
                String id = "other-" + waits;
                answers(id, () -> Outcome.DELIVERED);
                another.read(List.of(at(0, waits, id, id)));
                await(() -> delivered.contains(id + "#1"));
                later(Duration.ofSeconds(5).multipliedBy(1L << waits));
                awaitRest();
            }
        } finally {
            another.close();
        }

        assertEquals(List.of("bad-0#2", "new-0#1", "bad-1#2", "new-1#1"),
            delivered.stream().skip(10).filter(id -> !id.startsWith("other-")).toList());
    }

    @Test
    void afterTheLongestPauseItStillShowsUntilAMessageIsDone() throws Exception {
        pauses();
        others = new Outcome(SubscriptionDelivery.Kind.RETRY, FAILED, Duration.ofHours(1));
        readOneByOne(0, 10);

        later(Duration.ofHours(24));
        window.kept(window.positions());
        awaitRest();
        assertEquals(20, delivered.size(), "all are tried again, as without a pause");
        assertTrue(window.state().paused());

        others = Outcome.DELIVERED;
        later(Duration.ofHours(1));
        window.kept(window.positions());
        awaitRest();
        assertFalse(window.state().paused());
    }

    private SubscriptionWindow window(boolean keepsInbox) {
        return new SubscriptionWindow(INVOICES, delivery, places, keepsInbox, STANDSTILL, clock, workers());
    }

    private ExecutorService workers() {
        return new ThreadPoolExecutor(0, Integer.MAX_VALUE, 1, TimeUnit.SECONDS, new SynchronousQueue<>()) {
            @Override
            public void execute(Runnable task) {
                if (noThread.getAsBoolean()) {
                    throw new OutOfMemoryError("unable to create native thread");
                }
                tasks.incrementAndGet();
                super.execute(() -> {
                    try {
                        task.run();
                    } finally {
                        tasks.decrementAndGet();
                    }
                });
            }
        };
    }

    /**
     * Waits until nothing is in a handler or being parked, and nothing else can start. The task that ends a message also
     * starts the next one, so only when there is no task left there is nothing left to start.
     */
    private void awaitRest() throws InterruptedException {
        await(() -> tasks.get() == stuck.get() && !window.isAtWork());
    }

    /** The subscription pauses, for 5 seconds before the first try and twice the time before each further one. */
    private void pauses() {
        when(delivery.pauses()).thenReturn(true);
        when(delivery.waitAfter(anyInt()))
            .thenAnswer(call -> Duration.ofSeconds(5).multipliedBy(1L << call.<Integer>getArgument(0) - 1));
        when(delivery.longestWait()).thenReturn(Duration.ofHours(24));
    }

    /** Reads messages of the first partition, each of its own key and only once the one before it has been tried. */
    private void readOneByOne(int from, int to) throws InterruptedException {
        for (int offset = from; offset < to; offset++) {
            window.read(List.of(at(0, offset, "bad-" + offset, "bad-" + offset)));
            awaitRest();
        }
    }

    /** These partitions are the host's, and it knows what is parked of them. */
    private static void has(SubscriptionWindow window, Integer... partitions) {
        window.assigned(List.of(partitions));
        window.parkedKnown(List.of(partitions));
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
                stuck.incrementAndGet();
                waitFor(end);
                stuck.decrementAndGet();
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

    /** A record of its partition's only key. */
    private TestRecord at(int partition, long offset, String id) {
        return at(partition, offset, id, "order-of-" + partition);
    }

    private TestRecord at(int partition, long offset, String id, String key) {
        CanonicalOutboxMessage message = id == null ? null : new CanonicalOutboxMessage(id, id, "EVENT", "OrderPlaced",
            "1.0.0", "STANDARD", "app-orders", "TENANT", 42L, key == null ? "none" : key,
            OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC), "corr-1", null, null, null, "{}", 1);
        return new TestRecord(partition, offset, key, clock.millis(), 100, message);
    }

    private TestRecord sentAt(long time, TestRecord record) {
        return new TestRecord(record.partition(), record.offset(), record.key(), time, record.size(), record.message());
    }

    private TestRecord sized(int bytes, TestRecord record) {
        return new TestRecord(record.partition(), record.offset(), record.key(), record.sentAt(), bytes, record.message());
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

    /** A record as the adapter hands it in. */
    private final class TestRecord implements ReceivedRecord {

        private final int partition;
        private final long offset;
        private final String key;
        private final long sentAt;
        private final int size;
        private final CanonicalOutboxMessage message;

        TestRecord(int partition, long offset, String key, long sentAt, int size, CanonicalOutboxMessage message) {
            this.partition = partition;
            this.offset = offset;
            this.key = key;
            this.sentAt = sentAt;
            this.size = size;
            this.message = message;
        }

        @Override
        public int partition() {
            return partition;
        }

        @Override
        public long offset() {
            return offset;
        }

        @Override
        public String key() {
            return key;
        }

        @Override
        public long sentAt() {
            return sentAt;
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
        public boolean isParked(CanonicalOutboxMessage given) {
            return parkedBefore.contains(id(given));
        }

        @Override
        public String park(CanonicalOutboxMessage given, String errorCode, int attempts) {
            if (parkingRefused.getAsBoolean()) {
                parked.add(id(given) + " refused");
                throw new IllegalStateException("the broker does not answer");
            }
            parked.add(id(given) + " " + errorCode + " " + attempts);
            return id(given);
        }

        private String id(CanonicalOutboxMessage given) {
            return given == null ? partition + "-" + offset : given.messageId();
        }
    }
}
