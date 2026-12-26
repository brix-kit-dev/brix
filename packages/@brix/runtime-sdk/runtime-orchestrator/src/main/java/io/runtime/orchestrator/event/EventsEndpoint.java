/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.event;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.actuate.endpoint.Access;
import org.springframework.boot.actuate.endpoint.SecurityContext;
import org.springframework.boot.actuate.endpoint.annotation.DeleteOperation;
import org.springframework.boot.actuate.endpoint.annotation.ReadOperation;
import org.springframework.boot.actuate.endpoint.annotation.Selector;
import org.springframework.boot.actuate.endpoint.annotation.WriteOperation;
import org.springframework.boot.actuate.endpoint.web.WebEndpointResponse;
import org.springframework.boot.actuate.endpoint.web.annotation.WebEndpoint;

import io.runtime.orchestrator.invocation.RunningCall;
import io.runtime.orchestrator.outbox.CanonicalOutboxMessage;
import io.runtime.orchestrator.outbox.MessageOperationAudit;
import io.runtime.orchestrator.outbox.MessageOperationAudit.MessageOperation;
import io.runtime.orchestrator.outbox.MessageOperators;
import io.runtime.sdk.capability.PersistenceCapabilityException;

/**
 * Lists the events each subscription parked; replays them one by one or a subscription's at once, and discards them
 * (Kafka design §4.2, D20, D33, §14 K14).
 *
 * <ul>
 *   <li>{@code GET /actuator/events} lists them by subscription, without payloads, and names the subscriptions of which
 *       this host cannot tell now what is parked;</li>
 *   <li>{@code POST /actuator/events/{subscription}/{eventId}} with {@code {"reason": ...}} delivers one again
 *       through the delivery core and releases it once its subscriber committed;</li>
 *   <li>{@code POST /actuator/events/{subscription}} with the same body does that for the subscription's parked events,
 *       the earliest parked first, up to {@value #LIST_LIMIT}, and stops at the first that fails again;</li>
 *   <li>{@code DELETE /actuator/events/{subscription}/{eventId}?reason=...} releases one without delivering it, for
 *       good, also when it cannot be delivered at all.</li>
 * </ul>
 *
 * <p>An action needs an operator whom the management port has authenticated, and is refused (401) without one
 * (standard-link plan §11.1, item 3 of the 22, D399); reading needs none. Each event's replay or discard is recorded in
 * the platform audit before it takes effect, with the operator, the reason and the subscription, and is refused (503)
 * when it cannot be recorded; a replay that then fails is recorded
 * again with its error code. The event id stays the same, so a subscriber that had already committed the event skips it
 * through its inbox (root BRX-RS-MESSAGE-028). The endpoint answers 404 when this host does not run the subscription,
 * as for a plugin it left out, or the subscription has not parked the event, and 409 when the subscriber could not take
 * it again. A discard is first recorded by the subscriber, whose inbox then skips the event when it arrives again, and
 * a discarded command for its sender too, who then reads it as discarded (standard-link plan point 7); when that fails
 * the answer is 409 and the event stays parked. What the subscriber's tables refuse to hold is released without a
 * record: a delivery writes the same record first, so it never reaches the handler. The endpoint is served on the
 * management port, which the host does not publish; a host allows the actions with
 * {@code management.endpoint.events.access=unrestricted}.</p>
 *
 * <p>A replay is one of the host's deliveries: it waits for its place among them, and answers 503 when it got none within
 * {@value #PLACE_WAIT_SECONDS} seconds.</p>
 */
@WebEndpoint(id = "events", defaultAccess = Access.READ_ONLY)
public final class EventsEndpoint {

