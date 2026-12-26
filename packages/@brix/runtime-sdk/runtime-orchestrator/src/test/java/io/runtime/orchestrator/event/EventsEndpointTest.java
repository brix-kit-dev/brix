/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.event;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import static io.runtime.orchestrator.outbox.TestOperators.ALICE;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.mockito.AdditionalAnswers;
import org.mockito.MockMakers;
import org.springframework.boot.actuate.endpoint.SecurityContext;
import org.springframework.boot.actuate.endpoint.web.WebEndpointResponse;

import io.runtime.orchestrator.event.conformance.ConformanceWorld;
import io.runtime.orchestrator.event.conformance.RecordingMessageAudit;
import io.runtime.orchestrator.invocation.RunningCall;
import io.runtime.orchestrator.invocation.RuntimeInvocation;
import io.runtime.orchestrator.invocation.RuntimeInvocations;
import io.runtime.orchestrator.outbox.CanonicalOutboxMessage;
import io.runtime.orchestrator.outbox.MessageOperationAudit;
import io.runtime.orchestrator.outbox.MessageOperationAudit.MessageOperation;
import io.runtime.orchestrator.outbox.MessageOperators;
import io.runtime.orchestrator.outbox.TestOperators;
import io.runtime.sdk.capability.PersistenceCapabilityException;
import io.runtime.sdk.command.CommandStatus;
import io.runtime.sdk.plugin.AccessDecision;
import io.runtime.sdk.plugin.CallerIdentity;
import io.runtime.sdk.plugin.InvocationScope;

class EventsEndpointTest {

    private static final ConsumedSubscription SUBSCRIPTION =
        new ConsumedSubscription(ConformanceWorld.SUBSCRIBER, ConformanceWorld.HANDLER, ConformanceWorld.EVENT,
            ConsumedSubscription.EVENT);
    private static final String NAME = SUBSCRIPTION.name();
    private static final ConsumedSubscription COMMANDS = new ConsumedSubscription(ConformanceWorld.SUBSCRIBER,
        ConformanceWorld.COMMAND_HANDLER, ConformanceWorld.COMMAND, ConsumedSubscription.COMMAND);

    private final ConformanceWorld world = new ConformanceWorld();
    private final ParkingBroker broker = new ParkingBroker();
    private final RecordingMessageAudit audit = new RecordingMessageAudit(
        operation -> assertTrue(broker.parked.containsKey(operation.messageId()) || operation.errorCode() != null,
            "the audit record comes before the action"));
    private final EventsEndpoint endpoint = new EventsEndpoint(() -> broker, world::newDelivery, () -> audit);

    @Test
    void theParkedEventsAreListedBySubscription() {
        broker.park(world.publish("event-1", "member-1", ConformanceWorld.TENANT, 1));

        Map<String, List<ParkedEvent>> listed = endpoint.parked().getBody().subscriptions();

        assertEquals(Set.of(NAME), listed.keySet());
        assertEquals("event-1", listed.get(NAME).get(0).eventId());
    }

    @Test
    void aReplayIsAuditedThenDeliversTheEventWithItsIdAndReleasesIt() {
        broker.park(world.publish("event-1", "member-1", ConformanceWorld.TENANT, 1));

        WebEndpointResponse<EventsEndpoint.Outcome> replay = endpoint.replay(NAME, "event-1", "projection fixed", ALICE);

        assertEquals(200, replay.getStatus());
        assertEquals(new EventsEndpoint.Outcome(NAME, "event-1", true, null), replay.getBody());
        assertEquals(List.of("event-1"), world.handledIds());
        assertTrue(broker.parked.isEmpty());
        assertEquals(List.of(MessageOperation.of(MessageOperationAudit.REPLAYED, "event-1", NAME, "ops-alice",
            "projection fixed")), audit.recorded());
    }

    @Test
    void anEventTheSubscriptionHasNotParkedIsNotFound() {
        assertEquals(404, endpoint.replay(NAME, "event-1", "why", ALICE).getStatus());
        assertEquals(404, endpoint.replay("other.subscription", "event-1", "why", ALICE)
            .getStatus());
        assertEquals(List.of(), audit.recorded());
    }

