/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.net.ConnectException;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.MDC;


import io.runtime.orchestrator.event.ConsumedSubscription;
import io.runtime.orchestrator.event.EventDeliveryException;
import io.runtime.orchestrator.event.SubscriptionDelivery;
import io.runtime.orchestrator.event.conformance.TestStores;
import io.runtime.orchestrator.invocation.RuntimeInvocation;
import io.runtime.orchestrator.invocation.RuntimeInvocations;
import io.runtime.orchestrator.outbox.CanonicalOutboxMessage;
import io.runtime.orchestrator.persistence.OwnerPersistenceProvider;
import io.runtime.orchestrator.plugin.PluginRuntimeDescriptor;
import io.runtime.orchestrator.plugin.PluginRuntimeManager;
import io.runtime.orchestrator.plugin.TestRanges;
import io.runtime.orchestrator.tracing.DeliveryTraces;
import io.runtime.orchestrator.tracing.MessageTracing;
import io.runtime.sdk.capability.CommandSubmitException;
import io.runtime.sdk.capability.EventPublishException;
import io.runtime.sdk.capability.NotificationException;
import io.runtime.sdk.capability.PersistenceCapability;
import io.runtime.sdk.capability.PersistenceCapabilityException;
import io.runtime.sdk.capability.UnitOfWork;
import io.runtime.sdk.command.CommandStatus;
import io.runtime.sdk.error.BrixException;
import io.runtime.sdk.error.ErrorCategory;
import io.runtime.sdk.error.ErrorCode;
import io.runtime.sdk.error.PolicyAuditException;
import io.runtime.sdk.plugin.CommandHandler;
import io.runtime.sdk.plugin.CommandInvocation;
import io.runtime.sdk.plugin.IdempotencyContext;
import io.runtime.sdk.plugin.TraceContext;
import io.runtime.sdk.query.BrixQueryException;

/**
 * Kafka design §14 K22 (root BRX-RS-MESSAGE-010 to MESSAGE-016): a command reaches its one provider, once per command
 * id and once per business key, from a submitter that declares it; a business failure of its handler rejects it
 * (standard-link plan point 9).
 */
class CommandDeliveryTest {

    private static final Instant NOW = Instant.parse("2026-10-30T00:00:00Z");
    private static final String TRACEPARENT = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";
    private static final String OUTER_TRACEPARENT = "00-11111111111111111111111111111111-2222222222222222-01";

    record Reserve(String sku, int quantity) {
    }

    static final class ReserveHandler implements CommandHandler<Reserve> {
        final List<CommandInvocation<Reserve>> handled = new ArrayList<>();
        RuntimeException failure;
        boolean failsItsStage;
        Runnable whileHandling = () -> { };
        CommandInvocation<Reserve> current;
        int calls;

        @Override
        public CompletionStage<Void> handle(CommandInvocation<Reserve> invocation) {
            calls++;
            current = invocation;
            whileHandling.run();
            if (failure != null) {
                if (failsItsStage) {
                    return CompletableFuture.failedFuture(failure);
                }
                throw failure;
            }
            handled.add(invocation);
            return CompletableFuture.completedFuture(null);
        }
    }

    /** A stable failure of the stock handler (standard-link plan point 9). */
    static final class StockException extends BrixException {

        private static final long serialVersionUID = 1L;

        StockException(ErrorCategory category) {
            this(category, null);
        }

        StockException(ErrorCategory category, Throwable cause) {
            this("stock.out_of_stock", category, cause);
        }

        StockException(String code, ErrorCategory category) {
            this(code, category, null);
        }

        private StockException(String code, ErrorCategory category, Throwable cause) {
            super(new ErrorCode() {
                @Override
                public String wireCode() {
                    return code;
                }

                @Override
                public ErrorCategory category() {
                    return category;
                }
            }, Map.of(), cause);
        }
    }

    private final ReserveHandler handler = new ReserveHandler();
    private final Set<String> inbox = new HashSet<>();
    private final Set<String> keys = new HashSet<>();
    private final Map<String, OwnerCommandIdempotency.Holder> holders = new HashMap<>();
    private final List<CommandRecord> outcomes = new ArrayList<>();
    private final List<String> conflicts = new ArrayList<>();
    private final MutableClock clock = new MutableClock(NOW);
    private final List<Duration> timeouts = new ArrayList<>();
    /** The deadline of the call each unit of work committed in: a notification sent at the commit keeps it. */
    private final List<Optional<Instant>> deadlinesAtCommit = new ArrayList<>();
    /** The trace id on the thread when each unit of work committed: a notification's failure log at the commit has it. */
    private final List<String> traceIdsAtCommit = new ArrayList<>();
    private final List<String> unitsOfWork = new ArrayList<>();
    private RuntimeException reserveFailure;
    /** What the database does before it takes a command's outcome. */
    private Runnable whileRecording = () -> { };
    /** What the next unit of work fails with at its commit, after its work returned, as a constraint the flush breaks. */
    private RuntimeException commitFailure;
    private boolean started = true;
    private String providerVersion = "1.2.0";
    private String accessPolicy = "declared-consumers";
    private CommandDelivery delivery;

    @AfterEach
    void clearTheThread() {
        MDC.clear();
    }

    @BeforeEach
    void setUp() {
        deliverWithin(Duration.ofSeconds(15), clock);
    }

