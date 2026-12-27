/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.command;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


import io.runtime.manifest.version.BrixRange;
import io.runtime.manifest.version.SemVer;
import io.runtime.orchestrator.event.ConsumedSubscription;
import io.runtime.orchestrator.event.DeliveryDeadline;
import io.runtime.orchestrator.event.EventDeliveryException;
import io.runtime.orchestrator.event.EventInboxStore;
import io.runtime.orchestrator.event.Failures;
import io.runtime.orchestrator.invocation.FatalErrors;
import io.runtime.orchestrator.invocation.RunningCall;
import io.runtime.orchestrator.invocation.RuntimeInvocation;
import io.runtime.orchestrator.invocation.RuntimeInvocations;
import io.runtime.orchestrator.outbox.CanonicalOutboxMessage;
import io.runtime.orchestrator.persistence.OwnerPersistenceProvider;
import io.runtime.orchestrator.persistence.TenantScope;
import io.runtime.orchestrator.persistence.TenantScopes;
import io.runtime.orchestrator.plugin.PluginRuntimeManager;
import io.runtime.orchestrator.tracing.DeliveryTraces;
import io.runtime.orchestrator.tracing.MessageTracing;
import io.runtime.sdk.capability.PersistenceCapability;
import io.runtime.sdk.command.CommandEnvelope;
import io.runtime.sdk.command.CommandStatus;
import io.runtime.sdk.error.BrixException;
import io.runtime.sdk.error.ErrorCategory;
import io.runtime.sdk.event.EventScope;
import io.runtime.sdk.plugin.AccessDecision;
import io.runtime.sdk.plugin.CommandHandler;
import io.runtime.sdk.plugin.CommandInvocation;
import io.runtime.sdk.plugin.IdempotencyContext;
import io.runtime.sdk.plugin.TraceContext;

/**
 * Delivers a canonical command to the one plugin that provides it (root BRX-RS-MESSAGE-010 to MESSAGE-016;
 * Kafka design §14 K22), for every transport: the in-process relay hands it over directly, a broker's consumer for
 * the command, or a replay, hands it to {@link #deliverTo}.
 *
 * <p>The command is admitted only from a plugin that declares it under {@code commands.consumes}, and only in a
 * schema version of the provider's major. In the provider's unit of work, bound to the command's tenant, the
 * runtime writes the provider's inbox record {@code (handlerId, commandId)} and its business idempotency record
 * {@code (handlerId, idempotencyScope, idempotencyKey)}, whose scope it derives from the sender, the tenant and the
 * command type (MESSAGE-014 item 1), before the handler runs: a redelivered command, or a second command with a key
 * already taken, commits without running the handler again (MESSAGE-014). The second is recorded
 * for its sender (standard-link plan points 7, 8): as a duplicate of the command holding the key when its payload has
 * the holder's fingerprint, otherwise as a conflict, which is neither retried nor parked. The unit of work lasts no
 * longer than the time left before the delivery's deadline, and a handler that finishes after the deadline rolls it
 * back ({@link DeliveryDeadline}). From the deadline on the runtime gets the delivery's connections and its thread
 * back.</p>
 *
 * <p>A handler that throws a {@link BrixException} of a business category ({@code INVALID}, {@code DENIED},
 * {@code NOT_FOUND}, {@code CONFLICT}), with no persistence failure of another category behind it (D413), rejects the
 * command (standard-link plan point 9; idempotency design D65): its unit of work rolls back, and a second one, begun
 * after the first ended and bounded by the same deadline, records the inbox record and the rejection with the code. A
 * rejected command holds no key, so a later command with the key runs; it is neither retried nor parked. Other
 * failures carry the stable codes below, permanent ones parked at once.</p>
 *
 * @author Runtime SDK Team
 * @since 3.3.0
 */
public final class CommandDelivery {