    @Test
    void anErrorOfTheSubscriberIsAFailedReplayToo() {
        // Point 2b of the 22: it went past the endpoint, so the operator got Spring's answer and the audit no failure.
        world.failNextWith(new InternalError("java.lang.reflect.InvocationTargetException"));
        broker.park(world.publish("event-1", "member-1", ConformanceWorld.TENANT, 1));

        WebEndpointResponse<EventsEndpoint.Outcome> replay = endpoint.replay(NAME, "event-1", "why", ALICE);

        assertEquals(409, replay.getStatus());
        assertEquals(EventDelivery.HANDLER_FAILED, replay.getBody().errorCode());
        assertEquals(EventDelivery.HANDLER_FAILED, audit.recorded().get(1).errorCode());
    }

    @Test
    void aReplayTheSubscriberStillRefusesKeepsTheEventParkedAndIsRecordedAsFailed() {
        world.failing(true);
        broker.park(world.publish("event-1", "member-1", ConformanceWorld.TENANT, 1));

        WebEndpointResponse<EventsEndpoint.Outcome> replay = endpoint.replay(NAME, "event-1", "why", ALICE);

        assertEquals(409, replay.getStatus());
        assertFalse(replay.getBody().done());
        assertEquals(EventDelivery.HANDLER_FAILED, replay.getBody().errorCode());
        assertTrue(broker.parked.containsKey("event-1"));
        assertEquals(2, audit.recorded().size());
        assertNull(audit.recorded().get(0).errorCode());
        assertEquals(EventDelivery.HANDLER_FAILED, audit.recorded().get(1).errorCode());
    }

    @Test
    void aRecordTheBrokerDoesNotGiveBackLeavesTheEventParkedAndIsRecordedAsFailed() {
        broker.park(world.publish("event-1", "member-1", ConformanceWorld.TENANT, 1));
        broker.unreadable = true;

        WebEndpointResponse<EventsEndpoint.Outcome> replay = endpoint.replay(NAME, "event-1", "why", ALICE);

        assertEquals(503, replay.getStatus());
        assertFalse(replay.getBody().done());
        assertEquals(EventsEndpoint.PARKED_UNREADABLE, replay.getBody().errorCode());
        assertTrue(broker.parked.containsKey("event-1"));
        assertEquals(List.of(), world.handledIds());
        assertEquals(EventsEndpoint.PARKED_UNREADABLE, audit.recorded().get(1).errorCode());

        broker.unreadable = false;
        assertEquals(200, endpoint.replay(NAME, "event-1", "again", ALICE).getStatus());
        assertEquals(List.of("event-1"), world.handledIds());
    }

    @Test
    void aBatchReplayStopsAtARecordTheBrokerDoesNotGiveBack() {
        broker.park(world.publish("event-1", "member-1", ConformanceWorld.TENANT, 1));
        broker.park(world.publish("event-2", "member-2", ConformanceWorld.TENANT, 2));
        broker.unreadable = true;

        WebEndpointResponse<EventsEndpoint.Batch> batch = endpoint.replayAll(NAME, "why",
            ALICE);

        assertEquals(503, batch.getStatus());
        assertEquals(1, batch.getBody().events().size());
        assertEquals(Set.of("event-1", "event-2"), broker.parked.keySet());
    }

    @Test
    void aDiscardWhoseRecordTheBrokerDoesNotGiveBackLeavesTheMessageParked() {
        broker.park(world.publish("event-1", "member-1", ConformanceWorld.TENANT, 1));
        broker.park(world.submit("command-1", "order-7", ConformanceWorld.TENANT, null));
        broker.unreadable = true;

        WebEndpointResponse<EventsEndpoint.Outcome> event = endpoint.discard(NAME, "event-1", "superseded by event-2", ALICE);
        WebEndpointResponse<EventsEndpoint.Outcome> command = endpoint.discard(COMMANDS.name(), "command-1",
            "the order was cancelled by hand", ALICE);

        assertEquals(503, event.getStatus());
        assertEquals(EventsEndpoint.PARKED_UNREADABLE, event.getBody().errorCode());
        assertEquals(503, command.getStatus());
        assertEquals(EventsEndpoint.PARKED_UNREADABLE, command.getBody().errorCode());
        assertEquals(Set.of("event-1", "command-1"), broker.parked.keySet(),
            "the subscriber would take the event when it arrives again, and the sender never learn of its command");
    }

