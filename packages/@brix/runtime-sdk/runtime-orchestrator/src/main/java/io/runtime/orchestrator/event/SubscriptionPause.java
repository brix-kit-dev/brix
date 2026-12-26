/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.event;

import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Pauses a subscription on this host when one message after another is not done (waits and connections design §3.2, D394).
 * That is hardly the fault of each of them: the handler is broken, or what it needs is away. Without the pause they would
 * all be parked. This is what Oracle WebLogic does for its message-driven beans, with the same numbers.
 *
 * <ul>
 *   <li>A pause begins when {@value #IN_A_ROW} different messages in a row are not done. Not done is a message that is to be
 *   tried again, whatever the reason; until one is done, a message that fails again and again counts once. A message that is
 *   parked at once, such as one that nobody can decode, neither counts nor ends the row.</li>
 *   <li>During a pause one message at a time is tried, a new one and one that has failed in turn, and nothing else starts.
 *   When it is not done the next one is tried after twice the time: after 5 seconds at first and a minute at most, by
 *   default. As soon as one is done the subscription goes on as before.</li>
 *   <li>A pause lasts as long as a message may wait, 24 hours by default. Then the messages are tried and parked as without
 *   it, until one is done and the next row can begin.</li>
 * </ul>
 *
 * <p>What a try costs a message stays as it is. The count is this host's own: it does not change when partitions come and
 * go, and begins anew when the host does. The window's monitor guards all of it.</p>
 */
final class SubscriptionPause {

    /** How many different messages in a row are not done when a pause begins. */
    static final int IN_A_ROW = 10;

    private static final Logger log = LoggerFactory.getLogger(SubscriptionPause.class);

    private final ConsumedSubscription subscription;
    private final SubscriptionDelivery delivery;
    /** The messages that were not done since the last one that was, by their partition and offset. */
    private final Set<Map.Entry<Integer, Long>> row = new HashSet<>();
    /** When the pause began; {@code null} while there is none. */
    private Instant since;
    /** How often the pause has waited for its next try, and until when it waits now. */
    private int waits;
    private Instant until;
    /** Whether a pause has lasted as long as it may, and no message was done since. */
    private boolean spent;

    /**
     * Creates the pause of a subscription, which does not pause yet.
     *
     * @param subscription the subscription
     * @param delivery says whether it pauses at all, and for how long
     */
    SubscriptionPause(ConsumedSubscription subscription, SubscriptionDelivery delivery) {
        this.subscription = Objects.requireNonNull(subscription, "subscription must not be null");
        this.delivery = Objects.requireNonNull(delivery, "delivery must not be null");
    }

    /** Whether the subscription pauses. */
    boolean isOn() {
        return since != null;
    }

    /** Whether no message was done since a pause began, also when it has lasted as long as it may. */
    boolean isUnsolved() {
        return isOn() || spent;
    }

    /**
     * Whether a message may start. A pause that has lasted as long as it may ends here.
     *
     * @param others whether others are in their handlers
     * @param now the time
     * @return whether one may
     */
    boolean lets(boolean others, Instant now) {
        if (since != null && !now.isBefore(since.plus(delivery.longestWait()))) {
            log.warn("event=event.pause_limit_reached subscription={} paused_s={} reason=no message was done; until one is, "
                + "they are parked after their last attempt", subscription.name(), pausedFor(now).toSeconds());
            since = null;
            spent = true;
        }
        return since == null || !others && !now.isBefore(until);
    }

    /** A message is done. */
    void done(Instant now) {
        row.clear();
        spent = false;
        if (since != null) {
            log.info("event=event.subscription_resumed subscription={} paused_s={}", subscription.name(),
                pausedFor(now).toSeconds());
            since = null;
        }
    }

    /**
     * A message that did not start in a pause is to be tried again.
     *
     * @param message the message
     * @param errorCode why it is not done
     * @param now the time
     */
    void notDone(ReceivedRecord message, String errorCode, Instant now) {
        if (since != null || spent || !delivery.pauses()) {
            return;
        }
        row.add(Map.entry(message.partition(), message.offset()));
        if (row.size() < IN_A_ROW) {
            return;
        }
        row.clear();
        since = now;
        waits = 0;
        log.warn("event=event.subscription_paused subscription={} not_done_in_a_row={} last_code={} next_try_ms={}",
            subscription.name(), IN_A_ROW, errorCode, waitOnceMore(now).toMillis());
    }

    /** The message that was tried in the pause was not done, whether it is tried again or parked. */
    void triedInVain(Instant now) {
        if (since != null) {
            waitOnceMore(now);
        }
    }

    private Duration waitOnceMore(Instant now) {
        Duration wait = delivery.waitAfter(++waits);
        until = now.plus(wait);
        return wait;
    }

    private Duration pausedFor(Instant now) {
        return Duration.between(since, now);
    }
}