    /** Parked events listed, or replayed at once, per subscription. */
    static final int LIST_LIMIT = 100;
    /** A subscription could not take the event again. */
    static final int STATUS_CONFLICT = 409;
    /** The platform audit could not record the action. */
    static final int STATUS_UNAVAILABLE = 503;
    /** This host does not run the subscription, or the subscription has not parked the event. */
    static final String NOT_FOUND = "EVENT_NOT_PARKED";
    /** The platform audit could not record the action. */
    static final String AUDIT_UNAVAILABLE = "MESSAGE_AUDIT_UNAVAILABLE";
    /** The reason is missing. */
    static final String BAD_REQUEST = "MESSAGE_OPERATION_INVALID";
    /** The reason is missing. */
    static final int STATUS_BAD_REQUEST = 400;
    /** Nobody asked whom the management port knows as an operator. */
    static final int STATUS_UNAUTHORIZED = 401;
    /** The subscriber could not record the discard: the event stays parked and the operator asks again. */
    static final String DISCARD_UNRECORDED = "MESSAGE_DISCARD_UNRECORDED";
    /** The broker did not give a parked record back now: the event stays parked and the operator asks again. */
    static final String PARKED_UNREADABLE = "EVENT_PARKED_UNREADABLE";
    /** As many deliveries as the host makes at once were under way all the time: the event stays parked. */
    static final String HOST_BUSY = "EVENT_HOST_BUSY";
    /** How long a replay waits for its place among the host's deliveries, each of which ends within its deadline. */
    static final int PLACE_WAIT_SECONDS = 30;

    private static final Logger log = LoggerFactory.getLogger(EventsEndpoint.class);

    private final Supplier<EventSubscriptionTransport> brokers;
    private final Supplier<EventDelivery> deliveries;
    private final Supplier<MessageOperationAudit> audit;

    /**
     * Creates the endpoint.
     *
     * @param brokers supplies the adapter that consumes from the broker; may supply {@code null}
     * @param deliveries supplies the delivery core; may supply {@code null}
     * @param audit supplies the platform audit of these actions; may supply {@code null}, which refuses them
     */
    public EventsEndpoint(
            Supplier<EventSubscriptionTransport> brokers,
            Supplier<EventDelivery> deliveries,
            Supplier<MessageOperationAudit> audit) {
        this.brokers = Objects.requireNonNull(brokers, "brokers must not be null");
        this.deliveries = Objects.requireNonNull(deliveries, "deliveries must not be null");
        this.audit = Objects.requireNonNull(audit, "audit must not be null");
    }

    /**
     * Lists the parked events of each subscription, the earliest parked first.
     *
     * @return parked events by subscription, and the subscriptions of which this host cannot tell now; 503 while it
     *     cannot tell of any
     */
    @ReadOperation
    public WebEndpointResponse<ParkedEvents> parked() {
        EventSubscriptionTransport broker = brokers.get();
        EventDelivery delivery = deliveries.get();
        if (delivery != null && !delivery.ready()) {
            // Before the plugins have started the host does not know its subscriptions, which is not the same as none.
            return new WebEndpointResponse<>(STATUS_UNAVAILABLE);
        }
        List<String> names = delivery == null ? List.of()
            : consumed(delivery).stream().map(ConsumedSubscription::name).sorted().toList();
        if (broker == null || names.isEmpty()) {
            return new WebEndpointResponse<>(new ParkedEvents(Map.of(), List.of()));
        }
        Map<String, List<ParkedEvent>> parked;
        try {
            parked = new TreeMap<>(broker.parked(LIST_LIMIT));
        } catch (RuntimeException notKnown) {
            log.warn("event=event.parked_unreadable code={}", PARKED_UNREADABLE, notKnown);
            return new WebEndpointResponse<>(STATUS_UNAVAILABLE);
        }
        List<String> unread = names.stream().filter(name -> !parked.containsKey(name)).toList();
        parked.values().removeIf(List::isEmpty);
        return new WebEndpointResponse<>(new ParkedEvents(parked, unread));
    }

