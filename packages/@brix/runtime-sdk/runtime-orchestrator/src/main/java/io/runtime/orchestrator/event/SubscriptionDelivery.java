/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.event;

import java.time.Clock;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.IntFunction;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.runtime.orchestrator.invocation.FatalErrors;
import io.runtime.orchestrator.outbox.CanonicalOutboxMessage;
import io.runtime.orchestrator.outbox.OutboxRelayPolicy;

/**
 * Delivers the records of one subscription and decides what happens to each (Kafka design §4.2, D20).
 * <p>The subscription's {@link SubscriptionWindow} hands every record to {@link #receive} in order per partition key, with
 * the number of the attempt. A delivered record is done. A permanent failure, or any failure on the last attempt, parks
 * the record: the transport keeps it in the subscription's parking place, the window reports it through {@link #parked},
 * and goes on. Any other failure keeps the record where it is: it is delivered again after the delay, before any later
 * record of its key. The attempts, backoff and jitter are the relay's (root BRX-RS-MESSAGE-015, MESSAGE-028).</p>
 * <p>A subscriber that is not there spends no attempt: the record waits, and is parked like any other once it has
 * waited the relay's limit (root BRX-RS-RESILIENCE-002, standard-link plan D91). The transport says how long it has
 * waited. It keeps that in memory, as it keeps the attempts, so a host that restarts starts counting again.</p>
 */
public final class SubscriptionDelivery {

    /** A record that is not an event envelope; it is parked at once. */
    public static final String ENVELOPE_INVALID = "EVENT_ENVELOPE_INVALID";
    /** The subscriber, or its database, cannot take the record now; it waits without spending an attempt. */
    public static final String OWNER_UNAVAILABLE = "EVENT_OWNER_UNAVAILABLE";
    /** The failures that say the owner is not there. Nothing else does, whatever is in their chain (plan D90). */
    private static final java.util.Set<String> OWNER_NOT_THERE = java.util.Set.of(OWNER_UNAVAILABLE,
        EventDelivery.SUBSCRIBER_NOT_READY, io.runtime.orchestrator.command.CommandDelivery.PROVIDER_NOT_READY);
    /** A failure the delivery core did not classify; it is retried. */
    static final String UNEXPECTED = "EVENT_UNEXPECTED";

    private static final Logger log = LoggerFactory.getLogger(SubscriptionDelivery.class);

    private final ConsumedSubscription subscription;
    private final EventDelivery delivery;
    private final OutboxRelayPolicy policy;
    private final IntFunction<Duration> jitter;
    private final EventSubscriptionMetrics metrics;
    private final boolean pauses;

    /**
     * Creates the delivery of one subscription with random jitter.
     *
     * @param subscription the subscription
     * @param delivery the delivery core
     * @param policy attempts, backoff and jitter
     * @param metrics the subscription's metrics
     */
    public SubscriptionDelivery(
            ConsumedSubscription subscription,
            EventDelivery delivery,
            OutboxRelayPolicy policy,
            EventSubscriptionMetrics metrics) {
        this(subscription, delivery, policy, attempt -> randomJitter(policy.retryJitterMax()), metrics);
    }

    /**
     * Creates the delivery of one subscription.
     *
     * @param subscription the subscription
     * @param delivery the delivery core
     * @param policy attempts, backoff and jitter
     * @param jitter jitter added to each retry delay, by attempt
     * @param metrics the subscription's metrics
     */
    public SubscriptionDelivery(
            ConsumedSubscription subscription,
            EventDelivery delivery,
            OutboxRelayPolicy policy,
            IntFunction<Duration> jitter,
            EventSubscriptionMetrics metrics) {
        this(subscription, delivery, policy, jitter, metrics, true);
    }

    private SubscriptionDelivery(
            ConsumedSubscription subscription,
            EventDelivery delivery,
            OutboxRelayPolicy policy,
            IntFunction<Duration> jitter,
            EventSubscriptionMetrics metrics,
            boolean pauses) {
        this.subscription = Objects.requireNonNull(subscription, "subscription must not be null");
        this.delivery = Objects.requireNonNull(delivery, "delivery must not be null");
        this.policy = Objects.requireNonNull(policy, "policy must not be null");
        this.jitter = Objects.requireNonNull(jitter, "jitter must not be null");
        this.metrics = Objects.requireNonNull(metrics, "metrics must not be null");
        this.pauses = pauses;
    }

