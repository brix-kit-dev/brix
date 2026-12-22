/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.sdk.command;

import java.time.Instant;
import java.util.Objects;

import io.runtime.sdk.event.EventScope;

/**
 * What the runtime puts around a command a plugin submits, and hands to the provider's handler.
 *
 * <p>The envelope carries command identity, schema, scope, trace and
 * idempotency metadata. It deliberately contains no outbox table, relay,
 * broker, repository or handler implementation detail.</p>
 *
 * @param commandId stable command identity retained across retry and replay
 * @param commandType versioned command contract id
 * @param schemaVersion command schema version
 * @param submittedAt sender-side command creation time
 * @param producerPluginId producer plugin identity supplied by Runtime Shell
 * @param scope platform or tenant scope
 * @param tenantId tenant id, required only for {@link EventScope#TENANT}
 * @param correlationId what the command is correlated by: its own id, until the runtime passes a call's
 *     correlation on
 * @param causationId direct cause message id, when available
 * @param traceparent W3C trace context
 * @param tracestate optional W3C trace state
 * @param partitionKey stable ordering key
 * @param idempotencyScope the command type: with the sender and the tenant, what the business key is unique within,
 *     as the runtime derives it (MESSAGE-014 item 1)
 * @param idempotencyKey business idempotency key retained across retry and replay
 * @param payload typed command payload
 * @param actorId the user the sender acted for, when the owner accepts the command only on behalf of a user
 * @param <C> payload type
 * @author Runtime SDK Team
 * @since 3.0.10
 */
public record CommandEnvelope<C>(
        String commandId,
        String commandType,
        String schemaVersion,
        Instant submittedAt,
        String producerPluginId,
        EventScope scope,
        String tenantId,
        String correlationId,
        String causationId,
        String traceparent,
        String tracestate,
        String partitionKey,
        String idempotencyScope,
        String idempotencyKey,
        C payload,
        String actorId) {

    /**
     * Creates a validated command envelope.
     */
    public CommandEnvelope {
        commandId = requireText(commandId, "commandId");
        commandType = requireText(commandType, "commandType");
        schemaVersion = requireText(schemaVersion, "schemaVersion");
        submittedAt = Objects.requireNonNull(submittedAt, "submittedAt must not be null");
        producerPluginId = requireText(producerPluginId, "producerPluginId");
        scope = Objects.requireNonNull(scope, "scope must not be null");
        correlationId = requireText(correlationId, "correlationId");
        traceparent = requireText(traceparent, "traceparent");
        partitionKey = requireText(partitionKey, "partitionKey");
        idempotencyScope = requireText(idempotencyScope, "idempotencyScope");
        idempotencyKey = requireText(idempotencyKey, "idempotencyKey");
        payload = Objects.requireNonNull(payload, "payload must not be null");
        actorId = actorId == null || actorId.isBlank() ? null : actorId;
        if (scope == EventScope.TENANT) {
            tenantId = requireText(tenantId, "tenantId");
        } else if (tenantId != null && !tenantId.isBlank()) {
            throw new IllegalArgumentException("tenantId must be empty for PLATFORM scoped commands");
        }
    }

    /**
     * Creates an envelope without the user it was sent on behalf of, as runtimes before 3.3.0 did.
     */
    public CommandEnvelope(String commandId, String commandType, String schemaVersion, Instant submittedAt,
            String producerPluginId, EventScope scope, String tenantId, String correlationId, String causationId,
            String traceparent, String tracestate, String partitionKey, String idempotencyScope, String idempotencyKey,
            C payload) {
        this(commandId, commandType, schemaVersion, submittedAt, producerPluginId, scope, tenantId, correlationId,
            causationId, traceparent, tracestate, partitionKey, idempotencyScope, idempotencyKey, payload, null);
    }

    private static String requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value;
    }
}