    @Test
    void whileTheBrokerCannotTellWhatIsParkedNothingIsAnsweredAsIfNothingWere() {
        broker.park(world.publish("event-1", "member-1", ConformanceWorld.TENANT, 1));
        broker.notKnown = true;

        assertEquals(503, endpoint.parked().getStatus());
        assertNull(endpoint.parked().getBody(), "an empty list would read as nothing parked");
        WebEndpointResponse<EventsEndpoint.Outcome> replay = endpoint.replay(NAME, "event-1", "why", ALICE);
        assertEquals(503, replay.getStatus());
        assertEquals(EventsEndpoint.PARKED_UNREADABLE, replay.getBody().errorCode());
        assertEquals(503, endpoint.discard(NAME, "event-1", "why", ALICE).getStatus());
        assertEquals(503, endpoint.replayAll(NAME, "why", ALICE).getStatus());

        assertTrue(broker.parked.containsKey("event-1"));
        assertEquals(List.of(), audit.recorded(), "nothing happened, so there is nothing to record");
    }

    @Test
    void aHostThatConsumesNothingHasParkedNothing() {
        broker.notKnown = true;
        EventDelivery without = mock(EventDelivery.class, withSettings().mockMaker(MockMakers.INLINE));
        when(without.ready()).thenReturn(true);

        WebEndpointResponse<EventsEndpoint.ParkedEvents> listed =
            new EventsEndpoint(() -> broker, () -> without, () -> audit).parked();

        assertEquals(200, listed.getStatus());
        assertEquals(new EventsEndpoint.ParkedEvents(Map.of(), List.of()), listed.getBody());
    }

    @Test
    void aHostWhosePluginsHaveNotStartedDoesNotKnowWhatIsParked() {
        EventDelivery starting = mock(EventDelivery.class, withSettings().mockMaker(MockMakers.INLINE));

        assertEquals(503, new EventsEndpoint(() -> broker, () -> starting, () -> audit).parked().getStatus());
    }

    @Test
    void aSubscriptionWhoseParkingPlaceCannotBeReadIsNamedAndTheOthersAreListed() {
        broker.park(world.publish("event-1", "member-1", ConformanceWorld.TENANT, 1));
        broker.park(world.submit("command-1", "order-7", ConformanceWorld.TENANT, null));
        broker.unread = COMMANDS;

        EventsEndpoint.ParkedEvents listed = endpoint.parked().getBody();

        assertEquals(Set.of(NAME), listed.subscriptions().keySet());
        assertEquals(List.of(COMMANDS.name()), listed.unread());
        assertEquals(503, endpoint.replayAll(COMMANDS.name(), "why", ALICE).getStatus());
        assertEquals(200, endpoint.replayAll(NAME, "why", ALICE).getStatus());
        assertEquals(List.of("event-1"), world.handledIds());
        broker.unread = null;
        assertEquals(List.of(), endpoint.parked().getBody().unread());
    }

    @Test
    void aReplayWaitsForItsPlaceAmongTheDeliveriesAndAnswersThatTheHostIsBusyWhenItGetsNone() throws Exception {
        broker.park(world.publish("event-1", "member-1", ConformanceWorld.TENANT, 1));
        EventDelivery delivery = world.newDelivery();
        EventsEndpoint busy = new EventsEndpoint(() -> broker, () -> delivery, () -> audit);
        List<DeliveryPlaces.Place> taken = new ArrayList<>();
        for (int place = 0; place < 4; place++) {
            taken.add(delivery.places().await(SUBSCRIPTION.pluginId(), Duration.ofSeconds(30)));
        }

        // The test does not wait as long as the endpoint does.
        Thread.currentThread().interrupt();
        WebEndpointResponse<EventsEndpoint.Outcome> refused = busy.replay(NAME, "event-1", "why",
            ALICE);

        assertTrue(Thread.interrupted());
        assertEquals(503, refused.getStatus());
        assertEquals(EventsEndpoint.HOST_BUSY, refused.getBody().errorCode());
        assertEquals(EventsEndpoint.HOST_BUSY, audit.recorded().get(1).errorCode());
        assertEquals(List.of(), world.handledIds());
        assertTrue(broker.parked.containsKey("event-1"));

        taken.get(0).giveBack();
        assertEquals(200, busy.replay(NAME, "event-1", "again", ALICE).getStatus());
        assertEquals(List.of("event-1"), world.handledIds());
        assertNotNull(delivery.places().await(SUBSCRIPTION.pluginId(), Duration.ofSeconds(30)), "the replay gave it back");
    }