    /** The same delivery for a subscription that does not pause, however many of its messages are not done. */
    SubscriptionDelivery withoutPause() {
        return new SubscriptionDelivery(subscription, delivery, policy, jitter, metrics, false);
    }

    /** Whether the subscription pauses when one message after another is not done ({@link SubscriptionPause}). */
    boolean pauses() {
        return pauses;
    }

    public ConsumedSubscription subscription() {
        return subscription;
    }

    public EventSubscriptionMetrics metrics() {
        return metrics;
    }

    /**
     * Opens the subscription's window, which the transport puts the records into that it reads. Its deliveries share the
     * host's places with those of the other subscriptions.
     *
     * @param standstill how long the broker's group waits for a member it does not hear from
     * @param clock the host's clock
     * @return the window, which the transport closes
     */
    public SubscriptionWindow window(Duration standstill, Clock clock) {
        return new SubscriptionWindow(subscription, this, delivery.places(), delivery.keepsInbox(subscription), standstill,
            clock);
    }

    /**
     * Delivers one record that has not waited for its subscriber to the subscriber.
     *
     * @param message the event
     * @param attempt this delivery's attempt, from 1
     * @return what the transport does with the record
     */
    public Outcome receive(CanonicalOutboxMessage message, int attempt) {
        return receive(message, attempt, Waited.NOT_YET);
    }

    /**
     * Delivers one record to the subscriber.
     *
     * @param message the event
     * @param attempt this delivery's attempt, from 1
     * @param waited how long the record has waited for the subscriber
     * @return what the transport does with the record
     */
    public Outcome receive(CanonicalOutboxMessage message, int attempt, Waited waited) {
        try {
            delivery.deliverTo(subscription.pluginId(), subscription.handlerId(), attempt(message, attempt));
            metrics.recordDelivered(message.messageType());
            return Outcome.DELIVERED;
        } catch (EventDeliveryException failure) {
            if (unavailable(failure)) {
                return waitOrPark(message, failure.errorCode(), attempt, waited);
            }
            if (failure.permanent()) {
                // The parked record keeps only the code, and that does not say, for example, which version it was.
                log.warn("event=event.refused subscription={} type={} event_id={} code={} reason={}",
                    subscription.name(), message.messageType(), message.eventId(), failure.errorCode(),
                    failure.getMessage());
            }
            return failed(message, failure.errorCode(), failure.permanent(), attempt);
        } catch (RuntimeException | Error failure) {
            // An Error from a handler fails this delivery, not the thread it runs on (Kafka design §14 K10).
            FatalErrors.rethrow(failure);
            log.warn("event=event.delivery_failed subscription={} type={} event_id={} code={} attempt={}",
                subscription.name(), message.messageType(), message.eventId(), UNEXPECTED, attempt, failure);
            return failed(message, UNEXPECTED, false, attempt);
        }
    }

    /**
     * Reports a record the transport parked.
     *
     * @param eventType the event type, or {@code null} for a record that is not an event envelope
     * @param eventId the event id, or where the broker held the record
     * @param errorCode why it was parked
     * @param attempts deliveries tried
     */
    public void parked(String eventType, String eventId, String errorCode, int attempts) {
        metrics.recordParked(eventType, errorCode);
        log.warn("event=event.parked subscription={} type={} event_id={} code={} attempts={}",
            subscription.name(), eventType, eventId, errorCode, attempts);
    }

    /** Why a message is parked whose handler did not come back, so that its thread was given up. */
    static String stuck(ConsumedSubscription subscription) {
        return subscription.command() ? io.runtime.orchestrator.command.CommandDelivery.HANDLER_STUCK
            : EventDelivery.HANDLER_STUCK;
    }

    /** Whether the failure says the subscriber or its database is not there, rather than that the handler failed. */
    static boolean unavailable(EventDeliveryException failure) {
        return OWNER_NOT_THERE.contains(failure.errorCode());
    }

