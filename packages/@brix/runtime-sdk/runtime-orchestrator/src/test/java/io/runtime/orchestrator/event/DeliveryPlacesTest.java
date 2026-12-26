/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.event;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

/**
 * How many messages a host handles at once, and whose turn it is (waits and connections design §3.2, D395): a quarter of
 * the connections per plugin and half of them per host, half of either for messages that have failed before, and a place
 * that gets free goes to whoever has the fewest.
 */
class DeliveryPlacesTest {

    private static final Duration NOT_NOW = Duration.ofMillis(50);

    private final DeliveryPlaces places = new DeliveryPlaces(() -> 17);
    /** What has begun and is not over, in the order in which it began. */
    private final Map<String, DeliveryPlaces.Place> running = new LinkedHashMap<>();

    @Test
    void aHostHandlesEightMessagesAtOnceAndThePluginsShareThem() {
        line("billing", "invoices").untried(9);
        line("mailing", "receipts").untried(9);
        line("orders", "stock").untried(9);

        places.giveOut();

        assertEquals(8, running.size());
        assertEquals(List.of(3L, 3L, 2L), List.of(begun("invoices"), begun("receipts"), begun("stock")), "in turns");
    }

    @Test
    void aPluginAloneLeavesHalfOfTheHostsPlacesToTheOthers() {
        line("billing", "invoices").untried(9);
        line("billing", "refunds").untried(9);

        places.giveOut();

        assertEquals(4, running.size());
    }

    @Test
    void thePlacesFollowTheConnectionsThatWorkMayBeginWithAndThereIsAlwaysOne() {
        assertEquals(List.of(8, 4), placesOf(17));
        assertEquals(List.of(16, 8), placesOf(32));
        assertEquals(List.of(3, 1), placesOf(7));
        assertEquals(List.of(1, 1), placesOf(1));
        assertEquals(List.of(8, 4), placesOf(0), "nobody knows, so it is as with the pool the host has by default");
    }

    @Test
    void messagesThatHaveFailedLeaveHalfOfThePlacesToTheOthers() {
        TestLine invoices = line("billing", "invoices").failed(9);
        TestLine refunds = line("billing", "refunds").failed(9);

        places.giveOut();
        assertEquals(2, running.size(), "of a plugin's four");
        line("mailing", "receipts").failed(9);
        line("orders", "stock").failed(9);
        places.giveOut();
        assertEquals(4, running.size(), "of the host's eight");
        invoices.untried(3);
        refunds.untried(3);
        places.giveOut();

        assertEquals(4, begun("invoices") + begun("refunds"), "the plugin's new messages have the rest");
    }

    @Test
    void aPlaceThatGetsFreeGoesToThePluginThatHasNone() {
        line("billing", "invoices").untried(99);
        line("mailing", "receipts").untried(99);
        places.giveOut();
        assertEquals(8, running.size());

        line("orders", "stock").untried(1);
        places.giveOut();
        assertEquals(0, begun("stock"), "all places are taken");
        end(first("invoices"));

        assertEquals(1, begun("stock"), "the next one is its turn");
    }

    @Test
    void aSubscriptionWithSlowMessagesDoesNotHoldUpOneWithQuickOnes() {
        line("billing", "invoices").untried(99);
        line("billing", "refunds").untried(99);
        places.giveOut();
        assertEquals(List.of(2L, 2L), List.of(begun("invoices"), begun("refunds")));

        // Not one of the slow ones ends meanwhile.
        for (int quick = 0; quick < 50; quick++) {
            end(first("refunds"));
            assertEquals(List.of(2L, 2L), List.of(begun("invoices"), begun("refunds")), "after " + quick);
        }
    }

    @Test
    void aPluginWithQuickMessagesKeepsAPlaceHoweverMuchTheSlowOnesOfOthersHaveToDo() {
        line("billing", "invoices").untried(99);
        line("mailing", "receipts").untried(99);
        places.giveOut();
        line("orders", "stock").untried(99);
        end(first("receipts"));

        for (int quick = 0; quick < 50; quick++) {
            assertEquals(1, begun("stock"), "after " + quick);
            end(first("stock"));
        }
    }

    @Test
    void theSlowRetriesOfASubscriptionDoNotHoldUpTheQuickOnesOfAnother() {
        line("billing", "invoices").failed(99);
        line("billing", "refunds").failed(99);
        places.giveOut();

        for (int quick = 0; quick < 50; quick++) {
            assertEquals(List.of(1L, 1L), List.of(begun("invoices"), begun("refunds")), "after " + quick);
            end(first("refunds"));
        }
    }

