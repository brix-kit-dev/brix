/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.command;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

import io.runtime.orchestrator.event.MessagePayloads;
import io.runtime.orchestrator.idempotency.RequestFingerprint;
import io.runtime.sdk.plugin.IdempotencyContext;

/**
 * The payload column of a canonical command message (root BRX-RS-MESSAGE-010): the typed payload with the business
 * idempotency scope and key, which the provider's runtime needs before it runs the handler (MESSAGE-014).
 *
 * <pre>{"payload": {...}, "idempotencyScope": "...", "idempotencyKey": "...", "actorId": "..."}</pre>
 *
 * <p>{@code actorId}, the user a sender acted for, is present only for an owner whose access policy is
 * {@code on-behalf-of:<permission>} (standard-link plan L4.4); a column without it reads as no user. The column and
 * the payload in it are written and read by the platform's payload codec, whatever the host configures for Jackson
 * ({@link MessagePayloads}; standard-link plan D231–D235).</p>
 *
 * @author Runtime SDK Team
 * @since 3.3.0
 */
public final class CommandMessages {

    private CommandMessages() {
    }

    /**
     * Writes a command's payload column.
     *
     * @param payload the typed payload
     * @param idempotencyScope what the key is unique within
     * @param idempotencyKey the business key
     * @return the JSON
     * @throws JacksonException when the payload cannot be written as JSON
     */
    public static String encode(Object payload, String idempotencyScope, String idempotencyKey) {
        return encode(payload, idempotencyScope, idempotencyKey, null);
    }

    /**
     * Writes a command's payload column, with the user the sender acted for.
     *
     * @param payload the typed payload
     * @param idempotencyScope what the key is unique within
     * @param idempotencyKey the business key
     * @param actorId the user the sender acted for, or {@code null}
     * @return the JSON
     * @throws JacksonException when the payload cannot be written as JSON
     */
    public static String encode(Object payload, String idempotencyScope, String idempotencyKey, String actorId) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("payload", payload);
        body.put("idempotencyScope", Objects.requireNonNull(idempotencyScope, "idempotencyScope must not be null"));
        body.put("idempotencyKey", Objects.requireNonNull(idempotencyKey, "idempotencyKey must not be null"));
        if (actorId != null && !actorId.isBlank()) {
            body.put("actorId", actorId);
        }
        return MessagePayloads.write(body);
    }

    /**
     * Reads a command's payload column.
     *
     * @param column the JSON
     * @param payloadType the type the handler declares
     * @return the payload, its idempotency scope and key, and its fingerprint
     * @throws IllegalArgumentException when the column is not a command of that type
     */
    public static Decoded decode(String column, Class<?> payloadType) {
        try {
            // One tree whose decimals keep every digit and their scale, for the handler and the fingerprint
            // (standard-link plan point 8, D231).
            JsonNode body = MessagePayloads.tree(column);
            String scope = body.path("idempotencyScope").asString();
            String key = body.path("idempotencyKey").asString();
            if (scope == null || scope.isBlank() || key == null || key.isBlank() || !body.has("payload")) {
                throw new IllegalArgumentException("a command carries its payload, idempotency scope and key");
            }
            JsonNode actor = body.get("actorId");
            String actorId = actor == null || actor.isNull() ? null : actor.asString();
            return new Decoded(MessagePayloads.read(body.get("payload"), payloadType), scope, key,
                actorId == null || actorId.isBlank() ? null : actorId, RequestFingerprint.of(body.get("payload")));
        } catch (JacksonException invalid) {
            throw new IllegalArgumentException("the command payload does not decode to " + payloadType.getSimpleName(),
                invalid);
        }
    }

    /**
     * Reads only the idempotency scope and key of a command's payload column, whatever its payload type, as for a
     * command whose payload did not decode (standard-link plan point 7).
     *
     * @param column the JSON
     * @return the scope and key; empty when the column names none
     */
    public static Optional<IdempotencyContext> idempotency(String column) {
        try {
            JsonNode body = MessagePayloads.tree(column);
            String scope = body.path("idempotencyScope").asString();
            String key = body.path("idempotencyKey").asString();
            return scope == null || scope.isBlank() || key == null || key.isBlank() ? Optional.empty()
                : Optional.of(new IdempotencyContext(scope, key));
        } catch (JacksonException invalid) {
            return Optional.empty();
        }
    }

    /**
     * A decoded command.
     *
     * @param payload the typed payload
     * @param idempotencyScope what the key is unique within
     * @param idempotencyKey the business key
     * @param actorId the user the sender acted for, or {@code null}
     * @param fingerprint the fingerprint of the payload alone: not of the key, the user or the envelope
     *     (standard-link plan point 8)
     */
    public record Decoded(Object payload, String idempotencyScope, String idempotencyKey, String actorId,
            String fingerprint) {
    }
}