    @Test
    void onceTheHostStopsNoDeliveryStartsWhicheverSubscriptionItIsOfAndAReplayIsToldSoAtOnce() throws Exception {
        broker.park(world.publish("event-1", "member-1", ConformanceWorld.TENANT, 1));
        EventDelivery delivery = world.newDelivery();
        EventsEndpoint stopping = new EventsEndpoint(() -> broker, () -> delivery, () -> audit);

        delivery.stop();

        assertNull(delivery.places().await("another-plugin", Duration.ofSeconds(1)));
        WebEndpointResponse<EventsEndpoint.Outcome> refused = assertTimeoutPreemptively(Duration.ofSeconds(20),
            () -> stopping.replay(NAME, "event-1", "why", ALICE));
        assertEquals(503, refused.getStatus());
        assertEquals(EventsEndpoint.HOST_BUSY, refused.getBody().errorCode());
        assertEquals(List.of(), world.handledIds());
        assertTrue(broker.parked.containsKey("event-1"));
    }

    @Test
    void aReplayThatDoesNotEndGivesItsPlaceToTheNextDelivery() throws Exception {
        broker.park(world.publish("event-1", "member-1", ConformanceWorld.TENANT, 1));
        CountDownLatch end = new CountDownLatch(1);
        RuntimeInvocation call = new RuntimeInvocation(CallerIdentity.service(SUBSCRIPTION.pluginId()),
            RuntimeInvocation.Kind.EVENT, Set.of(), InvocationScope.platform(), AccessDecision.none(), Optional.empty(),
            Instant.now(), () -> false, 0);
        EventDelivery delivery = mock(EventDelivery.class, withSettings().mockMaker(MockMakers.INLINE)
            .defaultAnswer(AdditionalAnswers.delegatesTo(world.newDelivery())));
        doAnswer(message -> RuntimeInvocations.watched(call, SUBSCRIPTION.handlerId(), Duration.ofMillis(100),
            late -> new EventDeliveryException(EventDelivery.HANDLER_TIMED_OUT, "late", late, false),
            () -> RunningCall.handle(() -> {
                boolean over = false;
                while (!over) {
                    try {
                        over = end.await(1, TimeUnit.MINUTES);
                    } catch (InterruptedException ignored) {
                        // It does not end before the test does.
                    }
                }
                throw new EventDeliveryException(EventDelivery.HANDLER_FAILED, "nothing could be committed", null, false);
            }))).when(delivery).deliverTo(any(), any(), any());
        List<DeliveryPlaces.Place> taken = new ArrayList<>();
        for (int place = 0; place < 3; place++) {
            taken.add(delivery.places().await(SUBSCRIPTION.pluginId(), Duration.ofSeconds(30)));
        }
        CompletableFuture<Integer> replay = new CompletableFuture<>();
        Thread operator = new Thread(() -> replay.complete(new EventsEndpoint(() -> broker, () -> delivery, () -> audit)
            .replay(NAME, "event-1", "why", ALICE).getStatus()));
        try {
            operator.start();
            verify(delivery, timeout(30_000)).deliverTo(any(), any(), any());

            assertNotNull(delivery.places().await(SUBSCRIPTION.pluginId(), Duration.ofSeconds(30)));
            assertFalse(replay.isDone());
        } finally {
            end.countDown();
        }
        assertEquals(409, replay.get(30, TimeUnit.SECONDS));
        assertTrue(broker.parked.containsKey("event-1"));
    }

