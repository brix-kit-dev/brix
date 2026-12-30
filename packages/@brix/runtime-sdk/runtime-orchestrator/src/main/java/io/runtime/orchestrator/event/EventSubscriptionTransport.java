/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.event;

import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import io.runtime.orchestrator.outbox.CanonicalOutboxMessage;

/**
 * L2B boundary to a broker that delivers events per subscription (Kafka design §4.2, §11.1).
 * <p>The runtime creates every subscription (root BRX-RS-MANIFEST-029): once the plugins have started it
 * asks the adapter to consume each of them. The adapter reads, and puts every record into the subscription's
 * {@link SubscriptionWindow}, which delivers them in order per partition key. It keeps an event a subscription could not
 * deliver in that subscription's parking place until an operator replays it. Plugins never see a consumer, a topic or an
 * offset.</p>
 */
public interface EventSubscriptionTransport {

    /**
     * Whether the broker can be reached now.
     *
     * @return reachability
     */
    boolean ready();

    /**
     * Makes sure the broker holds what sending these events needs, such as a topic per event type.
     *
     * @param eventTypes event types the plugins publish and no subscription of this host takes
     * @throws RuntimeException when the broker cannot be prepared now; the runtime tries again
     */
    void prepare(Set<String> eventTypes);

    /**
     * Starts consuming a subscription. The consumption makes sure by itself that the broker holds what the subscription
     * needs, such as its topic and its parking place. Whatever fails, it tries again until it is stopped (Kafka design §14
     * K10, K15), so what the broker does not take of one subscription holds back no other.
     *
     * @param subscription the subscription
     * @param delivery delivers each record and decides what happens to it; the adapter hands it to the subscription's
     *     window
     * @return the running consumption
     */
    Consumption consume(ConsumedSubscription subscription, SubscriptionDelivery delivery);

    /**
     * Lists the parked events of each subscription, the earliest parked first, without payloads.
     *
     * @param limit most events listed per subscription
     * @return parked events by subscription name; a subscription is left out while this host cannot tell what it has
     *     parked, which is not the same as nothing
     * @throws RuntimeException while this host cannot tell it of any subscription
     */
    Map<String, List<ParkedEvent>> parked(int limit);

    /**
     * Finds a parked event of a subscription.
     *
     * @param subscription the subscription
     * @param eventId the event id, as listed
     * @return the parked event, or empty when the subscription holds none with this id
     * @throws RuntimeException while this host cannot tell what is parked, which is not the same as nothing
     */
    Optional<ParkedEvent> parkedEvent(ConsumedSubscription subscription, String eventId);

    /**
     * Returns a parked event of a subscription as it was received, to deliver it again.
     *
     * @param subscription the subscription
     * @param eventId the event id, as listed
     * @return the event, or empty when none is parked with this id or the record is not an event envelope
     * @throws RuntimeException when the broker does not give the record back now; the event stays parked
     */
    Optional<CanonicalOutboxMessage> parkedMessage(ConsumedSubscription subscription, String eventId);

    /**
     * Releases a parked event once it was delivered again.
     *
     * @param subscription the subscription
     * @param eventId the event id, as listed
     */
    void release(ConsumedSubscription subscription, String eventId);

    /**
     * Asks the broker how many messages each subscription has not finished, for the operational message view (root
     * BRX-RS-HOST-025). Nobody joins the subscription for it, and nothing moves where it stands. That is at the first
     * message it has not finished; it may have finished later ones, so the number is the most there can be.
     *
     * @param subscriptions the subscriptions
     * @return the numbers by subscription name, within two seconds or so; a subscription the broker has not told of by then
     *     is left out, and takes none of the others with it. The default is for a transport that cannot tell of any
     */
    default CompletionStage<Map<String, Long>> unfinished(Collection<ConsumedSubscription> subscriptions) {
        return CompletableFuture.completedFuture(Map.of());
    }

    /**
     * How long the broker keeps a published message for subscriptions that have not consumed it yet (Kafka design
     * D34). The inboxes keep their records at least this much longer than the outboxes keep published messages.
     *
     * @return the broker's retention; zero when it keeps nothing
     */
    default Duration retention() {
        return Duration.ZERO;
    }

    /**
     * A subscription being consumed.
     */
    interface Consumption {

        /**
         * Whether the subscription is being consumed. After a failure it is only once it has gone on for a while: what
         * fails again at every try must not look well in between.
         *
         * @return whether it runs
         */
        boolean running();

        /**
         * What keeps the subscription from being consumed, such as a right the broker does not give it. It is tried again.
         *
         * @return the last failure, or {@code null} while the subscription is being consumed
         */
        default Throwable failure() {
            return null;
        }

        /**
         * Whether this host has left the subscription to the others, since too many of its handler's threads do not come
         * back ({@link SubscriptionWindow}). It is not running then, and that is no fault of the host's.
         *
         * @return whether it is away
         */
        default boolean away() {
            return false;
        }

        /**
         * How long the record in the handler has been there, zero when none is (Kafka design §14 K10).
         *
         * @return the handling age
         */
        default Duration handlingFor() {
            return Duration.ZERO;
        }

        /**
         * Tells the consumption to stop, and returns at once. The runtime tells all of a host's before it waits for the
         * first, so that a slow one does not keep the others going.
         */
        void beginStop();

        /**
         * Stops fetching, lets the records in hand finish, keeps the position reached and closes.
         *
         * @param timeout how long to wait for the records in hand
         */
        void stop(Duration timeout);
    }
}
