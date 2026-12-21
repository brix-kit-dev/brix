/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.outbox;

import java.time.OffsetDateTime;
import java.util.Objects;
import java.util.Set;

/**
 * Immutable canonical message claimed by the L2B outbox relay.
 *
 * <p>The record mirrors the architecture-level canonical envelope and carries
 * only transport-facing fields. It is not a plugin-visible contract and does
 * not expose persistence handles.</p>
 *
 * @author Runtime SDK Team
 * @since 3.0.10
 */
public record CanonicalOutboxMessage(
        String messageId,
        String eventId,
        String messageKind,
        String messageType,
        String schemaVersion,
        String reliability,
        String producerPluginId,
        String scope,
        Long tenantId,
        String partitionKey,
        OffsetDateTime occurredAt,
        String correlationId,
        String causationId,
        String traceparent,
        String tracestate,
        String payload,
        int attemptCount) {

    private static final Set<String> KINDS = Set.of("EVENT", "COMMAND");
    private static final Set<String> RELIABILITIES = Set.of("CRITICAL", "STANDARD", "BEST_EFFORT");
    private static final Set<String> SCOPES = Set.of("TENANT", "PLATFORM");

    /**
     * Creates a canonical outbox message as the runtime writes it, and fills nothing in (root BRX-RS-MESSAGE-021).
     *
     * @throws IllegalArgumentException when an id, the type, the version, the producer, the partition key, the
     *     correlation or the payload is blank, the kind, the reliability or the scope is not one the runtime writes,
     *     spelled as it writes them, the tenant does not match the scope, or the attempt count is negative
     * @throws NullPointerException when the time is {@code null}
     */
    public CanonicalOutboxMessage {
        requireText(messageId, "messageId");
        requireText(eventId, "eventId");
        requireOneOf(messageKind, KINDS, "messageKind");
        requireText(messageType, "messageType");
        requireText(schemaVersion, "schemaVersion");
        requireOneOf(reliability, RELIABILITIES, "reliability");
        requireText(producerPluginId, "producerPluginId");
        requireOneOf(scope, SCOPES, "scope");
        requireText(partitionKey, "partitionKey");
        requireText(correlationId, "correlationId");
        requireText(payload, "payload");
        Objects.requireNonNull(occurredAt, "occurredAt must not be null");
        if ("TENANT".equals(scope) && tenantId == null) {
            throw new IllegalArgumentException("tenantId is required for TENANT scope");
        }
        if ("PLATFORM".equals(scope) && tenantId != null) {
            throw new IllegalArgumentException("tenantId must be null for PLATFORM scope");
        }
        if (attemptCount < 0) {
            throw new IllegalArgumentException("attemptCount must be >= 0");
        }
    }

    /**
     * Returns the message with another trace context, such as that of the span it is sent in.
     *
     * @param newTraceparent the W3C traceparent, or {@code null}
     * @param newTracestate the W3C tracestate, or {@code null}
     * @return the message
     */
    public CanonicalOutboxMessage withTraceContext(String newTraceparent, String newTracestate) {
        if (Objects.equals(traceparent, newTraceparent) && Objects.equals(tracestate, newTracestate)) {
            return this;
        }
        return new CanonicalOutboxMessage(messageId, eventId, messageKind, messageType, schemaVersion, reliability,
            producerPluginId, scope, tenantId, partitionKey, occurredAt, correlationId, causationId, newTraceparent,
            newTracestate, payload, attemptCount);
    }

    private static void requireOneOf(String value, Set<String> known, String field) {
        if (value == null || !known.contains(value)) {
            throw new IllegalArgumentException(field + " must be one of " + known.stream().sorted().toList());
        }
    }

    private static void requireText(String value, String field) {
        if (!hasText(value)) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