    @Test
    void aRecordThatIsNoEnvelopeCannotBeReplayedButCanBeDiscarded() {
        broker.parked.put("kafka-0@7", null);

        WebEndpointResponse<EventsEndpoint.Outcome> replay = endpoint.replay(NAME, "kafka-0@7", "why",
            ALICE);
        WebEndpointResponse<EventsEndpoint.Outcome> discard = endpoint.discard(NAME, "kafka-0@7", "not an envelope", ALICE);

        assertEquals(409, replay.getStatus());
        assertEquals(SubscriptionDelivery.ENVELOPE_INVALID, replay.getBody().errorCode());
        assertEquals(200, discard.getStatus());
        assertTrue(broker.parked.isEmpty());
        assertEquals(MessageOperationAudit.DISCARDED, audit.recorded().get(2).action());
        assertEquals("not an envelope", audit.recorded().get(2).reason());
    }

    @Test
    void aDiscardReleasesTheEventWithoutDeliveringIt() {
        broker.park(world.publish("event-1", "member-1", ConformanceWorld.TENANT, 1));

        WebEndpointResponse<EventsEndpoint.Outcome> discard = endpoint.discard(NAME, "event-1", "superseded by event-2", ALICE);

        assertEquals(200, discard.getStatus());
        assertTrue(broker.parked.isEmpty());
        assertEquals(List.of(), world.handledIds());
        assertTrue(world.inboxed("event-1"), "the subscriber skips it when it arrives again");
        assertEquals(List.of(MessageOperation.of(MessageOperationAudit.DISCARDED, "event-1", NAME, "ops-alice",
            "superseded by event-2")), audit.recorded());
    }

    @Test
    void aDiscardTheSubscriberCannotRecordLeavesTheEventParked() {
        broker.park(world.publish("event-1", "member-1", ConformanceWorld.TENANT, 1));
        world.subscriberDatabaseDown(true);

        WebEndpointResponse<EventsEndpoint.Outcome> discard = endpoint.discard(NAME, "event-1", "superseded by event-2", ALICE);

        assertEquals(409, discard.getStatus());
        assertEquals(EventsEndpoint.DISCARD_UNRECORDED, discard.getBody().errorCode());
        assertTrue(broker.parked.containsKey("event-1"));
        assertEquals(EventsEndpoint.DISCARD_UNRECORDED, audit.recorded().get(1).errorCode());

        world.subscriberDatabaseDown(false);
        assertEquals(200, endpoint.discard(NAME, "event-1", "again", ALICE).getStatus());
        assertTrue(world.inboxed("event-1"));
        assertTrue(broker.parked.isEmpty());
    }

    @Test
    void aDiscardTheDatabaseRefusesOnlyNowLeavesTheEventParked() {
        // A duplicate key is another host's discard, or a delivery that has just committed; a lock and a timeout are a
        // delivery of the event that is still running and may succeed yet. Letting go without a record would lose that.
        broker.park(world.publish("event-1", "member-1", ConformanceWorld.TENANT, 1));
        for (PersistenceCapabilityException.Code refusal : List.of(
                PersistenceCapabilityException.Code.UNIQUE_CONSTRAINT_VIOLATION,
                PersistenceCapabilityException.Code.LOCK_TIMEOUT,
                PersistenceCapabilityException.Code.TIMEOUT,
                PersistenceCapabilityException.Code.FAILURE)) {
            world.refusingInboxRecords(refusedWith(refusal));

            WebEndpointResponse<EventsEndpoint.Outcome> discard = endpoint.discard(NAME, "event-1", "superseded by event-2", ALICE);

            assertEquals(409, discard.getStatus(), refusal::toString);
            assertTrue(broker.parked.containsKey("event-1"), refusal::toString);
        }
    }