    /** Delivers from now on with this much time for a handler, by this clock. */
    private void deliverWithin(Duration deadline, Clock time) {
        UnitOfWork unitOfWork = mock(UnitOfWork.class);
        when(unitOfWork.required(any())).thenAnswer(call -> {
            unitsOfWork.add("began");
            Set<String> inboxBefore = Set.copyOf(inbox);
            Set<String> keysBefore = Set.copyOf(keys);
            Set<String> holdersBefore = Set.copyOf(holders.keySet());
            int outcomesBefore = outcomes.size();
            try {
                Object result = ((Supplier<?>) call.getArgument(0)).get();
                if (commitFailure != null) {
                    RuntimeException atTheCommit = commitFailure;
                    commitFailure = null;
                    throw atTheCommit;
                }
                unitsOfWork.add("committed");
                return result;
            } catch (RuntimeException | Error failure) {
                // What the unit of work wrote goes with it.
                inbox.retainAll(inboxBefore);
                keys.retainAll(keysBefore);
                holders.keySet().retainAll(holdersBefore);
                outcomes.subList(outcomesBefore, outcomes.size()).clear();
                unitsOfWork.add("rolled back");
                throw failure;
            }
        });
        PersistenceCapability persistence = mock(PersistenceCapability.class);
        when(persistence.unitOfWork()).thenReturn(unitOfWork);
        CommandProviders providers = new TestStores.Providers() {
            @Override
            public boolean ready() {
                return true;
            }

            @Override
            public Optional<PluginRuntimeManager.CommandProvider> providerOf(String commandType) {
                return "ReserveStock".equals(commandType) ? Optional.of(provider()) : Optional.empty();
            }

            @Override
            public List<PluginRuntimeManager.CommandProvider> providers() {
                return List.of(provider());
            }

            @Override
            public Optional<PluginRuntimeDescriptor.ConsumedCommand> consumed(String pluginId, String commandType) {
                return ("app-orders".equals(pluginId) || "app-billing".equals(pluginId))
                    && "ReserveStock".equals(commandType)
                    ? Optional.of(new PluginRuntimeDescriptor.ConsumedCommand(commandType, TestRanges.V1, true))
                    : Optional.empty();
            }
        };
        OwnerPersistenceProvider owners = new OwnerPersistenceProvider() {
            @Override
            public Optional<PersistenceCapability> forOwner(String ownerModuleId) {
                return "app-stock".equals(ownerModuleId) ? Optional.of(persistence) : Optional.empty();
            }

            @Override
            public <T> T readWrite(String ownerModuleId, Duration timeout, Supplier<T> work) {
                timeouts.add(timeout);
                T result = forOwner(ownerModuleId).map(owner -> owner.unitOfWork().required(work)).orElseGet(work);
                deadlinesAtCommit.add(RuntimeInvocations.current().map(RuntimeInvocation::deadline));
                traceIdsAtCommit.add(MDC.get(DeliveryTraces.TRACE_ID));
                return result;
            }
        };
        delivery = new CommandDelivery(providers, owners,
            (TestStores.Inbox) (owner, handlerId,
                message) -> inbox.add(owner + "/" + handlerId + "/" + message.messageId()),
            new TestStores.Commands() {
                @Override
                public boolean reserve(String owner, String handlerId, CanonicalOutboxMessage message, String scope,
                        String key, String fingerprint) {
                    if (reserveFailure != null) {
                        throw reserveFailure;
                    }
                    // The command that takes the key holds it; a command that finds the key taken holds nothing.
                    String taken = owner + "/" + handlerId + "/" + scope + "/" + key;
                    if (!keys.add(taken)) {
                        return false;
                    }
                    holders.put(taken, new OwnerCommandIdempotency.Holder(message.messageId(), fingerprint));
                    return true;
                }

                @Override
                public Optional<OwnerCommandIdempotency.Holder> holder(String owner, String handlerId, String scope,
                        String key) {
                    return Optional.ofNullable(holders.get(owner + "/" + handlerId + "/" + scope + "/" + key));
                }

                @Override
                public void recordOutcome(String owner, String handlerId, CommandRecord outcome) {
                    assertEquals("began", unitsOfWork.get(unitsOfWork.size() - 1),
                        "an outcome is written in the provider's unit of work");
                    whileRecording.run();
                    outcomes.add(outcome);
                }
            },
            time, deadline, MessageTracing.NOOP,
            (owner, handlerId) -> conflicts.add(owner + "/" + handlerId));
    }