    /** No plugin on this host provides the command type. */
    public static final String PROVIDER_UNKNOWN = "COMMAND_PROVIDER_UNKNOWN";
    /** The submitter does not declare the command type under commands.consumes. */
    public static final String CONSUMER_UNDECLARED = "COMMAND_CONSUMER_UNDECLARED";
    /** The command's schema version is not of the provider's major. */
    public static final String SCHEMA_UNSUPPORTED = "COMMAND_SCHEMA_UNSUPPORTED";
    /** The payload does not decode to the handler's type. */
    public static final String PAYLOAD_INVALID = "COMMAND_PAYLOAD_INVALID";
    /** The plugins, or the provider, have not started yet. */
    public static final String PROVIDER_NOT_READY = "COMMAND_PROVIDER_NOT_READY";
    /** The command reached a consumer of another provider, for example one an upgrade removed. */
    public static final String SUBSCRIPTION_UNKNOWN = "COMMAND_SUBSCRIPTION_UNKNOWN";
    /** The handler failed, other than by rejecting the command, or its rejection could not be recorded. */
    public static final String HANDLER_FAILED = "COMMAND_HANDLER_FAILED";
    /** The handler did not finish by its deadline, while the database answered. */
    public static final String HANDLER_TIMED_OUT = "COMMAND_HANDLER_TIMED_OUT";
    /** The handler did not come back at all: its thread was given up, and the command is parked at once. */
    public static final String HANDLER_STUCK = "COMMAND_HANDLER_STUCK";
    /**
     * The owner accepts the command only on behalf of a user, and it carries none (standard-link plan L4.4). The
     * sender's runtime checks the user's permission when the command is submitted.
     */
    public static final String ACCESS_DENIED = "COMMAND_ACCESS_DENIED";

    private static final Logger log = LoggerFactory.getLogger(CommandDelivery.class);

    /** The outcome of a command that reused a key with other content (standard-link plan point 8). */
    private static final String IDEMPOTENCY_CONFLICT = "idempotency_conflict";
    /** The outcome of a command its handler rejected (standard-link plan point 9). */
    private static final String REJECTED = "rejected";
    /**
     * The categories of a handler's failure that reject its command (root BRX-RS-MESSAGE-030 item 2; design D65). Any
     * other is tried again, ABORTED among them (standard-link plan queue item 35, D221).
     */
    private static final Set<ErrorCategory> REJECTIONS = EnumSet.of(ErrorCategory.INVALID, ErrorCategory.DENIED,
        ErrorCategory.NOT_FOUND, ErrorCategory.CONFLICT);

    private final CommandProviders providers;
    private final OwnerPersistenceProvider owners;
    private final EventInboxStore inbox;
    private final OwnerCommandIdempotency idempotency;
    private final Clock clock;
    private final Duration deadline;
    private final MessageTracing tracing;
    private final CommandMetrics metrics;
    private volatile boolean stopped;