    @Test
    void whatTheInboxCannotHoldIsDiscardedWithoutARecord() {
        // Handling it begins with the same record, so it can never reach the handler: there is nothing to remember, and
        // an operator must be able to clear it.
        broker.park(world.publish("event-1", "member-1", ConformanceWorld.TENANT, 1));
        world.refusingInboxRecords(new IllegalStateException("wrapped",
            refusedWith(PersistenceCapabilityException.Code.DATA_INTEGRITY_VIOLATION)));

        WebEndpointResponse<EventsEndpoint.Outcome> discard = endpoint.discard(NAME, "event-1", "nothing the platform sent", ALICE);

        assertEquals(200, discard.getStatus());
        assertTrue(broker.parked.isEmpty());
        assertFalse(world.inboxed("event-1"));
        assertEquals(1, audit.recorded().size(), "the audit has the discard, and no failure");
    }

    @Test
    void aDiscardThatWasRecordedButNotReleasedIsFinishedByTheNext() {
        broker.park(world.publish("event-1", "member-1", ConformanceWorld.TENANT, 1));
        broker.failReleases = true;
        assertThrows(IllegalStateException.class, () -> endpoint.discard(NAME, "event-1", "superseded by event-2", ALICE));
        assertTrue(broker.parked.containsKey("event-1"));
        broker.failReleases = false;

        assertEquals(200, endpoint.discard(NAME, "event-1", "again", ALICE).getStatus());

        assertTrue(broker.parked.isEmpty());
        assertTrue(world.inboxed("event-1"));
        assertEquals(List.of(), world.handledIds());
    }

    @Test
    void aSubscriptionWithoutAnInboxOnlyReleasesWhatIsDiscarded() {
        // Root BRX-RS-MANIFEST-025: it recognises no event, so one that arrives again is handled.
        ConformanceWorld repeatable = ConformanceWorld.withoutInbox();
        broker.park(repeatable.publish("event-1", "member-1", ConformanceWorld.TENANT, 1));

        WebEndpointResponse<EventsEndpoint.Outcome> discard = new EventsEndpoint(() -> broker, repeatable::newDelivery,
            () -> audit).discard(NAME, "event-1", "superseded by event-2", ALICE);

        assertEquals(200, discard.getStatus());
        assertTrue(broker.parked.isEmpty());
        assertFalse(repeatable.inboxed("event-1"));
    }

    @Test
    void aDiscardedCommandIsRecordedForItsSenderBeforeItIsReleased() {
        // Standard-link plan point 7: on a broker transport the provider parks commands, so the discard says so.
        broker.park(world.submit("command-1", "order-7", ConformanceWorld.TENANT, null));

        WebEndpointResponse<EventsEndpoint.Outcome> discard = endpoint.discard(COMMANDS.name(), "command-1",
            "the order was cancelled by hand", ALICE);

        assertEquals(200, discard.getStatus());
        assertTrue(broker.parked.isEmpty());
        CommandStatus status = world.commandStatus(ConformanceWorld.PUBLISHER, ConformanceWorld.TENANT, "command-1",
            broker);
        assertEquals(CommandStatus.State.DISCARDED, status.state());
        assertEquals("code", status.errorCode(), "why the provider had parked it");
        assertEquals(List.of(), world.handledCommands());
    }

    @Test
    void aCommandDiscardTheProviderCannotRecordLeavesItParked() {
        broker.park(world.submit("command-1", "order-7", ConformanceWorld.TENANT, null));
        world.subscriberDatabaseDown(true);

        WebEndpointResponse<EventsEndpoint.Outcome> discard = endpoint.discard(COMMANDS.name(), "command-1",
            "the order was cancelled by hand", ALICE);

        assertEquals(409, discard.getStatus());
        assertEquals(EventsEndpoint.DISCARD_UNRECORDED, discard.getBody().errorCode());
        assertTrue(broker.parked.containsKey("command-1"));
        assertEquals(List.of(MessageOperationAudit.DISCARDED, MessageOperationAudit.DISCARDED),
            audit.recorded().stream().map(MessageOperation::action).toList());
        assertEquals(EventsEndpoint.DISCARD_UNRECORDED, audit.recorded().get(1).errorCode());
        world.subscriberDatabaseDown(false);
        assertEquals(CommandStatus.State.PARKED, world.commandStatus(ConformanceWorld.PUBLISHER,
            ConformanceWorld.TENANT, "command-1", broker).state());
    }