    /**
     * Delivers the subscription's parked events again, the earliest parked first, and stops at the first that fails.
     *
     * @param subscription the subscription's name, as listed
     * @param reason why
     * @param security who asks: whom the management port authenticated
     * @return each event's outcome; 401 without an operator, 404 when the subscription does not exist, 409 when an
     *     event failed again, 503 while this host cannot tell what is parked or the broker did not give a record back
     */
    @WriteOperation
    public WebEndpointResponse<Batch> replayAll(
            @Selector String subscription, String reason, SecurityContext security) {
        String operator = MessageOperators.of(security);
        if (operator == null) {
            return new WebEndpointResponse<>(new Batch(subscription, List.of()), STATUS_UNAUTHORIZED);
        }
        if (blank(reason)) {
            return new WebEndpointResponse<>(new Batch(subscription, List.of()), STATUS_BAD_REQUEST);
        }
        Optional<Target> target = target(subscription);
        if (target.isEmpty()) {
            return new WebEndpointResponse<>(new Batch(subscription, List.of()), WebEndpointResponse.STATUS_NOT_FOUND);
        }
        List<ParkedEvent> parked;
        try {
            parked = Objects.requireNonNull(target.get().broker().parked(LIST_LIMIT).get(target.get().subscription().name()),
                "what this subscription has parked is not known now");
        } catch (RuntimeException notKnown) {
            log.warn("event=event.parked_unreadable subscription={} code={}", subscription, PARKED_UNREADABLE, notKnown);
            return new WebEndpointResponse<>(new Batch(subscription, List.of()), STATUS_UNAVAILABLE);
        }
        List<Outcome> outcomes = new ArrayList<>();
        int status = WebEndpointResponse.STATUS_OK;
        for (ParkedEvent event : parked) {
            WebEndpointResponse<Outcome> replayed = replay(target.get(), event.eventId(), operator, reason);
            outcomes.add(replayed.getBody());
            if (replayed.getStatus() != WebEndpointResponse.STATUS_OK) {
                status = replayed.getStatus() == WebEndpointResponse.STATUS_NOT_FOUND ? STATUS_CONFLICT
                    : replayed.getStatus();
                break;
            }
        }
        return new WebEndpointResponse<>(new Batch(subscription, List.copyOf(outcomes)), status);
    }

    /**
     * Delivers one parked event of the subscription again.
     *
     * @param subscription the subscription's name, as listed
     * @param eventId the event id, as listed
     * @param reason why
     * @param security who asks: whom the management port authenticated
     * @return the outcome; 404 when the subscription has not parked the event, 409 when it could not take it again,
     *     503 when the broker did not give the record back now
     */
    @WriteOperation
    public WebEndpointResponse<Outcome> replay(
            @Selector String subscription,
            @Selector String eventId,
            String reason,
            SecurityContext security) {
        String operator = MessageOperators.of(security);
        if (operator == null) {
            return unauthenticated(subscription, eventId);
        }
        if (blank(reason)) {
            return invalid(subscription, eventId);
        }
        Optional<Target> target = target(subscription);
        if (target.isEmpty()) {
            return notFound(subscription, eventId);
        }
        return replay(target.get(), eventId, operator, reason);
    }

    /**
     * Releases one parked event of the subscription without delivering it, for good: the subscriber records the
     * discard, so it does not handle the event when it arrives again.
     *
     * @param subscription the subscription's name, as listed
     * @param eventId the event id, as listed
     * @param reason why
     * @param security who asks: whom the management port authenticated
     * @return the outcome; 404 when the subscription has not parked the event, 409 when the subscriber could not record
     *     the discard, 503 while this host cannot tell what is parked or the broker did not give the record back
     */
    @DeleteOperation
    public WebEndpointResponse<Outcome> discard(
            @Selector String subscription,
            @Selector String eventId,
            String reason,
            SecurityContext security) {
        String operator = MessageOperators.of(security);
        if (operator == null) {
            return unauthenticated(subscription, eventId);
        }
        if (blank(reason)) {
            return invalid(subscription, eventId);
        }
        Optional<Target> target = target(subscription);
        Optional<ParkedEvent> parked;
        try {
            parked = target.flatMap(found -> found.broker().parkedEvent(found.subscription(), eventId));
        } catch (RuntimeException notKnown) {
            return notKnown(subscription, eventId, notKnown);
        }
        if (parked.isEmpty()) {
            return notFound(subscription, eventId);
        }
        Optional<MessageOperation> operation = recorded(MessageOperationAudit.DISCARDED, subscription, eventId,
            operator, reason);
        if (operation.isEmpty()) {
            return refused(subscription, eventId);
        }
        Optional<CanonicalOutboxMessage> message;
        try {
            message = target.get().broker().parkedMessage(target.get().subscription(), eventId);
        } catch (RuntimeException unreadable) {
            return unreadable(operation.get(), unreadable);
        }
        // A record that is no message at all can never be handled, so there is nothing to record.
        if (message.isPresent() && !discarded(target.get(), message.get(), parked.get())) {
            return failed(operation.get(), DISCARD_UNRECORDED);
        }
        target.get().broker().release(target.get().subscription(), eventId);
        log.info("event=event.discarded subscription={} event_id={} operator={}", subscription, eventId,
            operation.get().operator());
        return new WebEndpointResponse<>(new Outcome(subscription, eventId, true, null), WebEndpointResponse.STATUS_OK);
    }