    /**
     * The subscriber or its database is not there: the record waits for it without spending an attempt (Kafka design
     * §14 K11), as the relay waits for the broker (D21), instead of being parked and passed. A wait has its budget too,
     * though: parked, the record is seen, and stays when the topic's retention would have taken it.
     */
    private Outcome waitOrPark(CanonicalOutboxMessage message, String errorCode, int attempt, Waited waited) {
        if (waited.sofar().compareTo(longestWait()) >= 0) {
            log.warn("event=event.wait_limit_reached subscription={} type={} event_id={} code={} waited_s={}",
                subscription.name(), message.messageType(), message.eventId(), errorCode, waited.sofar().toSeconds());
            return Outcome.park(errorCode);
        }
        Duration wait = waitAfter(waited.times() + 1);
        metrics.recordRetry(message.messageType(), OWNER_UNAVAILABLE);
        log.info("event=event.subscriber_waiting subscription={} type={} event_id={} code={} attempt={} delay_ms={}",
            subscription.name(), message.messageType(), message.eventId(), errorCode, attempt, wait.toMillis());
        return Outcome.waitFor(OWNER_UNAVAILABLE, wait);
    }

    /**
     * How long the subscriber is waited for before the next try, jitter included.
     *
     * @param times how often it has been waited for, this time included
     * @return the time
     */
    Duration waitAfter(int times) {
        return policy.waitAfter(times).plus(jitter.apply(times));
    }

    /** How long the subscriber is waited for at most. */
    Duration longestWait() {
        return policy.maxWait();
    }

    private Outcome failed(CanonicalOutboxMessage message, String errorCode, boolean permanent, int attempt) {
        if (permanent || attempt >= policy.maxAttempts()) {
            return Outcome.park(errorCode);
        }
        Duration delay = policy.backoffAfter(attempt).plus(jitter.apply(attempt));
        metrics.recordRetry(message.messageType(), errorCode);
        log.info("event=event.retry_scheduled subscription={} type={} event_id={} code={} attempt={} delay_ms={}",
            subscription.name(), message.messageType(), message.eventId(), errorCode, attempt, delay.toMillis());
        return Outcome.retry(errorCode, delay);
    }

    private static CanonicalOutboxMessage attempt(CanonicalOutboxMessage message, int attempt) {
        return new CanonicalOutboxMessage(message.messageId(), message.eventId(), message.messageKind(),
            message.messageType(), message.schemaVersion(), message.reliability(), message.producerPluginId(),
            message.scope(), message.tenantId(), message.partitionKey(), message.occurredAt(), message.correlationId(),
            message.causationId(), message.traceparent(), message.tracestate(), message.payload(), Math.max(1, attempt));
    }

    private static Duration randomJitter(Duration max) {
        long upperBound = max.toMillis() + 1L;
        if (upperBound <= 1L) {
            return Duration.ZERO;
        }
        return Duration.ofMillis(ThreadLocalRandom.current().nextLong(0L, upperBound));
    }

    /**
     * How long a record has waited for its subscriber.
     *
     * @param times how often it has waited so far
     * @param sofar how long since it first failed
     */
    public record Waited(int times, Duration sofar) {

        /** A record that has not waited. */
        public static final Waited NOT_YET = new Waited(0, Duration.ZERO);
    }

    /**
     * What the transport does with a record.
     *
     * @param kind delivered, retry or park
     * @param errorCode why it failed, or {@code null} when delivered
     * @param delay how long to wait before the retry, or zero
     */
    public record Outcome(Kind kind, String errorCode, Duration delay) {

        /** The subscriber committed the record, or had committed it before. */
        public static final Outcome DELIVERED = new Outcome(Kind.DELIVERED, null, Duration.ZERO);

        static Outcome retry(String errorCode, Duration delay) {
            return new Outcome(Kind.RETRY, errorCode, delay);
        }

        static Outcome park(String errorCode) {
            return new Outcome(Kind.PARK, errorCode, Duration.ZERO);
        }

        static Outcome waitFor(String errorCode, Duration delay) {
            return new Outcome(Kind.WAIT, errorCode, delay);
        }
    }

    /** What happens to a record. */
    public enum Kind {
        /** Done: move past it. */
        DELIVERED,
        /** Deliver it again after the delay, before any later record of its key. */
        RETRY,
        /** Keep it in the subscription's parking place, then move past it. */
        PARK,
        /** The subscriber cannot take the record now: try the same attempt again after the delay. */
        WAIT
    }
}