    /** Waits until the runtime interrupts this thread, and goes on as if nothing had happened, or ends with it. */
    private static void untilInterrupted(boolean goesOn) {
        try {
            Thread.sleep(Duration.ofSeconds(30).toMillis());
        } catch (InterruptedException told) {
            if (!goesOn) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted", told);
            }
        }
    }

    /** Delivers as the consumer of the provided command does. */
    private void deliver(CanonicalOutboxMessage message) {
        delivery.deliverTo("app-stock", "reserve-stock.v1", message);
    }

    private PluginRuntimeManager.CommandProvider provider() {
        return new PluginRuntimeManager.CommandProvider("app-stock",
            new PluginRuntimeDescriptor.ProvidedCommand("ReserveStock", "reserve-stock.v1", "command-transient-retry",
                "command-standard", "partition-serial", "command-envelope", accessPolicy, "command-key",
                "brix://schemas/app-stock/reserve-stock/" + providerVersion),
            started ? handler : null, Reserve.class);
    }

    @Test
    void aCommandRunsItsProvidersHandlerOnce() {
        deliver(command("c-1", "order-7", "app-orders", "1.0.0"));
        deliver(command("c-1", "order-7", "app-orders", "1.0.0"));

        assertEquals(1, handler.handled.size(), "the redelivered command id is recorded in the inbox");
        CommandInvocation<Reserve> invocation = handler.handled.get(0);
        assertEquals(new Reserve("sku-1", 2), invocation.command().payload());
        assertEquals("order-7", invocation.command().idempotencyKey());
        assertEquals("app-orders", invocation.command().producerPluginId());
        assertEquals(NOW.plusSeconds(15), invocation.deadline());
    }

    @Test
    void theProvidersUnitOfWorkCommitsInsideTheCommandsCall() {
        // Root BRX-RS-ERROR-017 items 1 and 2 (standard-link plan queue item 11): a notification the handler sends
        // goes out at the commit, and still within the delivery's deadline.
        deliver(command("c-1", "order-7", "app-orders", "1.0.0"));

        assertEquals(List.of(Optional.of(NOW.plusSeconds(15))), deadlinesAtCommit);
        assertEquals(Optional.empty(), RuntimeInvocations.current());
    }

    @Test
    void theCommandsTraceIsOnTheThreadUntilItsUnitOfWorkHasCommitted() {
        // Root BRX-RS-ERROR-013, ERROR-017 item 7 (standard-link plan D133): the handler's log lines, and the failure log
        // of a notification sent at the commit, carry the command's trace; the consumer's thread gets its own back.
        List<String> whileHandled = new ArrayList<>();
        handler.whileHandling = () -> whileHandled.addAll(Arrays.asList(MDC.get("traceparent"), MDC.get("traceId"),
            RuntimeInvocations.current().flatMap(RuntimeInvocation::trace).map(TraceContext::tracestate)
                .orElse(null)));
        MDC.put("traceId", "the-consumer-thread");

        deliver(command("c-1", "order-7", "app-orders", "1.0.0").withTraceContext(TRACEPARENT, "vendor=1"));

        assertEquals(List.of(TRACEPARENT, "4bf92f3577b34da6a3ce929d0e0e4736", "vendor=1"), whileHandled,
            "in the logging context, and in the call the handler's own messages take it from");
        assertEquals(List.of("4bf92f3577b34da6a3ce929d0e0e4736"), traceIdsAtCommit);
        assertEquals("the-consumer-thread", MDC.get("traceId"));
        assertNull(MDC.get("traceparent"));
    }

    @Test
    void aCommandWhoseHandlerFailedLeavesTheThreadAsItWas() {
        handler.failure = new IllegalStateException("stock service down");
        MDC.put("traceparent", OUTER_TRACEPARENT);

        assertThrows(EventDeliveryException.class, () -> deliver(
            command("c-1", "order-7", "app-orders", "1.0.0").withTraceContext(TRACEPARENT, null)));

        assertEquals(OUTER_TRACEPARENT, MDC.get("traceparent"));
        assertNull(MDC.get("traceId"));
    }

    @Test
    void aCommandWithoutAWellFormedTraceBeginsANewOneThatTheThreadCarries() {
        // Root BRX-RS-ERROR-013, OTEL-002: a message without a trace context, or with one that is not well formed,
        // starts a new trace.
        List<String> whileHandled = new ArrayList<>();
        handler.whileHandling = () -> whileHandled.add(MDC.get("traceparent"));

        deliver(command("c-1", "order-7", "app-orders", "1.0.0"));
        deliver(command("c-2", "order-8", "app-orders", "1.0.0").withTraceContext("not-a-traceparent", null));

        assertEquals(2, handler.handled.size());
        for (int i = 0; i < handler.handled.size(); i++) {
            String traceparent = handler.handled.get(i).trace().traceparent();
            assertTrue(DeliveryTraces.wellFormed(traceparent), traceparent);
            assertEquals(traceparent, handler.handled.get(i).command().traceparent());
            assertEquals(traceparent, whileHandled.get(i));
        }
    }

    @Test
    void aSecondCommandWithAKeyAlreadyTakenDoesNotRunAgain() {
        // Root BRX-RS-MESSAGE-014: a repeated submission produces no second side effect.
        deliver(command("c-1", "order-7", "app-orders", "1.0.0"));
        deliver(command("c-2", "order-7", "app-orders", "1.0.0"));

        assertEquals(1, handler.handled.size());
        assertTrue(inbox.contains("app-stock/reserve-stock.v1/c-2"), "the second command is still acknowledged");
        // Standard-link plan point 7: its sender reads it as a duplicate of the command holding the key.
        assertEquals(List.of(new CommandRecord("c-2", CommandStatus.State.DUPLICATE, "app-orders|platform|ReserveStock",
            "order-7", null, null, "c-1", OffsetDateTime.ofInstant(NOW, ZoneOffset.UTC))), outcomes);
    }

    @Test
    void aSecondCommandWithTheKeyAndOtherContentIsAConflictItsHandlerNeverSees() {
        // Standard-link plan point 8: the same key with another payload is not a duplicate. It is recorded for its
        // sender, counted, and acknowledged, so it is neither retried nor parked.
        deliver(command("c-1", "order-7", "app-orders", "1.0.0"));
        deliver(command("c-2", "order-7", "app-orders", "1.0.0", null, null, new Reserve("sku-1", 3)));

        assertEquals(1, handler.handled.size());
        assertEquals(List.of(new CommandRecord("c-2", CommandStatus.State.CONFLICT, "app-orders|platform|ReserveStock",
            "order-7", null, CommandStatus.IDEMPOTENCY_CONFLICT, "c-1", OffsetDateTime.ofInstant(NOW, ZoneOffset.UTC))),
            outcomes);
        assertEquals(List.of("app-stock/reserve-stock.v1"), conflicts);
        assertTrue(inbox.contains("app-stock/reserve-stock.v1/c-2"), "acknowledged: never delivered again");
    }

    @Test
    void theSameContentWrittenAnotherWayIsADuplicate() {
        deliver(command("c-1", "order-7", "app-orders", "1.0.0"));
        String reordered = "{\"idempotencyKey\": \"order-7\", \"payload\": {\"quantity\": 2, \"sku\": \"sku-1\"},"
            + " \"idempotencyScope\": \"ReserveStock\"}";
        CanonicalOutboxMessage first = command("c-2", "order-7", "app-orders", "1.0.0");
        deliver(new CanonicalOutboxMessage(first.messageId(), first.eventId(), first.messageKind(),
            first.messageType(), first.schemaVersion(), first.reliability(), first.producerPluginId(), first.scope(),
            first.tenantId(), first.partitionKey(), first.occurredAt(), first.correlationId(), first.causationId(),
            first.traceparent(), first.tracestate(), reordered, first.attemptCount()));

        assertEquals(CommandStatus.State.DUPLICATE, outcomes.get(0).state());
        assertTrue(conflicts.isEmpty());
    }

    @Test
    void aKeyWhoseHolderCannotBeFoundIsTriedAgainNotRecordedAsADuplicate() {
        // Root BRX-RS-MESSAGE-014 items 2 and 3, convergence list point 45n-3: a duplicate names the command that holds
        // the key, and the holder's fingerprint tells it from a conflict. A key whose holder the store cannot find is
        // recorded as neither: the delivery rolls back and is tried again.
        deliver(command("c-1", "order-7", "app-orders", "1.0.0"));
        String key = "app-stock/reserve-stock.v1/app-orders|platform|ReserveStock/order-7";
        OwnerCommandIdempotency.Holder holder = holders.remove(key);
        unitsOfWork.clear();

        EventDeliveryException failed = assertThrows(EventDeliveryException.class,
            () -> deliver(command("c-2", "order-7", "app-orders", "1.0.0")));

        assertEquals(CommandDelivery.HANDLER_FAILED, failed.errorCode());
        assertFalse(failed.permanent());
        assertEquals(List.of("began", "rolled back"), unitsOfWork);
        assertFalse(inbox.contains("app-stock/reserve-stock.v1/c-2"), "not acknowledged: delivered again");
        assertTrue(outcomes.isEmpty());

        // Delivered again once the store finds the holder: a duplicate of it.
        holders.put(key, holder);
        deliver(command("c-2", "order-7", "app-orders", "1.0.0"));

        assertEquals(1, handler.handled.size(), "only the command that took the key ran");
        assertEquals(List.of(new CommandRecord("c-2", CommandStatus.State.DUPLICATE, "app-orders|platform|ReserveStock",
            "order-7", null, null, "c-1", OffsetDateTime.ofInstant(NOW, ZoneOffset.UTC))), outcomes);
        assertTrue(conflicts.isEmpty());
    }

    @Test
    void aCommandAnOperatorDiscardedIsRecordedForItsSenderInTheProvidersUnitOfWork() {
        // Standard-link plan point 7: a command the provider parked on a broker, then an operator discarded.
        delivery.discarded("app-stock", "reserve-stock.v1", command("c-3", "order-9", "app-orders", "1.0.0", 42L,
            null), "COMMAND_HANDLER_FAILED");

        assertEquals(List.of(new CommandRecord("c-3", CommandStatus.State.DISCARDED, "app-orders|42|ReserveStock",
            "order-9", 42L, "COMMAND_HANDLER_FAILED", null, OffsetDateTime.ofInstant(NOW, ZoneOffset.UTC))), outcomes);
        assertEquals(Set.of("app-stock/reserve-stock.v1/c-3"), inbox, "with the record that keeps it from running");
        assertEquals(List.of("began", "committed"), unitsOfWork);
        assertEquals(List.of(Duration.ofSeconds(15)), timeouts);
        assertTrue(handler.handled.isEmpty());
    }

    @Test
    void aDiscardedCommandDeliveredAgainDoesNotRunAndTheNextCommandWithItsKeyDoes() {
        delivery.discarded("app-stock", "reserve-stock.v1", command("c-1", "order-7", "app-orders", "1.0.0"),
            "COMMAND_HANDLER_FAILED");

        deliver(command("c-1", "order-7", "app-orders", "1.0.0"));
        deliver(command("c-2", "order-7", "app-orders", "1.0.0"));

        assertEquals(List.of("c-2"), handler.handled.stream().map(invocation -> invocation.command().commandId())
            .toList());
        assertEquals(List.of(CommandStatus.State.DISCARDED), outcomes.stream().map(CommandRecord::state).toList());
    }

    @Test
    void aDiscardedCommandThatHadRunAfterAllKeepsItsOutcome() {
        // A subscription that lost its position reads its topic again, so a command can run while it is still parked.
        deliver(command("c-1", "order-7", "app-orders", "1.0.0"));

        delivery.discarded("app-stock", "reserve-stock.v1", command("c-1", "order-7", "app-orders", "1.0.0"),
            "COMMAND_HANDLER_FAILED");

        assertTrue(outcomes.isEmpty(), "its sender reads that it succeeded");
    }

    @Test
    void aDiscardedCommandWithoutAKeyIsNotRecorded() {
        CanonicalOutboxMessage keyless = new CanonicalOutboxMessage("c-4", "c-4", "COMMAND", "ReserveStock", "1.0.0",
            "STANDARD", "app-orders", "PLATFORM", null, "c-4", OffsetDateTime.ofInstant(NOW, ZoneOffset.UTC), "c-4",
            null, null, null, "not json", 1);

        delivery.discarded("app-stock", "reserve-stock.v1", keyless, CommandDelivery.PAYLOAD_INVALID);

        assertTrue(outcomes.isEmpty());
        assertTrue(unitsOfWork.isEmpty());
    }

    @Test
    void aCommandFromAPluginThatDoesNotDeclareItIsParked() {
        EventDeliveryException refused = assertThrows(EventDeliveryException.class,
            () -> deliver(command("c-1", "order-7", "app-intruder", "1.0.0")));

        assertEquals(CommandDelivery.CONSUMER_UNDECLARED, refused.errorCode());
        assertTrue(refused.permanent());
        assertEquals(List.of(), handler.handled);
    }

    @Test
    void aCommandWithoutAValueItsHandlersTypeNeedsIsParkedAtOnce() {
        // Item 16 of the 22 (D412): its quantity read as 0, which nobody had sent.
        EventDeliveryException refused = assertThrows(EventDeliveryException.class,
            () -> deliver(command("c-1", "order-7", "app-orders", "1.0.0", null, null, Map.of("sku", "sku-1"))));

        assertEquals(CommandDelivery.PAYLOAD_INVALID, refused.errorCode());
        assertTrue(refused.permanent());
        assertEquals(0, handler.calls);
        assertTrue(unitsOfWork.isEmpty(), "nothing is recorded, so a replay handles it once the handler is mended");
    }

    /** The provider takes the releases of its own major: no other major, no prerelease, no text that is no version. */
    @ParameterizedTest
    @ValueSource(strings = {"2.0.0", "1.1.0-rc.1", "1.0", "latest"})
    void aCommandOfAVersionItsProviderDoesNotTakeIsParked(String version) {
        EventDeliveryException refused = assertThrows(EventDeliveryException.class,
            () -> deliver(command("c-1", "order-7", "app-orders", version)));

        assertEquals(CommandDelivery.SCHEMA_UNSUPPORTED, refused.errorCode());
        assertTrue(refused.permanent());
    }

    @Test
    void aCommandWaitsForItsProviderToStart() {
        started = false;

        EventDeliveryException waiting = assertThrows(EventDeliveryException.class,
            () -> deliver(command("c-1", "order-7", "app-orders", "1.0.0")));

        assertEquals(CommandDelivery.PROVIDER_NOT_READY, waiting.errorCode());
        assertFalse(waiting.permanent());
    }

    @Test
    void aProviderWhoseDatabaseCannotBeReachedIsWaitedForAndNothingIsRecorded() {
        handler.failure = new PersistenceCapabilityException(PersistenceCapabilityException.Code.UNAVAILABLE,
            Map.of("owner", "app-stock"));

        EventDeliveryException waiting = assertThrows(EventDeliveryException.class,
            () -> deliver(command("c-1", "order-7", "app-orders", "1.0.0")));

        assertEquals(SubscriptionDelivery.OWNER_UNAVAILABLE, waiting.errorCode());
        assertFalse(waiting.permanent());
        assertTrue(outcomes.isEmpty(), "it is no answer for the sender");
    }

    @Test
    void aServiceTheHandlerCallsBeingDownIsAFailedHandler() {
        handler.failure = new IllegalStateException("the warehouse", new ConnectException("Connection refused"));

        EventDeliveryException failed = assertThrows(EventDeliveryException.class,
            () -> deliver(command("c-1", "order-7", "app-orders", "1.0.0")));

        assertEquals(CommandDelivery.HANDLER_FAILED, failed.errorCode());
    }

    @Test
    void anErrorOfTheHandlerIsAFailedHandlerAndRunningOutOfMemoryIsNot() {
        // Point 2b of the 22: an operator who replays the command gets the failure too, and not Spring's answer.
        handler.whileHandling = () -> {
            throw new InternalError("java.lang.reflect.InvocationTargetException");
        };

        EventDeliveryException failed = assertThrows(EventDeliveryException.class,
            () -> deliver(command("c-1", "order-7", "app-orders", "1.0.0")));

        assertEquals(CommandDelivery.HANDLER_FAILED, failed.errorCode());
        handler.whileHandling = () -> {
            throw new OutOfMemoryError("Java heap space");
        };
        assertThrows(OutOfMemoryError.class, () -> deliver(command("c-1", "order-7", "app-orders", "1.0.0")));
        assertEquals(List.of("began", "rolled back", "began", "rolled back"), unitsOfWork);
    }

    @Test
    void aFailedHandlerIsRetried() {
        handler.failure = new IllegalStateException("stock service down");

        EventDeliveryException failed = assertThrows(EventDeliveryException.class,
            () -> deliver(command("c-1", "order-7", "app-orders", "1.0.0")));

        assertEquals(CommandDelivery.HANDLER_FAILED, failed.errorCode());
        assertFalse(failed.permanent());
    }

    @ParameterizedTest
    @EnumSource(value = ErrorCategory.class, names = {"INVALID", "DENIED", "NOT_FOUND", "CONFLICT"})
    void aHandlerThatRejectsTheCommandRollsBackAndTheRejectionIsRecordedInAUnitOfWorkOfItsOwn(ErrorCategory category) {
        // Standard-link plan point 9 (idempotency design §4.4, D65): the delivery commits the record, so the command is
        // neither retried nor parked; the key the first unit of work took rolled back with it.
        handler.failure = new StockException(category);

        deliver(command("c-1", "order-7", "app-orders", "1.0.0", 42L, null));

        assertEquals(List.of("began", "rolled back", "began", "committed"), unitsOfWork);
        assertEquals(List.of(Duration.ofSeconds(15), Duration.ofSeconds(15)), timeouts,
            "each lasts no longer than the time left before the deadline");
        assertEquals(List.of(new CommandRecord("c-1", CommandStatus.State.REJECTED, "app-orders|42|ReserveStock",
            "order-7", 42L, "stock.out_of_stock", null, OffsetDateTime.ofInstant(NOW, ZoneOffset.UTC))), outcomes);
        assertEquals(Set.of("app-stock/reserve-stock.v1/c-1"), inbox);
        assertTrue(keys.isEmpty(), "a rejected command holds no key");
    }

    @Test
    void aRejectedCommandDeliveredAgainDoesNotRunAndTheNextCommandWithItsKeyDoes() {
        handler.failure = new StockException(ErrorCategory.NOT_FOUND);
        deliver(command("c-1", "order-7", "app-orders", "1.0.0"));

        deliver(command("c-1", "order-7", "app-orders", "1.0.0"));

        assertEquals(1, handler.calls, "the inbox recorded the rejected command");
        assertEquals(1, outcomes.size());

        handler.failure = null;
        deliver(command("c-2", "order-7", "app-orders", "1.0.0"));

        assertEquals(List.of("c-2"), handler.handled.stream().map(invocation -> invocation.command().commandId())
            .toList(), "the key was free");
        assertEquals(Set.of("app-stock/reserve-stock.v1/app-orders|platform|ReserveStock/order-7"), keys);
    }

    @Test
    void aStageTheHandlerFailsWithARejectionRejectsTheCommand() {
        handler.failure = new StockException(ErrorCategory.INVALID);
        handler.failsItsStage = true;

        deliver(command("c-1", "order-7", "app-orders", "1.0.0"));

        assertEquals(CommandStatus.State.REJECTED, outcomes.get(0).state());
        assertEquals("stock.out_of_stock", outcomes.get(0).errorCode());
    }

    @ParameterizedTest
    @EnumSource(value = ErrorCategory.class, names = {"INVALID", "DENIED", "NOT_FOUND", "CONFLICT"},
        mode = EnumSource.Mode.EXCLUDE)
    void aStableFailureOfAnotherCategoryIsRetried(ErrorCategory category) {
        // Every category but the four that reject, ABORTED among them: a category added later is retried here unless
        // it is made a rejection on purpose (standard-link plan queue item 35, D221).
        handler.failure = new StockException(category);

        EventDeliveryException failed = assertThrows(EventDeliveryException.class,
            () -> deliver(command("c-1", "order-7", "app-orders", "1.0.0")));

        assertEquals(CommandDelivery.HANDLER_FAILED, failed.errorCode());
        assertFalse(failed.permanent());
        assertEquals(List.of("began", "rolled back"), unitsOfWork);
        assertTrue(outcomes.isEmpty());
        assertTrue(inbox.isEmpty());
    }

    @ParameterizedTest
    @EnumSource(value = PersistenceCapabilityException.Code.class,
        names = {"UNIQUE_CONSTRAINT_VIOLATION", "ENTITY_NOT_FOUND"})
    void aDuplicateOrAMissingEntityTheHandlerRunsIntoRejectsTheCommand(PersistenceCapabilityException.Code code) {
        // Standard-link plan queue item 35, D220, D223: the two persistence codes of a business category (CONFLICT,
        // NOT_FOUND), raised while the handler runs, for instance by saveAndFlush, reject the command with their code.
        handler.failure = new PersistenceCapabilityException(code, Map.of("owner", "app-stock"));

        deliver(command("c-1", "order-7", "app-orders", "1.0.0", 42L, null));

        assertEquals(List.of("began", "rolled back", "began", "committed"), unitsOfWork);
        assertEquals(List.of(new CommandRecord("c-1", CommandStatus.State.REJECTED, "app-orders|42|ReserveStock",
            "order-7", 42L, code.wireCode(), null, OffsetDateTime.ofInstant(NOW, ZoneOffset.UTC))), outcomes);
        assertTrue(keys.isEmpty(), "a rejected command holds no key");
    }

    @ParameterizedTest
    @EnumSource(value = PersistenceCapabilityException.Code.class,
        names = {"UNIQUE_CONSTRAINT_VIOLATION", "ENTITY_NOT_FOUND", "UNAVAILABLE"}, mode = EnumSource.Mode.EXCLUDE)
    void anyOtherPersistenceFailureTheHandlerRunsIntoIsRetried(PersistenceCapabilityException.Code code) {
        // A concurrent change (ABORTED), a timeout, a constraint the platform cannot lay on the sender and the defects
        // are tried again and parked in the end (queue item 35, D221, D222); a database out of reach is waited for.
        handler.failure = new PersistenceCapabilityException(code, Map.of("owner", "app-stock"));

        EventDeliveryException failed = assertThrows(EventDeliveryException.class,
            () -> deliver(command("c-1", "order-7", "app-orders", "1.0.0")));

        assertEquals(CommandDelivery.HANDLER_FAILED, failed.errorCode());
        assertFalse(failed.permanent());
        assertEquals(List.of("began", "rolled back"), unitsOfWork);
        assertTrue(outcomes.isEmpty());
        assertTrue(inbox.isEmpty());
    }

    @ParameterizedTest
    @EnumSource(value = PersistenceCapabilityException.Code.class,
        names = {"UNIQUE_CONSTRAINT_VIOLATION", "ENTITY_NOT_FOUND"})
    void anErrorTheHandlerMakesOfADuplicateOrAMissingEntityRejectsTheCommand(PersistenceCapabilityException.Code code) {
        // Standard-link plan §11.1, item 17 of the 22, D413: the handler may make an error of its own of a persistence
        // failure and keep that as the cause. The sender reads the handler's code. Behind the persistence failure is
        // how the database said it.
        handler.failure = new StockException(ErrorCategory.CONFLICT, new PersistenceCapabilityException(code,
            Map.of("owner", "app-stock"), new SQLException("duplicate key", "23505")));

        deliver(command("c-1", "order-7", "app-orders", "1.0.0"));

        assertEquals(CommandStatus.State.REJECTED, outcomes.get(0).state());
        assertEquals("stock.out_of_stock", outcomes.get(0).errorCode());
    }

    @ParameterizedTest
    @EnumSource(value = PersistenceCapabilityException.Code.class,
        names = {"UNIQUE_CONSTRAINT_VIOLATION", "ENTITY_NOT_FOUND"}, mode = EnumSource.Mode.EXCLUDE)
    void anErrorTheHandlerMakesOfAnyOtherPersistenceFailureIsNoAnswer(PersistenceCapabilityException.Code code) {
        // D413: a database out of reach, a lost race for a row, a deadlock, a statement out of time or a defect says
        // nothing of the command. A handler that calls each a conflict would end commands that succeed when tried again.
        PersistenceCapabilityException database = new PersistenceCapabilityException(code, Map.of("owner", "app-stock"));
        for (Throwable cause : List.of(database, new CommandSubmitException(
                CommandSubmitException.Code.OUTBOX_APPEND_FAILED, Map.of("commandType", "stock.hold"), database))) {
            handler.failure = new StockException(ErrorCategory.CONFLICT, cause);

            EventDeliveryException failed = assertThrows(EventDeliveryException.class,
                () -> deliver(command("c-1", "order-7", "app-orders", "1.0.0")));

            assertEquals(code == PersistenceCapabilityException.Code.UNAVAILABLE
                ? SubscriptionDelivery.OWNER_UNAVAILABLE : CommandDelivery.HANDLER_FAILED, failed.errorCode());
            assertTrue(outcomes.isEmpty());
            assertTrue(inbox.isEmpty());
        }
    }

    static Stream<BrixException> deniedAccess() {
        return Stream.of(
            new CommandSubmitException(CommandSubmitException.Code.ACCESS_DENIED,
                Map.of("commandType", "app-billing.open-invoice", "sender", "app-stock", "reason", "permission"), null),
            new BrixQueryException(BrixQueryException.Code.ACCESS_DENIED,
                Map.of("query", "app-billing.invoice-summary", "reason", "permission"), null));
    }

    @ParameterizedTest
    @MethodSource("deniedAccess")
    void anAccessDeniedTheHandlerRunsIntoRejectsTheCommand(BrixException denial) {
        // Standard-link plan queue item 38, D228: the user the command acts for may not send the command or run the
        // query its handler needs (DENIED). Raised while the handler runs, it rejects the command with its code, as a
        // duplicate does (D223); before, it was tried again and parked in the end.
        handler.failure = denial;

        deliver(command("c-1", "order-7", "app-orders", "1.0.0", 42L, null));

        assertEquals(List.of("began", "rolled back", "began", "committed"), unitsOfWork);
        assertEquals(List.of(new CommandRecord("c-1", CommandStatus.State.REJECTED, "app-orders|42|ReserveStock",
            "order-7", 42L, denial.errorCode().wireCode(), null, OffsetDateTime.ofInstant(NOW, ZoneOffset.UTC))),
            outcomes);
        assertTrue(keys.isEmpty(), "a rejected command holds no key");

        // An error that the handler makes of it rejects too, with the handler's code (item 17 of the 22, D413).
        handler.failure = new StockException(ErrorCategory.CONFLICT, denial);
        deliver(command("c-2", "order-8", "app-orders", "1.0.0", 42L, null));
        assertEquals("stock.out_of_stock", outcomes.get(1).errorCode());
    }

    static Stream<BrixException> otherCommandQueryEventNotificationAndAuditFailures() {
        Stream<BrixException> commands = EnumSet.complementOf(EnumSet.of(CommandSubmitException.Code.ACCESS_DENIED))
            .stream().<BrixException>map(code -> new CommandSubmitException(code,
                Map.of("commandType", "app-billing.open-invoice"), null));
        Stream<BrixException> queries = EnumSet.complementOf(EnumSet.of(BrixQueryException.Code.ACCESS_DENIED))
            .stream().<BrixException>map(code -> new BrixQueryException(code,
                Map.of("query", "app-billing.invoice-summary"), null));
        Stream<BrixException> events = Arrays.stream(EventPublishException.Code.values())
            .<BrixException>map(code -> new EventPublishException(code, Map.of("eventType", "StockReserved"), null));
        Stream<BrixException> notifications = Arrays.stream(NotificationException.Code.values())
            .<BrixException>map(code -> new NotificationException(code, Map.of("templateKey", "stock.reserved")));
        Stream<BrixException> audit = Stream.of(
            new PolicyAuditException(Map.of("policy", "tenant-reference", "reason", "failure")));
        return Stream.of(commands, queries, events, notifications, audit).flatMap(failures -> failures);
    }

    @ParameterizedTest
    @MethodSource("otherCommandQueryEventNotificationAndAuditFailures")
    void anyOtherCommandQueryEventNotificationOrAuditFailureTheHandlerRunsIntoIsRetried(BrixException failure) {
        // Queue item 38, D225-D227: an owner or a provider that is not there now, a message the channel did not take,
        // a passed deadline and the defects are tried again and parked in the end; of these codes only DENIED rejects.
        // Queue item 37, D241: so is an event the bus refuses, the handler's own defect.
        handler.failure = failure;

        EventDeliveryException failed = assertThrows(EventDeliveryException.class,
            () -> deliver(command("c-1", "order-7", "app-orders", "1.0.0")));

        assertEquals(CommandDelivery.HANDLER_FAILED, failed.errorCode(), failure.errorCode().wireCode());
        assertFalse(failed.permanent());
        assertEquals(List.of("began", "rolled back"), unitsOfWork);
        assertTrue(outcomes.isEmpty());
        assertTrue(inbox.isEmpty());
    }

    @Test
    void aDuplicateTheCommitRunsIntoIsRetried() {
        // Queue item 35, D223: the handler returned and the database refused its write at the commit. Only what the
        // handler raised itself rejects its command (D65), so this is tried again, and parked in the end; a handler
        // that flushes or checks first rejects it.
        commitFailure = new PersistenceCapabilityException(PersistenceCapabilityException.Code.UNIQUE_CONSTRAINT_VIOLATION,
            Map.of("owner", "app-stock"));

        EventDeliveryException failed = assertThrows(EventDeliveryException.class,
            () -> deliver(command("c-1", "order-7", "app-orders", "1.0.0")));

        assertEquals(CommandDelivery.HANDLER_FAILED, failed.errorCode());
        assertFalse(failed.permanent());
        assertEquals(1, handler.calls);
        assertEquals(List.of("began", "rolled back"), unitsOfWork);
        assertTrue(outcomes.isEmpty());
        assertTrue(inbox.isEmpty());
        assertTrue(keys.isEmpty(), "the key rolled back with the work");
    }

    @Test
    void aBusinessFailureWithoutACodeIsRetried() {
        // A rejection is recorded with its code; without one there is nothing to tell the sender.
        handler.failure = new StockException(" ", ErrorCategory.NOT_FOUND);

        EventDeliveryException failed = assertThrows(EventDeliveryException.class,
            () -> deliver(command("c-1", "order-7", "app-orders", "1.0.0")));

        assertFalse(failed.permanent());
        assertTrue(outcomes.isEmpty());
    }

    @Test
    void onlyTheHandlerRejectsACommand() {
        // A failure while the runtime takes the key is tried again, whatever its category.
        reserveFailure = new StockException(ErrorCategory.CONFLICT);

        EventDeliveryException failed = assertThrows(EventDeliveryException.class,
            () -> deliver(command("c-1", "order-7", "app-orders", "1.0.0")));

        assertEquals(CommandDelivery.HANDLER_FAILED, failed.errorCode());
        assertFalse(failed.permanent());
        assertEquals(0, handler.calls);
        assertTrue(outcomes.isEmpty());
    }

    @Test
    void aRejectionThatComesAfterTheDeadlineIsNotRecordedAndTheCommandIsTriedAgain() {
        // Standard-link plan point 3: nothing of a delivery commits after its deadline, a rejection's record neither.
        // The command is delivered again, and the handler decides again.
        handler.whileHandling = () -> clock.advance(Duration.ofSeconds(16));
        handler.failure = new StockException(ErrorCategory.NOT_FOUND);

        EventDeliveryException failed = assertThrows(EventDeliveryException.class,
            () -> deliver(command("c-1", "order-7", "app-orders", "1.0.0")));

        assertEquals(CommandDelivery.HANDLER_FAILED, failed.errorCode());
        assertFalse(failed.permanent());
        assertEquals(List.of("began", "rolled back"), unitsOfWork, "no unit of work began for the record");
        assertTrue(outcomes.isEmpty());
        assertTrue(inbox.isEmpty());
    }

    @Test
    void aRejectionThatComesTooLateIsTheHandlersDoing() {
        // Waits and connections design §2 (D386): it spends an attempt, whatever the runtime did not get to record.
        deliverWithin(Duration.ofMillis(300), Clock.systemUTC());
        handler.whileHandling = () -> untilInterrupted(true);
        handler.failure = new StockException(ErrorCategory.NOT_FOUND);

        EventDeliveryException failed = assertThrows(EventDeliveryException.class,
            () -> deliver(command("c-1", "order-7", "app-orders", "1.0.0")));

        assertEquals(CommandDelivery.HANDLER_TIMED_OUT, failed.errorCode());
        assertFalse(failed.permanent());
        assertTrue(outcomes.isEmpty());
        assertFalse(Thread.interrupted(), "the interrupt ends with the call");
    }

    @Test
    void aRejectionThatTheDatabaseDoesNotTakeInTimeWaitsForTheDatabase() {
        // Waits and connections design §2 (D386): the handler had refused the command in time, so no attempt is spent.
        deliverWithin(Duration.ofMillis(300), Clock.systemUTC());
        handler.failure = new StockException(ErrorCategory.NOT_FOUND);
        whileRecording = () -> untilInterrupted(false);

        EventDeliveryException failed = assertThrows(EventDeliveryException.class,
            () -> deliver(command("c-1", "order-7", "app-orders", "1.0.0")));

        assertEquals(SubscriptionDelivery.OWNER_UNAVAILABLE, failed.errorCode());
        assertTrue(outcomes.isEmpty());
        assertTrue(inbox.isEmpty());
        assertFalse(Thread.interrupted(), "the interrupt ends with the call");
    }

    @Test
    void aHandlerIsToldAtItsDeadlineAndNotOnlyOnceItHasReturned() {
        // Waits and connections design §2 (D386).
        List<Boolean> told = new ArrayList<>();
        handler.whileHandling = () -> {
            told.add(handler.current.cancellation().isCancelled());
            clock.advance(Duration.ofSeconds(15));
            told.add(handler.current.cancellation().isCancelled());
        };

        deliver(command("c-1", "order-7", "app-orders", "1.0.0"));

        assertEquals(List.of(false, true), told);
    }

    @Test
    void theProvidersUnitOfWorkLastsNoLongerThanTheTimeLeftBeforeItsDeadline() {
        // Standard-link plan point 3 (root BRX-RS-DATA-011): its statements stop, and its waits for a connection end,
        // at the delivery's deadline.
        deliver(command("c-1", "order-7", "app-orders", "1.0.0"));

        assertEquals(List.of(Duration.ofSeconds(15)), timeouts);
        assertEquals(List.of("began", "committed"), unitsOfWork);
    }

    @Test
    void aHandlerThatRunsPastItsDeadlineFailsBeforeItsUnitOfWorkCommits() {
        // Standard-link plan point 3: a synchronous handler did its work before it returned, past its deadline. The
        // delivery fails inside the unit of work, so the inbox and idempotency records and its writes roll back.
        handler.whileHandling = () -> clock.advance(Duration.ofSeconds(16));

        EventDeliveryException failed = assertThrows(EventDeliveryException.class,
            () -> deliver(command("c-1", "order-7", "app-orders", "1.0.0")));

        assertEquals(CommandDelivery.HANDLER_TIMED_OUT, failed.errorCode());
        assertFalse(failed.permanent());
        assertTrue(handler.handled.get(0).cancellation().isCancelled(),
            "the handler is told the runtime stopped waiting");
        assertEquals(List.of("began", "rolled back"), unitsOfWork, "its unit of work did not commit");
    }

    @Test
    void aBrokerConsumesEachProvidedCommandAsASubscriptionOfItsOwn() {
        assertEquals(List.of(new ConsumedSubscription("app-stock", "reserve-stock.v1", "ReserveStock",
            ConsumedSubscription.COMMAND)), delivery.provisions());
        assertEquals("app-stock.command.reserve-stock.v1", delivery.provisions().get(0).name());
    }

    @Test
    void aCommandForAnotherProviderHandlerIsRefused() {
        EventDeliveryException refused = assertThrows(EventDeliveryException.class,
            () -> delivery.deliverTo("app-stock", "other.v1", command("c-1", "order-7", "app-orders", "1.0.0")));

        assertEquals(CommandDelivery.SUBSCRIPTION_UNKNOWN, refused.errorCode());
    }

    @Test
    void aKeyIsUniqueForItsSenderAndTenantOnly() {
        // Standard-link plan D54: another sender or tenant using the same business key is another command.
        deliver(command("c-1", "order-7", "app-orders", "1.0.0"));
        deliver(command("c-2", "order-7", "app-billing", "1.0.0"));
        deliver(command("c-3", "order-7", "app-orders", "1.0.0", 42L, null));
        deliver(command("c-4", "order-7", "app-orders", "1.0.0", 42L, null));

        assertEquals(List.of("c-1", "c-2", "c-3"), handler.handled.stream()
            .map(invocation -> invocation.command().commandId()).toList());
        assertTrue(keys.contains("app-stock/reserve-stock.v1/app-orders|42|ReserveStock/order-7"), keys.toString());
    }

    @Test
    void aSenderCannotNameTheScopeOfItsKey() {
        // Root BRX-RS-MESSAGE-014 item 1, convergence list point 45n-2: the runtime derives the scope from the sender,
        // the tenant and the command type. A column that names another scope, as a sender could write one before,
        // takes no key of its own: the second command is a duplicate of the first, the third, with other content, a
        // conflict.
        deliver(withScope(command("c-1", "order-7", "app-orders", "1.0.0"), "order"));
        deliver(withScope(command("c-2", "order-7", "app-orders", "1.0.0"), "another-order"));
        deliver(withScope(
            command("c-3", "order-7", "app-orders", "1.0.0", null, null, new Reserve("sku-1", 3)), "a-third-order"));

        assertEquals(List.of("c-1"), handler.handled.stream().map(invocation -> invocation.command().commandId())
            .toList());
        OffsetDateTime now = OffsetDateTime.ofInstant(NOW, ZoneOffset.UTC);
        assertEquals(List.of(
            new CommandRecord("c-2", CommandStatus.State.DUPLICATE, "app-orders|platform|ReserveStock", "order-7", null,
                null, "c-1", now),
            new CommandRecord("c-3", CommandStatus.State.CONFLICT, "app-orders|platform|ReserveStock", "order-7", null,
                CommandStatus.IDEMPOTENCY_CONFLICT, "c-1", now)), outcomes);
    }

    @Test
    void theHandlerSeesTheCommandTypeAsTheScopeOfItsKey() {
        deliver(withScope(command("c-1", "order-7", "app-orders", "1.0.0"), "order"));

        CommandInvocation<Reserve> invocation = handler.handled.get(0);
        assertEquals("ReserveStock", invocation.command().idempotencyScope());
        assertEquals("ReserveStock", invocation.idempotency().scope());
        assertEquals("order-7", invocation.idempotency().key());
    }

    @Test
    void aDiscardedCommandIsRecordedUnderTheScopeTheRuntimeDerives() {
        delivery.discarded("app-stock", "reserve-stock.v1",
            withScope(command("c-3", "order-9", "app-orders", "1.0.0", 42L, null), "order"), "COMMAND_HANDLER_FAILED");
        delivery.discarded("app-stock", "reserve-stock.v1",
            command("c-4", "order-10", "app-orders", "1.0.0", 42L, null), "COMMAND_HANDLER_FAILED");

        assertEquals(List.of("c-3 app-orders|42|ReserveStock", "c-4 app-orders|42|ReserveStock"),
            outcomes.stream().map(outcome -> outcome.commandId() + " " + outcome.idempotencyScope()).toList());
    }

    @Test
    void anOwnerThatTakesACommandOnlyForAUserParksOneWithoutAUser() {
        accessPolicy = "on-behalf-of:stock:reserve";

        EventDeliveryException refused = assertThrows(EventDeliveryException.class,
            () -> deliver(command("c-1", "order-7", "app-orders", "1.0.0")));

        assertEquals(CommandDelivery.ACCESS_DENIED, refused.errorCode());
        assertTrue(refused.permanent());
        assertEquals(List.of(), handler.handled);
    }

    @Test
    void theHandlerSeesTheUserAndThePermissionTheCommandWasAdmittedFor() {
        accessPolicy = "on-behalf-of:stock:reserve";

        deliver(command("c-1", "order-7", "app-orders", "1.0.0", null, "u-1"));

        CommandInvocation<Reserve> invocation = handler.handled.get(0);
        assertEquals("u-1", invocation.command().actorId());
        assertEquals(Set.of("stock:reserve"), invocation.access().permissions());
        assertEquals(new IdempotencyContext("ReserveStock", "order-7"), invocation.idempotency());
    }

    @Test
    void withoutAnOnBehalfPolicyTheHandlerSeesNoPermission() {
        deliver(command("c-1", "order-7", "app-orders", "1.0.0"));

        CommandInvocation<Reserve> invocation = handler.handled.get(0);
        assertEquals(Set.of(), invocation.access().permissions());
        assertEquals(null, invocation.command().actorId());
    }

    private static CanonicalOutboxMessage command(String commandId, String key, String producer, String version) {
        return command(commandId, key, producer, version, null, null);
    }

    private static CanonicalOutboxMessage command(String commandId, String key, String producer, String version,
            Long tenantId, String actorId) {
        return command(commandId, key, producer, version, tenantId, actorId, new Reserve("sku-1", 2));
    }

    private static CanonicalOutboxMessage command(String commandId, String key, String producer, String version,
            Long tenantId, String actorId, Object payload) {
        return new CanonicalOutboxMessage(commandId, commandId, "COMMAND", "ReserveStock", version, "STANDARD", producer,
            tenantId == null ? "PLATFORM" : "TENANT", tenantId, key, OffsetDateTime.ofInstant(NOW, ZoneOffset.UTC),
            commandId, null, null, null, CommandMessages.encode(payload, key, actorId), 1);
    }

    /** The command with a column that names {@code scope} as its idempotency scope, as earlier versions wrote one. */
    private static CanonicalOutboxMessage withScope(CanonicalOutboxMessage command, String scope) {
        String key = "\"idempotencyKey\":";
        assertTrue(command.payload().contains(key), command.payload());
        String column = command.payload().replace(key, "\"idempotencyScope\":\"" + scope + "\"," + key);
        return new CanonicalOutboxMessage(command.messageId(), command.eventId(), command.messageKind(),
            command.messageType(), command.schemaVersion(), command.reliability(), command.producerPluginId(),
            command.scope(), command.tenantId(), command.partitionKey(), command.occurredAt(), command.correlationId(),
            command.causationId(), command.traceparent(), command.tracestate(), column, command.attemptCount());
    }

    /** A clock the test moves forward, as time passes while a synchronous handler runs. */
    private static final class MutableClock extends Clock {

        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