    /**
     * Creates the command delivery core with its meters (standard-link plan point 8).
     *
     * @param providers who provides and who submits each command type
     * @param owners each provider's owner persistence
     * @param inbox the owners' persistent inboxes
     * @param idempotency the owners' business idempotency records
     * @param clock delivery clock
     * @param deadline how long a handler may take
     * @param tracing the spans of the deliveries
     * @param metrics counts the conflicts of reused keys
     */
    public CommandDelivery(
            CommandProviders providers,
            OwnerPersistenceProvider owners,
            EventInboxStore inbox,
            OwnerCommandIdempotency idempotency,
            Clock clock,
            Duration deadline,
            MessageTracing tracing,
            CommandMetrics metrics) {
        this.providers = Objects.requireNonNull(providers, "providers must not be null");
        this.owners = Objects.requireNonNull(owners, "owners must not be null");
        this.inbox = Objects.requireNonNull(inbox, "inbox must not be null");
        this.idempotency = Objects.requireNonNull(idempotency, "idempotency must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.deadline = Objects.requireNonNull(deadline, "deadline must not be null");
        this.tracing = Objects.requireNonNull(tracing, "tracing must not be null");
        this.metrics = Objects.requireNonNull(metrics, "metrics must not be null");
    }

    /** Tells handlers still running, through their cancellation signal, that the runtime no longer waits for them. */
    public void stop() {
        stopped = true;
    }

    /**
     * Returns one consumed subscription per provided command, for a transport that consumes per provider.
     *
     * @return the command subscriptions
     */
    public List<ConsumedSubscription> provisions() {
        return providers.providers().stream()
            .map(provider -> new ConsumedSubscription(provider.pluginId(), provider.command().handlerId(),
                provider.command().commandType(), ConsumedSubscription.COMMAND))
            .toList();
    }

    /**
     * Delivers a command to the given provider handler, as a broker's consumer of it, or a replay, does.
     *
     * @param pluginId the providing plugin
     * @param handlerId the provider's handler id
     * @param message the command
     * @throws EventDeliveryException when the provider did not commit it
     */
    public void deliverTo(String pluginId, String handlerId, CanonicalOutboxMessage message) {
        PluginRuntimeManager.CommandProvider provider = admit(message);
        if (!provider.pluginId().equals(pluginId) || !provider.command().handlerId().equals(handlerId)) {
            throw permanent(SUBSCRIPTION_UNKNOWN, pluginId + "." + handlerId + " does not provide "
                + message.messageType(), null);
        }
        handle(message, provider);
    }

    private PluginRuntimeManager.CommandProvider admit(CanonicalOutboxMessage message) {
        if (!providers.ready()) {
            throw new EventDeliveryException(PROVIDER_NOT_READY, "the plugins have not started", null, false);
        }
        String commandType = message.messageType();
        PluginRuntimeManager.CommandProvider provider = providers.providerOf(commandType)
            .orElseThrow(() -> permanent(PROVIDER_UNKNOWN, "no plugin provides " + commandType, null));
        if (providers.consumed(message.producerPluginId(), commandType).isEmpty()) {
            throw permanent(CONSUMER_UNDECLARED, message.producerPluginId() + " does not declare " + commandType
                + " under commands.consumes", null);
        }
        SemVer version = provider.command().version();
        if (!BrixRange.releasesOf(version.major()).contains(message.schemaVersion())) {
            throw permanent(SCHEMA_UNSUPPORTED, provider.pluginId() + " takes " + commandType + " " + version
                + ", not " + message.schemaVersion(), null);
        }
        if (provider.handler() == null) {
            throw new EventDeliveryException(PROVIDER_NOT_READY, provider.pluginId() + " has not started", null, false);
        }
        return provider;
    }

    /** Handles the command in its CONSUMER span, a child of the context it carries. */
    private void handle(CanonicalOutboxMessage message, PluginRuntimeManager.CommandProvider provider) {
        String handlerId = provider.command().handlerId();
        try (MessageTracing.MessageSpan span = tracing.consumer(message, provider.pluginId() + "." + handlerId)) {
            try {
                handle(message, provider, span);
            } catch (RuntimeException failure) {
                span.failed(failure);
                throw failure;
            }
        }
    }

    private void handle(CanonicalOutboxMessage message, PluginRuntimeManager.CommandProvider provider,
            MessageTracing.MessageSpan span) {
        String ownerId = provider.pluginId();
        CommandMessages.Decoded decoded;
        try {
            decoded = CommandMessages.decode(message.payload(), provider.payloadType());
        } catch (IllegalArgumentException invalid) {
            throw permanent(PAYLOAD_INVALID, message.messageType() + " payload does not decode to "
                + provider.payloadType().getSimpleName(), invalid);
        }
        CommandPolicies.Access access = CommandPolicies.access(provider.command().accessPolicyRef());
        if (access.kind() == CommandPolicies.Access.Kind.ON_BEHALF_OF && decoded.actorId() == null) {
            throw permanent(ACCESS_DENIED, provider.pluginId() + " takes " + message.messageType()
                + " only on behalf of a user holding " + access.permission() + ", and it names none", null);
        }
        Optional<PersistenceCapability> persistence = owners.forOwner(ownerId);
        if (persistence.isEmpty()) {
            throw new EventDeliveryException(PROVIDER_NOT_READY, ownerId + " has no persistence unit for its inbox",
                null, false);
        }
        java.util.concurrent.atomic.AtomicBoolean cancelled = new java.util.concurrent.atomic.AtomicBoolean();
        CommandInvocation<Object> invocation = invocation(message, decoded, access, span, cancelled);
        // The delivery's trace is on the thread until the delivery ends: the provider's unit of work, its commit and
        // the notifications sent at the commit, and the delivery's own log lines carry it (root BRX-RS-ERROR-013,
        // ERROR-017 item 7; standard-link plan D133).
        DeliveryTraces.within(invocation.trace(), () -> handle(message, provider, decoded, invocation, cancelled));
    }

    private void handle(CanonicalOutboxMessage message, PluginRuntimeManager.CommandProvider provider,
            CommandMessages.Decoded decoded, CommandInvocation<Object> invocation,
            java.util.concurrent.atomic.AtomicBoolean cancelled) {
        String ownerId = provider.pluginId();
        String handlerId = provider.command().handlerId();
        @SuppressWarnings("unchecked")
        CommandHandler<Object> handler = (CommandHandler<Object>) provider.handler();
        TenantScope scope = message.tenantId() == null ? TenantScope.none() : TenantScope.tenant(message.tenantId());
        // A key is unique for its sender, tenant and type: other senders or tenants never take it (plan D54), and the
        // sender names no scope (root BRX-RS-MESSAGE-014 item 1; convergence list point 45n-2).
        String ownerScope = CommandPolicies.ownerScope(message.producerPluginId(), message.tenantId(),
            message.messageType());
        // What the handler threw to reject the command; the runtime's own steps never reject (standard-link plan
        // point 9).
        AtomicReference<BrixException> rejection = new AtomicReference<>();
        try {
            Supplier<String> work = () -> {
                if (!inbox.insertProcessed(ownerId, handlerId, message)) {
                    return "duplicate";
                }
                if (!idempotency.reserve(ownerId, handlerId, message, ownerScope, decoded.idempotencyKey(),
                        decoded.fingerprint())) {
                    return taken(ownerId, handlerId, message, ownerScope, decoded);
                }
                try {
                    RunningCall.handle(() -> {
                        DeliveryDeadline.await(handler.handle(invocation), clock, invocation.deadline(), cancelled,
                            HANDLER_TIMED_OUT);
                        return null;
                    });
                } catch (BrixException failure) {
                    if (rejects(failure)) {
                        rejection.set(failure);
                    }
                    throw failure;
                }
                return "handled";
            };
            Supplier<String> delivery = () -> TenantScopes.within(scope, () -> {
                try {
                    return DeliveryDeadline.inUnitOfWork(owners, ownerId, clock, invocation.deadline(), work);
                } catch (BrixException failure) {
                    if (failure != rejection.get()) {
                        throw failure;
                    }
                    // The handler's work rolled back with its inbox record and key. The rejection is recorded in a unit
                    // of work begun after that one ended, not nested in it (root BRX-RS-DATA-029; design §4.4).
                    return RunningCall.afterHandler(() -> DeliveryDeadline.inUnitOfWork(owners, ownerId, clock,
                        invocation.deadline(), () -> rejected(ownerId, handlerId, message, ownerScope, decoded, failure)));
                }
            });
            // Typed queries the handler makes run as this provider, in the command's tenant (root BRX-RS-MANIFEST-028).
            // The units of work commit inside this call too, so that a notification sent at a commit keeps the call's
            // deadline (root BRX-RS-ERROR-017 items 1 and 2). From the deadline on the runtime gets the thread and its
            // connections back, and says whose doing it was that the delivery did not end (waits and connections design
            // §2, D386).
            String outcome = RuntimeInvocations.watched(RuntimeInvocation.forCommand(ownerId, invocation), handlerId,
                Duration.between(clock.instant(), invocation.deadline()),
                late -> DeliveryDeadline.timedOut(HANDLER_TIMED_OUT, invocation.deadline(), late), delivery);
            log.info("event=command.delivered type={} command_id={} handler={} owner={} outcome={} attempt={}",
                message.messageType(), message.messageId(), handlerId, ownerId, outcome, invocation.deliveryAttempt());
            if (IDEMPOTENCY_CONFLICT.equals(outcome)) {
                // A sender's mistake, recorded for it to read: not retried, not parked (standard-link plan point 8).
                metrics.conflict(ownerId, handlerId);
                log.warn("event=command.idempotency_conflict type={} command_id={} handler={} owner={}",
                    message.messageType(), message.messageId(), handlerId, ownerId);
            } else if (REJECTED.equals(outcome)) {
                // The owner's answer, recorded for the sender to read: not retried, not parked (plan point 9).
                log.info("event=command.rejected type={} command_id={} handler={} owner={} error_code={}",
                    message.messageType(), message.messageId(), handlerId, ownerId,
                    rejection.get().errorCode().wireCode());
            }
        } catch (RuntimeException | Error thrown) {
            // An Error from a handler fails this delivery like an exception, as one from an event's does.
            FatalErrors.rethrow(thrown);
            RuntimeException failure = thrown instanceof RuntimeException exception ? exception
                : new IllegalStateException(handlerId + " threw " + thrown, thrown);
            log.warn("event=command.delivery_failed type={} command_id={} handler={} owner={} attempt={}",
                message.messageType(), message.messageId(), handlerId, ownerId, invocation.deliveryAttempt(), failure);
            throw EventDeliveryException.whileHandling(HANDLER_FAILED, HANDLER_TIMED_OUT,
                handlerId + " failed to handle " + message.messageId(), failure);
        }
    }

    /**
     * Records a command whose key an earlier command holds, in the provider's unit of work (standard-link plan points
     * 7, 8): a duplicate when its payload has the holder's fingerprint, otherwise a conflict. Both name the holder
     * (root BRX-RS-MESSAGE-014 items 3 and 4), so a key whose holder the store does not find is recorded as neither:
     * the delivery rolls back and is tried again, and is parked while the holder stays missing (convergence list point
     * 45n-3).
     */
    private String taken(String ownerId, String handlerId, CanonicalOutboxMessage message, String ownerScope,
            CommandMessages.Decoded decoded) {
        OwnerCommandIdempotency.Holder holder = idempotency.holder(ownerId, handlerId, ownerScope,
            decoded.idempotencyKey()).orElseThrow(() -> new IllegalStateException("The key of command "
                + message.messageId() + " is taken, but the command holding it is not found"));
        boolean conflict = !holder.fingerprint().equals(decoded.fingerprint());
        idempotency.recordOutcome(ownerId, handlerId, new CommandRecord(message.messageId(),
            conflict ? CommandStatus.State.CONFLICT : CommandStatus.State.DUPLICATE, ownerScope,
            decoded.idempotencyKey(), message.tenantId(), conflict ? CommandStatus.IDEMPOTENCY_CONFLICT : null,
            holder.commandId(), OffsetDateTime.now(clock)));
        return conflict ? IDEMPOTENCY_CONFLICT : "duplicate_key";
    }

    /**
     * Records a command its handler rejected, in a unit of work of its own (standard-link plan point 9; idempotency
     * design §4.4): the inbox record, so that a redelivery does not run it again, and the outcome with the handler's
     * code. It takes no key. A redelivery that recorded the command first leaves nothing to write.
     */
    private String rejected(String ownerId, String handlerId, CanonicalOutboxMessage message, String ownerScope,
            CommandMessages.Decoded decoded, BrixException rejection) {
        if (!inbox.insertProcessed(ownerId, handlerId, message)) {
            return "duplicate";
        }
        idempotency.recordOutcome(ownerId, handlerId, new CommandRecord(message.messageId(),
            CommandStatus.State.REJECTED, ownerScope, decoded.idempotencyKey(), message.tenantId(),
            rejection.errorCode().wireCode(), null, OffsetDateTime.now(clock)));
        return REJECTED;
    }

    /**
     * Tells whether a handler's failure rejects its command: a stable code of a business category (design D65).
     * Without a code there is nothing to record, so the failure is tried again like any other. So is one that the handler
     * made of a persistence failure of another category, such as a database out of reach or a row that another write
     * changed first: that says nothing of the command, whatever the handler calls it (standard-link plan §11.1, item 17
     * of the 22, D413).
     */
    private static boolean rejects(BrixException failure) {
        String code = failure.errorCode().wireCode();
        return code != null && !code.isBlank() && REJECTIONS.contains(failure.errorCode().category())
            && Failures.persistence(failure).map(database -> REJECTIONS.contains(database.errorCode().category()))
                .orElse(true);
    }

    /**
     * Records that an operator discarded a command the provider's consumer had parked: the inbox record, so that it
     * does not run when it arrives again, and the outcome, so that its sender reads it as discarded (standard-link plan
     * point 7). Both are written in one unit of work of the provider, in the command's tenant. A command that ran after
     * all keeps the outcome it has. One whose payload names no idempotency key can never run and has no key to be
     * recorded under, so nothing is recorded for it.
     *
     * @param pluginId the providing plugin
     * @param handlerId the provider's handler id
     * @param message the parked command
     * @param errorCode why it was parked
     * @throws RuntimeException when the provider cannot record it now
     */
    public void discarded(String pluginId, String handlerId, CanonicalOutboxMessage message, String errorCode) {
        Optional<String> key = CommandMessages.idempotencyKey(message.payload());
        if (key.isEmpty()) {
            log.warn("event=command.discard_unrecorded type={} command_id={} handler={} owner={}",
                message.messageType(), message.messageId(), handlerId, pluginId);
            return;
        }
        CommandRecord discarded = new CommandRecord(message.messageId(), CommandStatus.State.DISCARDED,
            CommandPolicies.ownerScope(message.producerPluginId(), message.tenantId(), message.messageType()),
            key.get(), message.tenantId(), errorCode, null, OffsetDateTime.now(clock));
        TenantScope scope = message.tenantId() == null ? TenantScope.none() : TenantScope.tenant(message.tenantId());
        // The work returns the record, never null: a provider's default unit of work treats null as not run.
        TenantScopes.within(scope, () -> owners.readWrite(pluginId, deadline, () -> {
            if (inbox.insertProcessed(pluginId, handlerId, message)) {
                idempotency.recordOutcome(pluginId, handlerId, discarded);
            }
            return discarded;
        }));
    }

    private CommandInvocation<Object> invocation(CanonicalOutboxMessage message, CommandMessages.Decoded decoded,
            CommandPolicies.Access access, MessageTracing.MessageSpan span,
            java.util.concurrent.atomic.AtomicBoolean cancelled) {
        // A message that carries no well-formed trace context begins a new trace (root BRX-RS-ERROR-013, OTEL-002).
        String traceparent = DeliveryTraces.wellFormed(span.traceparent()) ? span.traceparent() : newTraceparent();
        CommandEnvelope<Object> envelope = new CommandEnvelope<>(
            message.messageId(),
            message.messageType(),
            message.schemaVersion(),
            message.occurredAt().toInstant(),
            message.producerPluginId(),
            EventScope.valueOf(message.scope()),
            message.tenantId() == null ? null : String.valueOf(message.tenantId()),
            message.correlationId(),
            message.causationId(),
            traceparent,
            span.tracestate(),
            message.partitionKey(),
            message.messageType(),
            decoded.idempotencyKey(),
            decoded.payload(),
            decoded.actorId());
        Instant ends = clock.instant().plus(deadline);
        // What the access policy admitted: the permission the sender's user was verified to hold, if any.
        AccessDecision admitted = access.kind() == CommandPolicies.Access.Kind.ON_BEHALF_OF
            ? new AccessDecision(Set.of(access.permission()), Map.of(), Optional.empty(), Optional.empty(), Map.of())
            : AccessDecision.none();
        return new CommandInvocation<>(envelope, admitted, new TraceContext(traceparent, span.tracestate()),
            ends,
            // At the deadline itself, not once the handler has returned (waits and connections design §2).
            () -> stopped || cancelled.get() || !clock.instant().isBefore(ends),
            new IdempotencyContext(message.messageType(), decoded.idempotencyKey()),
            Math.max(1, message.attemptCount()));
    }

    private static String newTraceparent() {
        HexFormat hex = HexFormat.of();
        byte[] trace = new byte[16];
        byte[] span = new byte[8];
        ThreadLocalRandom.current().nextBytes(trace);
        ThreadLocalRandom.current().nextBytes(span);
        trace[0] |= 1;
        span[0] |= 1;
        return "00-" + hex.formatHex(trace) + "-" + hex.formatHex(span) + "-01";
    }

    private static EventDeliveryException permanent(String code, String message, Throwable cause) {
        return new EventDeliveryException(code, message, cause, true);
    }
}
