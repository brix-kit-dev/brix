/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.event;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import io.runtime.orchestrator.event.SimulatedSubscription.Handler;
import io.runtime.orchestrator.event.SimulatedSubscription.Message;
import io.runtime.orchestrator.event.SimulatedSubscription.Try;

/**
 * What a subscription parks while its handler is broken or its database is away for hours, and that it goes on by
 * itself (waits and connections design §3.2, D394). The hours pass in seconds: {@link SimulatedSubscription}.
 */
class SubscriptionPauseOverTimeTest {

    private static final Duration HOUR = Duration.ofHours(1);
    private static final Logger EVENTS = (Logger) LoggerFactory.getLogger("io.runtime.orchestrator.event");

    @BeforeAll
    static void logNothing() {
        EVENTS.setLevel(Level.OFF);
    }

    @AfterAll
    static void logAgain() {
        EVENTS.setLevel(null);
    }

    @Test
    void aHandlerThatIsBrokenForEightHoursParksHardlyAMessageAndGoesOnByItself() {
        Duration repaired = HOUR.multipliedBy(8);
        try (SimulatedSubscription subscription =
                subscription(ConsumedSubscription.EVENT, failingUntil(repaired, Try.THROWS))) {
            subscription.arrive(300, Duration.ZERO, repaired.plus(HOUR), 1);

            subscription.runUntil(repaired.plusHours(2));

            assertAtMost(15, subscription.messages(), Message::isParked);
            assertAllDone(subscription);
        }
    }

    @Test
    void anotherSubscriptionOfThePluginThatGetsMessagesCostsItNoneOfItsOwn() {
        Duration repaired = HOUR.multipliedBy(8);
        try (SimulatedSubscription subscription =
                subscription(ConsumedSubscription.EVENT, failingUntil(repaired, Try.THROWS))) {
            subscription.arrive(300, Duration.ZERO, repaired, 1);
            subscription.hasNeighbour(300, repaired);

            subscription.runUntil(repaired.plusHours(1));

            assertAtMost(15, subscription.messages(), Message::isParked);
            assertAllDone(subscription);
        }
    }

    @Test
    void commandsPauseLikeEventsAndThoseOfOneKeyStayInOrder() {
        Duration repaired = HOUR.multipliedBy(3);
        try (SimulatedSubscription subscription =
                subscription(ConsumedSubscription.COMMAND, failingUntil(repaired, Try.THROWS))) {
            subscription.arrive(300, Duration.ZERO, repaired.plus(HOUR), 5);

            subscription.runUntil(repaired.plusHours(2));

            assertAtMost(15, subscription.messages(), Message::isParked);
            assertAllDone(subscription);
        }
    }

    @Test
    void partitionsThatComeAndGoCostNoFurtherMessage() {
        Duration repaired = HOUR.multipliedBy(3);
        try (SimulatedSubscription subscription =
                subscription(ConsumedSubscription.EVENT, failingUntil(repaired, Try.THROWS))) {
            subscription.arrive(300, Duration.ZERO, repaired, 1);
            for (int minutes = 5; minutes < 180; minutes += 5) {
                subscription.move(Duration.ofMinutes(minutes));
            }

            subscription.runUntil(repaired.plusHours(1));

            assertAtMost(15, subscription.messages(), Message::isParked);
            assertAllDone(subscription);
        }
    }

    @Test
    void aDatabaseThatIsAwayForThreeHoursParksNothing() {
        Duration back = HOUR.multipliedBy(3);
        try (SimulatedSubscription subscription =
                subscription(ConsumedSubscription.EVENT, failingUntil(back, Try.AWAY))) {
            subscription.arrive(300, Duration.ZERO, back, 1);

            subscription.runUntil(back.plusHours(1));

            assertAtMost(0, subscription.messages(), Message::isParked);
            assertAllDone(subscription);
        }
    }

    @Test
    void afterADayTheyAreParkedAsEverAndTheNextPauseCanBeginOnceOneIsDone() {
        Duration day = Duration.ofDays(1);
        Duration good = day.plusHours(2);
        Duration brokenAgain = good.plusHours(1);
        try (SimulatedSubscription subscription = subscription(ConsumedSubscription.EVENT, (message, at) ->
                at.compareTo(good) < 0 || at.compareTo(brokenAgain) >= 0 && at.compareTo(brokenAgain.plus(HOUR)) < 0
                    ? Try.THROWS : Try.DONE)) {
            subscription.arrive(60, Duration.ZERO, brokenAgain.plus(HOUR), 1);

            subscription.runUntil(brokenAgain.plusHours(2));

            assertAtMost(40, subscription.messages(), message -> isParkedBetween(message, Duration.ZERO, day));
            assertAtMost(0, subscription.messages(),
                message -> message.sentAt.compareTo(day) < 0 && !message.isParked());
            assertAtMost(15, subscription.messages(),
                message -> isParkedBetween(message, good, brokenAgain.plusHours(2)));
            assertAllDone(subscription);
        }
    }

    @Test
    void nineBadMessagesAreTriedAndParkedAsEverAndTheOthersDoNotWait() {
        // Nobody can tell nine bad messages from a handler that is broken for a moment, so nothing pauses for them.
        Set<String> bad = IntStream.range(100, 109).mapToObj(number -> "evt-" + number).collect(Collectors.toSet());
        try (SimulatedSubscription subscription = subscription(ConsumedSubscription.EVENT,
                (message, at) -> bad.contains(message.id) ? Try.THROWS : Try.DONE)) {
            subscription.arrive(300, Duration.ZERO, HOUR, 1);

            subscription.runUntil(HOUR.multipliedBy(2));

            for (Message message : subscription.messages()) {
                assertEquals(bad.contains(message.id), message.isParked());
                if (message.isParked()) {
                    assertEquals(6, message.attempts);
                    assertAtMost(Duration.ofMinutes(4), message.parkedAt.minus(message.sentAt));
                } else {
                    assertAtMost(Duration.ofSeconds(2), message.doneAt.minus(message.sentAt));
                }
            }
        }
    }

    private static SimulatedSubscription subscription(String kind, Handler handler) {
        return new SimulatedSubscription(new ConsumedSubscription("app-billing", "invoice.v1", "OrderPlaced", kind), 12,
            52, handler);
    }

    private static Handler failingUntil(Duration end, Try failure) {
        return (message, at) -> at.compareTo(end) < 0 ? failure : Try.DONE;
    }

    private static boolean isParkedBetween(Message message, Duration from, Duration until) {
        return message.isParked() && message.parkedAt.compareTo(from) >= 0 && message.parkedAt.compareTo(until) < 0;
    }

    private static void assertAllDone(SimulatedSubscription subscription) {
        assertAtMost(0, subscription.messages(), message -> !message.isDone() && !message.isParked());
        assertEquals(0, subscription.outOfOrder(), "those of one key are done in the order they were sent");
    }

    private static void assertAtMost(int most, List<Message> messages, Predicate<Message> which) {
        long count = messages.stream().filter(which).count();
        assertTrue(count <= most, count + " of " + messages.size() + ", and at most " + most);
    }

    private static void assertAtMost(Duration most, Duration time) {
        assertTrue(time.compareTo(most) <= 0, time + ", and at most " + most);
    }
}