    /**
     * Records the discard with the subscriber before the broker lets the event go; false when that fails, and the event
     * stays parked. A delivery writes the same record before it calls the handler, so what the subscriber's tables
     * refuse to hold can never be handled: there is nothing to record, and it must not stay parked for ever.
     */
    private static boolean discarded(Target target, CanonicalOutboxMessage message, ParkedEvent parked) {
        try {
            target.delivery().discarded(target.subscription(), message, parked.errorCode());
            return true;
        } catch (RuntimeException failure) {
            if (Failures.carries(failure, PersistenceCapabilityException.Code.DATA_INTEGRITY_VIOLATION)) {
                log.warn("event=event.discard_not_recordable subscription={} event_id={}",
                    target.subscription().name(), message.eventId(), failure);
                return true;
            }
            log.warn("event=event.discard_unrecorded subscription={} event_id={} code={}", target.subscription().name(),
                message.eventId(), DISCARD_UNRECORDED, failure);
            return false;
        }
    }

    /** The event subscriptions and the consumers of the provided commands (Kafka design §14 K22). */
    static List<ConsumedSubscription> consumed(EventDelivery delivery) {
        List<ConsumedSubscription> consumed = new ArrayList<>();
        for (EventSubscribers.DeclaredSubscriber declared : delivery.subscriptions()) {
            consumed.add(new ConsumedSubscription(declared.pluginId(), declared.subscription().handlerId(),
                declared.subscription().eventType(), ConsumedSubscription.EVENT));
        }
        consumed.addAll(delivery.commandProvisions());
        return consumed;
    }

    private WebEndpointResponse<Outcome> replay(Target target, String eventId, String operator, String reason) {
        String name = target.subscription().name();
        try {
            if (target.broker().parkedEvent(target.subscription(), eventId).isEmpty()) {
                return notFound(name, eventId);
            }
        } catch (RuntimeException notKnown) {
            return notKnown(name, eventId, notKnown);
        }
        Optional<MessageOperation> operation = recorded(MessageOperationAudit.REPLAYED, name, eventId, operator,
            reason);
        if (operation.isEmpty()) {
            return refused(name, eventId);
        }
        Optional<CanonicalOutboxMessage> message;
        try {
            message = target.broker().parkedMessage(target.subscription(), eventId);
        } catch (RuntimeException unreadable) {
            return unreadable(operation.get(), unreadable);
        }
        if (message.isEmpty()) {
            return failed(operation.get(), SubscriptionDelivery.ENVELOPE_INVALID);
        }
        DeliveryPlaces.Place place = place(target);
        if (place == null) {
            log.warn("event=event.replay_failed subscription={} event_id={} code={}", name, eventId, HOST_BUSY);
            return failed(operation.get(), HOST_BUSY, STATUS_UNAVAILABLE);
        }
        try {
            // The place goes to the next delivery also when this one never comes back.
            RunningCall.replaceable(place::giveBack, () -> {
                target.delivery().deliverTo(target.subscription().pluginId(), target.subscription().handlerId(),
                    message.get());
                return null;
            });
        } catch (EventDeliveryException failure) {
            log.warn("event=event.replay_failed subscription={} event_id={} code={}", name, eventId,
                failure.errorCode(), failure);
            return failed(operation.get(), failure.errorCode());
        } finally {
            place.giveBack();
        }
        target.broker().release(target.subscription(), eventId);
        log.info("event=event.replayed subscription={} type={} event_id={} operator={}", name,
            message.get().messageType(), eventId, operation.get().operator());
        return new WebEndpointResponse<>(new Outcome(name, eventId, true, null), WebEndpointResponse.STATUS_OK);
    }