    @Test
    void aSubscriptionsParkedEventsAreReplayedTheEarliestFirst() {
        broker.park(world.publish("event-1", "member-1", ConformanceWorld.TENANT, 1));
        broker.park(world.publish("event-2", "member-2", ConformanceWorld.TENANT, 2));
        broker.park(world.publish("event-3", "member-1", ConformanceWorld.TENANT, 1));

        WebEndpointResponse<EventsEndpoint.Batch> batch = endpoint.replayAll(NAME, "projection fixed",
            ALICE);

        assertEquals(200, batch.getStatus());
        assertEquals(List.of("event-1", "event-2", "event-3"), world.handledIds());
        assertEquals(3, batch.getBody().events().size());
        assertTrue(broker.parked.isEmpty());
        assertEquals(List.of("event-1", "event-2", "event-3"),
            audit.recorded().stream().map(MessageOperation::messageId).toList());
    }

    @Test
    void aBatchReplayStopsAtTheFirstEventThatFailsAgain() {
        broker.park(world.publish("event-1", "member-1", ConformanceWorld.TENANT, 1));
        broker.park(world.publish("event-2", "member-2", ConformanceWorld.TENANT, 2));
        broker.park(world.publish("event-3", "member-1", ConformanceWorld.TENANT, 1));
        world.failNextOf("event-2", 1);

        WebEndpointResponse<EventsEndpoint.Batch> batch = endpoint.replayAll(NAME, "why",
            ALICE);

        assertEquals(409, batch.getStatus());
        assertEquals(List.of("event-1"), world.handledIds());
        assertEquals(List.of(true, false), batch.getBody().events().stream().map(EventsEndpoint.Outcome::done).toList());
        assertEquals(Set.of("event-2", "event-3"), broker.parked.keySet());
    }

    @Test
    void anActionThePlatformAuditCannotRecordIsRefused() {
        broker.park(world.publish("event-1", "member-1", ConformanceWorld.TENANT, 1));
        audit.refusing(true);

        assertEquals(EventsEndpoint.STATUS_UNAVAILABLE, endpoint.replay(NAME, "event-1", "why",
            ALICE).getStatus());
        assertEquals(EventsEndpoint.STATUS_UNAVAILABLE, endpoint.discard(NAME, "event-1", "why",
            ALICE).getStatus());
        assertEquals(EventsEndpoint.STATUS_UNAVAILABLE, endpoint.replayAll(NAME, "why",
            ALICE).getStatus());
        assertEquals(List.of(), world.handledIds());
        assertTrue(broker.parked.containsKey("event-1"));
    }

    @Test
    void withoutAPlatformAuditEveryActionIsRefused() {
        broker.park(world.publish("event-1", "member-1", ConformanceWorld.TENANT, 1));
        EventsEndpoint unaudited = new EventsEndpoint(() -> broker, world::newDelivery, () -> null);

        assertEquals(EventsEndpoint.STATUS_UNAVAILABLE, unaudited.discard(NAME, "event-1", "why",
            ALICE).getStatus());
        assertTrue(broker.parked.containsKey("event-1"));
    }

    @Test
    void whoeverTheManagementPortDidNotAuthenticateDoesNothing() {
        // Standard-link plan §11.1, item 3 of the 22, D399: the audit named whoever the request said it was.
        broker.park(world.publish("event-1", "member-1", ConformanceWorld.TENANT, 1));

        for (SecurityContext nobody : Arrays.asList(SecurityContext.NONE, null, TestOperators.USER,
                TestOperators.named(" "))) {
            assertEquals(EventsEndpoint.STATUS_UNAUTHORIZED, endpoint.replayAll(NAME, "why", nobody).getStatus());
            for (WebEndpointResponse<EventsEndpoint.Outcome> refused : List.of(
                    endpoint.replay(NAME, "event-1", "why", nobody), endpoint.discard(NAME, "event-1", "why", nobody))) {
                assertEquals(EventsEndpoint.STATUS_UNAUTHORIZED, refused.getStatus());
                assertEquals(MessageOperators.UNAUTHENTICATED, refused.getBody().errorCode());
            }
        }
        assertEquals(List.of(), audit.recorded());
        assertEquals(List.of(), world.handledIds());
        assertTrue(broker.parked.containsKey("event-1"));
    }