    @Test
    void theSubscriptionsOfAPluginShareItsPlacesHoweverMuchOneOfThemHas() {
        line("billing", "invoices").untried(99);
        places.giveOut();
        assertEquals(4, begun("invoices"));

        line("billing", "refunds").untried(99);
        for (int each = 0; each < 5; each++) {
            end(first("invoices"));
        }

        assertEquals(List.of(2L, 2L), List.of(begun("invoices"), begun("refunds")));
    }

    @Test
    void oneSubscriptionsLongLineOfFailedMessagesDoesNotKeepAnothersFailedOneWaitingWhileThatHasNewOnesToo() {
        line("billing", "invoices").failed(99);
        TestLine refunds = line("billing", "refunds");
        places.giveOut();
        assertEquals(List.of("invoices failed 1", "invoices failed 2"), List.copyOf(running.keySet()));

        // A new message of the other subscription begins between any two failed ones.
        refunds.untried(1).failed(1);
        places.giveOut();
        end("refunds new 1");
        end("invoices failed 1");

        assertEquals(List.of("invoices failed 2", "refunds failed 1"), List.copyOf(running.keySet()));
    }

    @Test
    void withOnePlaceNewAndFailedMessagesTakeTurns() {
        DeliveryPlaces one = new DeliveryPlaces(() -> 1);
        TestLine invoices = new TestLine("invoices").untried(3).failed(3);
        one.join("billing", invoices);

        List<String> order = new ArrayList<>();
        one.giveOut();
        for (int i = 0; i < 6; i++) {
            order.add(running.keySet().iterator().next());
            end(order.get(i));
        }

        assertEquals(List.of("invoices new 1", "invoices failed 1", "invoices new 2", "invoices failed 2", "invoices new 3",
            "invoices failed 3"), order);
    }

    @Test
    void aPlaceIsGivenBackOnce() {
        line("billing", "invoices").untried(99);
        places.giveOut();
        DeliveryPlaces.Place first = running.get("invoices new 1");

        first.giveBack();
        first.giveBack();

        assertEquals(5, running.size(), "the one that is over, and four that are not");
    }

    @Test
    void whoeverWaitsForAPlaceGetsTheNextOfItsPluginAndNoneAfterItsTime() throws Exception {
        line("billing", "invoices").untried(99);
        places.giveOut();

        assertNull(places.await("billing", NOT_NOW));
        end(first("invoices"));
        assertEquals(4, running.size(), "nobody waits any more");

        CompletableFuture<DeliveryPlaces.Place> replay = new CompletableFuture<>();
        Thread operator = new Thread(() -> {
            try {
                replay.complete(places.await("billing", Duration.ofSeconds(60)));
            } catch (InterruptedException interrupted) {
                replay.completeExceptionally(interrupted);
            }
        });
        operator.start();
        awaitWaiting(operator);
        end(first("invoices"));
        DeliveryPlaces.Place place = replay.get(60, TimeUnit.SECONDS);
        assertNotNull(place);
        assertEquals(3, running.size(), "it is one of the four");
        place.giveBack();
        assertEquals(4, running.size());
    }

    @Test
    void ofThoseWhoWaitForAPlaceTheFirstToComeIsNext() throws Exception {
        line("billing", "invoices").untried(99);
        places.giveOut();
        List<String> order = Collections.synchronizedList(new ArrayList<>());
        List<Thread> operators = new ArrayList<>();
        for (String name : List.of("first", "second", "third")) {
            Thread operator = new Thread(() -> {
                try {
                    DeliveryPlaces.Place place = places.await("billing", Duration.ofSeconds(60));
                    order.add(name);
                    place.giveBack();
                } catch (InterruptedException interrupted) {
                    order.add(name + " was interrupted");
                }
            });
            operators.add(operator);
            operator.start();
            awaitWaiting(operator);
        }

        end(first("invoices"));
        for (Thread operator : operators) {
            operator.join(60_000);
        }

        assertEquals(List.of("first", "second", "third"), order);
    }

    @Test
    void nobodyGetsAPlaceOnceTheHostStopsAndWhoWaitsIsToldAtOnce() throws Exception {
        line("billing", "invoices").untried(99);
        places.giveOut();
        CompletableFuture<Boolean> none = new CompletableFuture<>();
        Thread operator = new Thread(() -> {
            try {
                none.complete(places.await("billing", Duration.ofSeconds(60)) == null);
            } catch (InterruptedException interrupted) {
                none.completeExceptionally(interrupted);
            }
        });
        operator.start();
        awaitWaiting(operator);

        places.close();

        assertTrue(none.get(20, TimeUnit.SECONDS));
        end(first("invoices"));
        assertEquals(3, running.size());
        assertNull(assertTimeoutPreemptively(Duration.ofSeconds(20), () -> places.await("mailing", Duration.ofSeconds(60))));
    }

