/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.event;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import java.time.Duration;
import java.time.Instant;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;
import org.mockito.MockMakers;

import io.runtime.orchestrator.outbox.OutboxRelayPolicy;

/** When a subscription pauses, for how long, and what ends that (waits and connections design §3.2, D394). */
class SubscriptionPauseTest {

    private static final ConsumedSubscription INVOICES =
        new ConsumedSubscription("app-billing", "invoice.v1", "OrderPlaced", ConsumedSubscription.EVENT);
    private static final Instant START = Instant.parse("2026-12-26T00:00:00Z");

    /** The host's defaults. The jitter is a millisecond the first time, two the second time, and so on. */
    private final SubscriptionDelivery delivery = new SubscriptionDelivery(INVOICES,
        mock(EventDelivery.class, withSettings().mockMaker(MockMakers.INLINE)),
        new OutboxRelayPolicy(1, 6, Duration.ofSeconds(30), Duration.ofSeconds(5), Duration.ofSeconds(5),
            Duration.ofMinutes(5), Duration.ofHours(24)),
        Duration::ofMillis, EventSubscriptionMetrics.NOOP);
    private final SubscriptionPause pause = new SubscriptionPause(INVOICES, delivery);
    private Instant now = START;

    @Test
    void theTenthDifferentMessageThatIsNotDoneBeginsAPause() {
        notDone(1, 9);
        assertFalse(pause.isOn());
        assertTrue(pause.lets(true, now), "until then others may be in their handlers");

        notDone(10, 10);

        assertTrue(pause.isOn());
        assertFalse(pause.lets(false, now));
    }

    @Test
    void aMessageThatIsNotDoneAgainAndAgainCountsOnce() {
        for (int times = 0; times < 5; times++) {
            notDone(1, 1);
        }
        notDone(2, 9);
        assertFalse(pause.isOn());

        pause.notDone(message(1, 1), EventDelivery.HANDLER_FAILED, now);

        assertTrue(pause.isOn(), "the same offset of another partition is another message");
    }

    @Test
    void oneThatIsDoneInBetweenBeginsTheRowAnew() {
        notDone(1, 9);
        pause.done(now);

        notDone(2, 10);
        assertFalse(pause.isOn());
        notDone(1, 1);

        assertTrue(pause.isOn(), "one of before counts again");
    }

    @Test
    void oneIsTriedAfterFiveTenTwentyFortyAndThenSixtySecondsAndNothingStartsInBetween() {
        notDone(1, 10);

        int times = 0;
        for (int seconds : new int[] {5, 10, 20, 40, 60, 60}) {
            Instant next = now.plusSeconds(seconds).plusMillis(++times);
            assertFalse(pause.lets(false, next.minusMillis(1)), seconds + " s are not over");
            assertFalse(pause.lets(true, next), "another one is in its handler");
            assertTrue(pause.lets(false, next), seconds + " s are over");
            now = next.plusSeconds(1);
            pause.triedInVain(now);
        }
        assertTrue(pause.isOn());
    }

    @Test
    void oneThatIsDoneEndsThePauseAndTheNextOneBeginsWithTheShortestTime() {
        notDone(1, 10);
        pause.triedInVain(now);
        pause.triedInVain(now);

        pause.done(now);

        assertFalse(pause.isOn());
        assertTrue(pause.lets(true, now));
        notDone(1, 10);
        assertFalse(pause.lets(false, now.plusSeconds(5)));
        assertTrue(pause.lets(false, now.plusSeconds(5).plusMillis(1)));
    }

    @Test
    void aPauseLastsADayAtMostAndTheNextOneBeginsOnlyOnceAMessageIsDone() {
        notDone(1, 10);
        now = START.plus(Duration.ofHours(24)).minusMillis(1);
        assertFalse(pause.lets(true, now));

        now = now.plusMillis(1);

        assertTrue(pause.lets(true, now), "as without a pause");
        assertFalse(pause.isOn());
        notDone(11, 40);
        assertFalse(pause.isOn(), "they are parked after their last attempt");
        assertTrue(pause.isUnsolved(), "it still shows on the gauge, for nothing is done yet");
        pause.done(now);
        assertFalse(pause.isUnsolved());
        notDone(41, 50);
        assertTrue(pause.isOn());
    }

    @Test
    void aSubscriptionThatIsToGoOnDoesNotPause() {
        SubscriptionPause never = new SubscriptionPause(INVOICES, delivery.withoutPause());

        IntStream.rangeClosed(1, 40)
            .forEach(offset -> never.notDone(message(0, offset), EventDelivery.HANDLER_FAILED, now));

        assertFalse(never.isOn());
        assertTrue(never.lets(true, now));
    }

    /** The messages of these offsets of the first partition are to be tried again, one after another. */
    private void notDone(int from, int to) {
        IntStream.rangeClosed(from, to)
            .forEach(offset -> pause.notDone(message(0, offset), EventDelivery.HANDLER_FAILED, now));
    }

    private static ReceivedRecord message(int partition, long offset) {
        ReceivedRecord message = mock(ReceivedRecord.class);
        when(message.partition()).thenReturn(partition);
        when(message.offset()).thenReturn(offset);
        return message;
    }
}