    @Test
    void anActionNeedsAReason() {
        broker.park(world.publish("event-1", "member-1", ConformanceWorld.TENANT, 1));

        assertEquals(EventsEndpoint.STATUS_BAD_REQUEST, endpoint.replay(NAME, "event-1", "", ALICE).getStatus());
        assertEquals(EventsEndpoint.STATUS_BAD_REQUEST, endpoint.discard(NAME, "event-1", " ",
            ALICE).getStatus());
        assertEquals(EventsEndpoint.STATUS_BAD_REQUEST, endpoint.replayAll(NAME, null,
            ALICE).getStatus());
        assertEquals(List.of(), audit.recorded());
    }

    /** The failure the platform's persistence adapter makes of what the database refused. */
    private static PersistenceCapabilityException refusedWith(PersistenceCapabilityException.Code code) {
        return new PersistenceCapabilityException(code, Map.of());
    }

    /** A broker whose one subscription holds what the test parks, in order; {@code null} is a record that is no envelope. */
    private static final class ParkingBroker implements EventSubscriptionTransport {

        private final Map<String, CanonicalOutboxMessage> parked = new LinkedHashMap<>();
        private boolean unreadable;
        private boolean notKnown;
        private ConsumedSubscription unread;
        private boolean failReleases;

        void park(CanonicalOutboxMessage message) {
            parked.put(message.eventId(), message);
        }

        @Override
        public boolean ready() {
            return true;
        }

        @Override
        public void prepare(Set<String> eventTypes) {
        }

        @Override
        public Consumption consume(ConsumedSubscription subscription, SubscriptionDelivery delivery) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Map<String, List<ParkedEvent>> parked(int limit) {
            if (notKnown) {
                throw new IllegalStateException("this host has not read what is parked yet");
            }
            Map<String, List<ParkedEvent>> lists = new HashMap<>();
            for (ConsumedSubscription subscription : EventsEndpoint.consumed(new ConformanceWorld().newDelivery())) {
                if (!subscription.equals(unread)) {
                    lists.put(subscription.name(), parked.keySet().stream()
                        .filter(eventId -> subscription.equals(subscriptionOf(eventId)))
                        .limit(limit)
                        .map(eventId -> new ParkedEvent(subscription.name(), eventId, subscription.eventType(),
                            EventDelivery.HANDLER_FAILED, 3, OffsetDateTime.now(), "test", null, null))
                        .toList());
                }
            }
            return lists;
        }

        @Override
        public Optional<ParkedEvent> parkedEvent(ConsumedSubscription subscription, String eventId) {
            if (notKnown) {
                throw new IllegalStateException("this host has not read what is parked yet");
            }
            if (!parked.containsKey(eventId) || !subscription.equals(subscriptionOf(eventId))) {
                return Optional.empty();
            }
            CanonicalOutboxMessage message = parked.get(eventId);
            return Optional.of(new ParkedEvent(subscription.name(), eventId, null, "code", 1, OffsetDateTime.now(), "test",
                message == null ? null : message.producerPluginId(), message == null ? null : message.tenantId()));
        }

        /** Commands park on the provider's command subscription, events and other records on the one subscription. */
        private static ConsumedSubscription subscriptionOf(CanonicalOutboxMessage message) {
            return message != null && "COMMAND".equals(message.messageKind()) ? COMMANDS : SUBSCRIPTION;
        }

        private ConsumedSubscription subscriptionOf(String eventId) {
            return subscriptionOf(parked.get(eventId));
        }

        @Override
        public Optional<CanonicalOutboxMessage> parkedMessage(ConsumedSubscription subscription, String eventId) {
            if (unreadable) {
                throw new IllegalStateException("the broker did not give the record back");
            }
            return Optional.ofNullable(parked.get(eventId));
        }

        @Override
        public void release(ConsumedSubscription subscription, String eventId) {
            if (failReleases) {
                throw new IllegalStateException("the broker did not take the release");
            }
            parked.remove(eventId);
        }
    }
}
