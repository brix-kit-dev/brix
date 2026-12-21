/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.kafka;

import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.util.RawValue;

import io.runtime.orchestrator.event.MessagePayloads;
import io.runtime.orchestrator.outbox.CanonicalOutboxMessage;

/**
 * The canonical envelope as a Kafka record value: every envelope field (root BRX-RS-MESSAGE-021) with the
 * payload as JSON. The relay's transport writes it and the subscriptions' consumers read it back, so the two
 * keep one format.
 * <p>The payload crosses the broker unchanged (standard-link plan D231, D236): the platform's payload codec
 * {@link MessagePayloads} writes it into the envelope, every digit and the scale of each decimal in plain notation,
 * and reads it back out, so a subscriber reads over Kafka what it reads in process: {@code 10.50} stays
 * {@code 10.50}. The adapter's mapper writes only the envelope's own fields; it would read a decimal as a
 * double.</p>
 */
final class CanonicalEnvelopeCodec {

    private final ObjectMapper json;

    CanonicalEnvelopeCodec(ObjectMapper json) {
        this.json = Objects.requireNonNull(json, "json must not be null");
    }

    /**
     * Writes a message as a record value.
     *
     * @param message the message
     * @return the envelope JSON, whose payload is as the payload codec writes it
     * @throws JacksonException when the payload is not JSON
     */
    String write(CanonicalOutboxMessage message) throws JacksonException {
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("messageId", message.messageId());
        envelope.put("eventId", message.eventId());
        envelope.put("messageKind", message.messageKind());
        envelope.put("eventType", message.messageType());
        envelope.put("schemaVersion", message.schemaVersion());
        envelope.put("reliability", message.reliability());
        envelope.put("producerPluginId", message.producerPluginId());
        envelope.put("scope", message.scope());
        envelope.put("tenantId", message.tenantId());
        envelope.put("occurredAt", message.occurredAt());
        envelope.put("correlationId", message.correlationId());
        envelope.put("causationId", message.causationId());
        envelope.put("traceparent", message.traceparent());
        envelope.put("tracestate", message.tracestate());
        envelope.put("partitionKey", message.partitionKey());
        // The codec reads the outbox's payload exactly and writes it by its rules (D231); the envelope carries those
        // bytes as they are, which the adapter's mapper would write again in its own notation.
        envelope.put("payload", new RawValue(MessagePayloads.write(MessagePayloads.tree(message.payload()))));
        return json.writeValueAsString(envelope);
    }

    /**
     * Reads a record value back into the message it was written from, as a first attempt.
     *
     * @param value the record value
     * @return the message, whose payload is as the payload codec writes it
     * @throws IllegalArgumentException when the value is not a canonical envelope, also when a member is of another
     *     JSON type than the codec writes, such as a tenant written as a string (convergence list point 45n-1)
     */
    CanonicalOutboxMessage read(String value) {
        if (value == null) {
            throw new IllegalArgumentException("the record has no value");
        }
        try {
            // The codec's tree keeps each decimal's digits and scale, also of a record another writer put there.
            JsonNode envelope = MessagePayloads.tree(value);
            if (envelope == null || !envelope.isObject()) {
                throw new IllegalArgumentException("the record is not a JSON object");
            }
            JsonNode payload = envelope.get("payload");
            if (payload == null || payload.isNull()) {
                throw new IllegalArgumentException("the envelope has no payload");
            }
            String occurredAt = text(envelope, "occurredAt");
            return new CanonicalOutboxMessage(
                text(envelope, "messageId"),
                text(envelope, "eventId"),
                text(envelope, "messageKind"),
                text(envelope, "eventType"),
                text(envelope, "schemaVersion"),
                text(envelope, "reliability"),
                text(envelope, "producerPluginId"),
                text(envelope, "scope"),
                tenant(envelope),
                text(envelope, "partitionKey"),
                occurredAt == null ? null : OffsetDateTime.parse(occurredAt),
                text(envelope, "correlationId"),
                text(envelope, "causationId"),
                text(envelope, "traceparent"),
                text(envelope, "tracestate"),
                MessagePayloads.write(payload),
                1);
        } catch (JacksonException | DateTimeParseException | NullPointerException invalid) {
            throw new IllegalArgumentException("the record is not a canonical envelope", invalid);
        }
    }

    private static String text(JsonNode envelope, String field) {
        JsonNode value = envelope.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        // The codec writes every member but the tenant and the payload as a string (convergence list point 45n-1).
        if (!value.isString()) {
            throw new IllegalArgumentException(field + " is not a string");
        }
        return value.stringValue();
    }

    private static Long tenant(JsonNode envelope) {
        JsonNode value = envelope.get("tenantId");
        if (value == null || value.isNull()) {
            return null;
        }
        // The codec writes the tenant as a whole number (convergence list point 45n-1).
        if (!value.isIntegralNumber() || !value.canConvertToLong()) {
            throw new IllegalArgumentException("tenantId is not a whole number of 64 bits");
        }
        return value.longValue();
    }
}