    @Test
    void howeverManyThreadsTakePlacesAndGiveThemBackNoneIsLostAndNoneIsGivenTwice() throws Exception {
        int messages = 3_000;
        ExecutorService threads = Executors.newCachedThreadPool();
        CountDownLatch all = new CountDownLatch(4 * 2 * messages);
        AtomicInteger ofHost = new AtomicInteger();
        AtomicInteger mostOfHost = new AtomicInteger();
        AtomicInteger mostOfPlugin = new AtomicInteger();
        try {
            for (String plugin : List.of("billing", "mailing", "orders", "stock")) {
                AtomicInteger ofPlugin = new AtomicInteger();
                for (boolean fails : new boolean[] {false, true}) {
                    AtomicInteger left = new AtomicInteger(messages);
                    places.join(plugin, again -> again != fails || left.getAndDecrement() <= 0 ? null
                        : place -> threads.execute(() -> {
                            mostOfHost.accumulateAndGet(ofHost.incrementAndGet(), Math::max);
                            mostOfPlugin.accumulateAndGet(ofPlugin.incrementAndGet(), Math::max);
                            Thread.yield();
                            ofPlugin.decrementAndGet();
                            ofHost.decrementAndGet();
                            place.giveBack();
                            all.countDown();
                        }));
                }
            }
            for (int each = 0; each < 4; each++) {
                threads.execute(places::giveOut);
            }

            assertTrue(all.await(60, TimeUnit.SECONDS), () -> all.getCount() + " messages did not get a place");
        } finally {
            threads.shutdownNow();
        }
        assertTrue(mostOfHost.get() <= 8 && mostOfPlugin.get() <= 4, () -> mostOfHost + " at once, " + mostOfPlugin
            + " of one plugin");
        for (int each = 0; each < 8; each++) {
            assertNotNull(places.await("plugin-" + each, Duration.ofSeconds(10)), "place " + each + " is free again");
        }
        assertNull(places.await("plugin-8", NOT_NOW));
    }

    @Test
    void whoeverIsInterruptedWhileWaitingKeepsNoPlace() {
        line("billing", "invoices").untried(99);
        places.giveOut();

        Thread.currentThread().interrupt();
        assertThrows(InterruptedException.class, () -> places.await("billing", Duration.ofSeconds(30)));

        end(first("invoices"));
        assertEquals(4, running.size());
    }

    @Test
    void aLineThatHasLeftGetsNoFurtherPlace() {
        TestLine invoices = line("billing", "invoices").untried(99);
        places.giveOut();

        places.leave(invoices);
        end(first("invoices"));

        assertEquals(3, running.size());
    }

    /** How many places a host and one plugin have with so many connections to begin with. */
    private static List<Integer> placesOf(int connections) {
        List<Integer> places = new ArrayList<>();
        for (int plugins : new int[] {99, 1}) {
            AtomicInteger begun = new AtomicInteger();
            DeliveryPlaces some = new DeliveryPlaces(() -> connections);
            for (int plugin = 0; plugin < plugins; plugin++) {
                some.join("plugin-" + plugin, again -> again ? null : place -> begun.incrementAndGet());
            }
            some.giveOut();
            places.add(begun.get());
        }
        return places;
    }

    private static void awaitWaiting(Thread operator) throws InterruptedException {
        while (operator.isAlive() && operator.getState() != Thread.State.TIMED_WAITING) {
            Thread.sleep(1);
        }
    }

    private TestLine line(String plugin, String subscription) {
        TestLine line = new TestLine(subscription);
        places.join(plugin, line);
        return line;
    }

    private long begun(String subscription) {
        return running.keySet().stream().filter(message -> message.startsWith(subscription)).count();
    }

    private String first(String subscription) {
        return running.keySet().stream().filter(message -> message.startsWith(subscription)).findFirst().orElseThrow();
    }

    private void end(String message) {
        running.remove(message).giveBack();
    }

    /** The messages of one subscription. */
    private final class TestLine implements DeliveryPlaces.Line {

        private final String name;
        private final Deque<String> untried = new ArrayDeque<>();
        private final Deque<String> failed = new ArrayDeque<>();

        TestLine(String name) {
            this.name = name;
        }

        TestLine untried(int count) {
            for (int number = 1; number <= count; number++) {
                untried.add(name + " new " + number);
            }
            return this;
        }

        TestLine failed(int count) {
            for (int number = 1; number <= count; number++) {
                failed.add(name + " failed " + number);
            }
            return this;
        }

        @Override
        public DeliveryPlaces.Delivery next(boolean again) {
            String message = again ? failed.poll() : untried.poll();
            return message == null ? null : place -> running.put(message, place);
        }
    }
}