    /** A replay is a delivery like any other, so it waits for its place among them; {@code null} when it got none. */
    private static DeliveryPlaces.Place place(Target target) {
        try {
            return target.delivery().places().await(target.subscription().pluginId(), Duration.ofSeconds(PLACE_WAIT_SECONDS));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    /** Records the action before it takes effect; empty when it cannot be recorded, and the action must not happen. */
    private Optional<MessageOperation> recorded(
            String action, String subscription, String eventId, String operator, String reason) {
        MessageOperation operation = MessageOperation.of(action, eventId, subscription, operator, reason);
        try {
            Objects.requireNonNullElse(audit.get(), MessageOperationAudit.NONE).record(operation);
            return Optional.of(operation);
        } catch (RuntimeException failure) {
            log.warn("event=event.operation_refused action={} subscription={} event_id={} code={}", action,
                subscription, eventId, AUDIT_UNAVAILABLE, failure);
            return Optional.empty();
        }
    }

    /** This host cannot tell whether the event is parked: nothing happened, so nothing is recorded. */
    private WebEndpointResponse<Outcome> notKnown(String subscription, String eventId, RuntimeException failure) {
        log.warn("event=event.parked_unreadable subscription={} event_id={} code={}", subscription, eventId, PARKED_UNREADABLE,
            failure);
        return new WebEndpointResponse<>(new Outcome(subscription, eventId, false, PARKED_UNREADABLE), STATUS_UNAVAILABLE);
    }

    private WebEndpointResponse<Outcome> unreadable(MessageOperation operation, RuntimeException failure) {
        log.warn("event=event.parked_unreadable subscription={} event_id={} code={}", operation.place(), operation.messageId(),
            PARKED_UNREADABLE, failure);
        return failed(operation, PARKED_UNREADABLE, STATUS_UNAVAILABLE);
    }

    private WebEndpointResponse<Outcome> failed(MessageOperation operation, String errorCode) {
        return failed(operation, errorCode, STATUS_CONFLICT);
    }

    private WebEndpointResponse<Outcome> failed(MessageOperation operation, String errorCode, int status) {
        MessageOperationAudit recorder = Objects.requireNonNullElse(audit.get(), MessageOperationAudit.NONE);
        try {
            recorder.record(operation.failed(errorCode));
        } catch (RuntimeException unrecorded) {
            log.warn("event=message.operation_failure_unaudited action={} message_id={} place={} code={}",
                operation.action(), operation.messageId(), operation.place(), errorCode, unrecorded);
        }
        return new WebEndpointResponse<>(new Outcome(operation.place(), operation.messageId(), false, errorCode), status);
    }

    private Optional<Target> target(String subscription) {
        EventSubscriptionTransport broker = brokers.get();
        EventDelivery delivery = deliveries.get();
        if (broker == null || delivery == null) {
            return Optional.empty();
        }
        return consumed(delivery).stream()
            .filter(consumed -> consumed.name().equals(subscription))
            .findFirst()
            .map(consumed -> new Target(broker, delivery, consumed));
    }

    private static WebEndpointResponse<Outcome> notFound(String subscription, String eventId) {
        return new WebEndpointResponse<>(new Outcome(subscription, eventId, false, NOT_FOUND),
            WebEndpointResponse.STATUS_NOT_FOUND);
    }

    private static WebEndpointResponse<Outcome> refused(String subscription, String eventId) {
        return new WebEndpointResponse<>(new Outcome(subscription, eventId, false, AUDIT_UNAVAILABLE),
            STATUS_UNAVAILABLE);
    }

    private static WebEndpointResponse<Outcome> unauthenticated(String subscription, String eventId) {
        return new WebEndpointResponse<>(new Outcome(subscription, eventId, false, MessageOperators.UNAUTHENTICATED),
            STATUS_UNAUTHORIZED);
    }

    private static WebEndpointResponse<Outcome> invalid(String subscription, String eventId) {
        return new WebEndpointResponse<>(new Outcome(subscription, eventId, false, BAD_REQUEST), STATUS_BAD_REQUEST);
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private record Target(EventSubscriptionTransport broker, EventDelivery delivery, ConsumedSubscription subscription) {
    }

    /**
     * Parked events by subscription.
     *
     * @param subscriptions each subscription's parked events; one that has none is left out
     * @param unread the subscriptions of which this host cannot tell now what they have parked
     */
    public record ParkedEvents(Map<String, List<ParkedEvent>> subscriptions, List<String> unread) {
    }

    /**
     * Outcome of an action on one parked event.
     *
     * @param subscription the subscription's name
     * @param eventId the event id
     * @param done whether the event was replayed and released, or discarded
     * @param errorCode why not, or {@code null}
     */
    public record Outcome(String subscription, String eventId, boolean done, String errorCode) {
    }

    /**
     * Outcome of replaying a subscription's parked events.
     *
     * @param subscription the subscription's name
     * @param events each event's outcome, in the order they were replayed
     */
    public record Batch(String subscription, List<Outcome> events) {
    }
}
