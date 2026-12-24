/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.cfg.DateTimeFeature;
import tools.jackson.databind.json.JsonMapper;

import io.runtime.orchestrator.outbox.CanonicalOutboxMessage;

/**
 * The consumers read back exactly the envelope the relay's transport wrote (root BRX-RS-MESSAGE-021), including
 * the W3C trace context (OTEL-002).
 */
class CanonicalEnvelopeCodecTest {

    private final CanonicalEnvelopeCodec envelopes = new CanonicalEnvelopeCodec(JsonMapper.builder()
        .configureForJackson2()
        .disable(DateTimeFeature.WRITE_DATES_AS_TIMESTAMPS)
        .build());

    @Test
    void aWrittenEnvelopeReadsBackAsTheSameMessage() throws Exception {
        CanonicalOutboxMessage written = new CanonicalOutboxMessage("msg-1", "evt-1", "EVENT", "TenantFirstOwnerAccepted",
            "1.0.0", "CRITICAL", "platform-tenant", "TENANT", 910001L, "910001",
            OffsetDateTime.parse("2026-10-29T08:59:00.123Z"), "corr-1", "cause-1",
            "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01", "brix=tenant", "{\"tenantId\":910001,\"memberId\":7}", 4);

        CanonicalOutboxMessage read = envelopes.read(envelopes.write(written));

        assertThat(read.messageId()).isEqualTo("msg-1");
        assertThat(read.eventId()).isEqualTo("evt-1");
        assertThat(read.messageKind()).isEqualTo("EVENT");
        assertThat(read.messageType()).isEqualTo("TenantFirstOwnerAccepted");
        assertThat(read.schemaVersion()).isEqualTo("1.0.0");
        assertThat(read.reliability()).isEqualTo("CRITICAL");
        assertThat(read.producerPluginId()).isEqualTo("platform-tenant");
        assertThat(read.scope()).isEqualTo("TENANT");
        assertThat(read.tenantId()).isEqualTo(910001L);
        assertThat(read.partitionKey()).isEqualTo("910001");
        assertThat(read.occurredAt()).isEqualTo(OffsetDateTime.parse("2026-10-29T08:59:00.123Z"));
        assertThat(read.correlationId()).isEqualTo("corr-1");
        assertThat(read.causationId()).isEqualTo("cause-1");
        assertThat(read.traceparent()).isEqualTo("00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01");
        assertThat(read.tracestate()).isEqualTo("brix=tenant");
        assertThat(read.payload()).isEqualTo("{\"tenantId\":910001,\"memberId\":7}");
        assertThat(read.attemptCount()).as("a consumer counts its own attempts").isEqualTo(1);
    }

    @Test
    void theValueOfARecordIsThisText() throws Exception {
        // Root BRX-RS-MESSAGE-021, MESSAGE-032: hosts of two versions read each other's records, and only the value
        // says what a message is (convergence list point 45z). So no member changes its name, not in both directions at
        // once either.
        assertThat(envelopes.write(new CanonicalOutboxMessage("msg-1", "evt-1", "EVENT", "TenantFirstOwnerAccepted",
            "1.0.0", "CRITICAL", "platform-tenant", "TENANT", 910001L, "910001",
            OffsetDateTime.parse("2026-10-29T08:59:00.123Z"), "corr-1", "cause-1",
            "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01", "brix=tenant", "{\"memberId\":7}", 4)))
            .isEqualTo("{\"messageId\":\"msg-1\",\"eventId\":\"evt-1\",\"messageKind\":\"EVENT\","
                + "\"eventType\":\"TenantFirstOwnerAccepted\",\"schemaVersion\":\"1.0.0\",\"reliability\":\"CRITICAL\","
                + "\"producerPluginId\":\"platform-tenant\",\"scope\":\"TENANT\",\"tenantId\":910001,"
                + "\"occurredAt\":\"2026-10-29T08:59:00.123Z\",\"correlationId\":\"corr-1\","
                + "\"causationId\":\"cause-1\","
                + "\"traceparent\":\"00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01\","
                + "\"tracestate\":\"brix=tenant\",\"partitionKey\":\"910001\",\"payload\":{\"memberId\":7}}");
    }

    @Test
    void aPlatformEnvelopeHasNoTenant() throws Exception {
        CanonicalOutboxMessage written = new CanonicalOutboxMessage("msg-2", "evt-2", "EVENT", "IdentityAuditFactRecorded",
            "1.0.0", "CRITICAL", "platform-identity", "PLATFORM", null, "IDENTITY:7",
            OffsetDateTime.parse("2026-10-29T09:00:00Z"), "corr-2", null, null, null, "{\"action\":\"IDENTITY_ACTIVATED\"}", 1);

        CanonicalOutboxMessage read = envelopes.read(envelopes.write(written));

        assertThat(read.tenantId()).isNull();
        assertThat(read.causationId()).isNull();
        assertThat(read.traceparent()).isNull();
    }

    @Test
    void aPayloadCrossesTheEnvelopeWithEveryDigitAndTheScaleOfItsDecimals() throws Exception {
        // Standard-link plan D236 (hardening item 1): the adapter's mapper read the payload into doubles, so 10.50
        // arrived as 10.5, the thirty digits as 1.2345678901234567E19 and 0.00000001 as 1.0E-8.
        String payload = "{\"amount\":10.50,\"total\":12345678901234567890.1234567890,\"rate\":0.00000001,"
            + "\"count\":1000,\"orderId\":\"订单-1001\"}";

        String value = envelopes.write(message(payload));

        assertThat(value).as("the record carries the payload as the payload codec writes it")
            .contains("\"payload\":" + payload);
        assertThat(envelopes.read(value).payload()).isEqualTo(payload);
    }

    @Test
    void aPayloadRecordedBeforeTheCodecIsCarriedAsTheCodecWritesItsValue() throws Exception {
        // D231, D232: a payload recorded before the codec may spell a decimal with an exponent or name a member without
        // a value; the subscriber reads the same value either way, and the record keeps the codec's rules.
        String value = envelopes.write(message("{\"amount\":1E+3,\"note\":null,\"rate\":10.50}"));

        assertThat(value).contains("\"payload\":{\"amount\":1000,\"rate\":10.50}");
        assertThat(envelopes.read(value).payload()).isEqualTo("{\"amount\":1000,\"rate\":10.50}");
    }

    @Test
    void aRecordAnotherWriterPutOnTheTopicReadsWithItsDecimalsExact() {
        String value = "{\"messageId\":\"msg-3\",\"eventId\":\"evt-3\",\"messageKind\":\"EVENT\",\"eventType\":\"T\","
            + "\"schemaVersion\":\"1.0.0\",\"reliability\":\"CRITICAL\",\"producerPluginId\":\"p\",\"scope\":\"PLATFORM\","
            + "\"tenantId\":null,\"partitionKey\":\"k\",\"occurredAt\":\"2026-10-29T09:00:00Z\",\"correlationId\":\"c\","
            + "\"causationId\":null,\"traceparent\":null,\"tracestate\":null,"
            + "\"payload\":{\"amount\":10.50, \"total\":12345678901234567890.1234567890, \"note\":null}}";

        assertThat(envelopes.read(value).payload())
            .isEqualTo("{\"amount\":10.50,\"total\":12345678901234567890.1234567890}");
    }

    @Test
    void aRecordThatIsNoEnvelopeIsRefused() {
        assertThatThrownBy(() -> envelopes.read(null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> envelopes.read("not json")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> envelopes.read("[1,2]")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> envelopes.read("{\"eventId\":\"e\"}")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> envelopes.read("{\"messageId\":\"m\",\"messageKind\":\"EVENT\",\"eventType\":\"T\","
            + "\"schemaVersion\":\"1.0.0\",\"reliability\":\"CRITICAL\",\"producerPluginId\":\"p\",\"scope\":\"TENANT\","
            + "\"partitionKey\":\"k\",\"occurredAt\":\"2026-10-29T09:00:00Z\",\"correlationId\":\"c\",\"payload\":{}}"))
            .as("a TENANT envelope needs its tenant")
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aValueOfAnotherJsonTypeIsRefusedNotConverted() {
        // Convergence list point 45n-1 (review item M5): the codec has written the tenant as a whole number and the
        // other members as strings since its first version, and read a tenant written as a string, or a member
        // written as a number or a boolean, as text.
        assertThat(envelopes.read(record("tenantId", "910001")).tenantId()).isEqualTo(910001L);
        for (String tenant : List.of("\"910001\"", "910001.5", "9223372036854775808", "true")) {
            assertThatThrownBy(() -> envelopes.read(record("tenantId", tenant))).as("tenant " + tenant)
                .isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> envelopes.read(record("messageId", "7"))).as("a message id that is a number")
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> envelopes.read(record("causationId", "true"))).as("a causation that is a boolean")
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aRecordWithoutItsEventIdOrWithAValueTheRuntimeNeverWritesIsRefused() {
        // Convergence list point 45n-1 (review item M5): the message id stood in for a missing event id, and the
        // deliveries read a kind, scope or reliability in any case.
        for (String eventId : List.of("null", "\"\"")) {
            assertThatThrownBy(() -> envelopes.read(record("eventId", eventId))).as("event id " + eventId)
                .isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> envelopes.read(record("messageKind", "\"event\""))).as("a kind in lower case")
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> envelopes.read(record("scope", "\"tenant\""))).as("a scope in lower case")
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> envelopes.read(record("reliability", "\"critical\"")))
            .as("a reliability in lower case").isInstanceOf(IllegalArgumentException.class);
    }

    /** A TENANT record as the codec writes it, with one member's value replaced by the given JSON. */
    private static String record(String member, String value) {
        Map<String, String> members = new LinkedHashMap<>();
        members.put("messageId", "\"msg-5\"");
        members.put("eventId", "\"evt-5\"");
        members.put("messageKind", "\"EVENT\"");
        members.put("eventType", "\"T\"");
        members.put("schemaVersion", "\"1.0.0\"");
        members.put("reliability", "\"CRITICAL\"");
        members.put("producerPluginId", "\"p\"");
        members.put("scope", "\"TENANT\"");
        members.put("tenantId", "910001");
        members.put("partitionKey", "\"k\"");
        members.put("occurredAt", "\"2026-10-29T09:00:00Z\"");
        members.put("correlationId", "\"c\"");
        members.put("causationId", "null");
        members.put("traceparent", "null");
        members.put("tracestate", "null");
        members.put("payload", "{}");
        members.put(member, value);
        return members.entrySet().stream().map(entry -> "\"" + entry.getKey() + "\":" + entry.getValue())
            .collect(Collectors.joining(",", "{", "}"));
    }

    private static CanonicalOutboxMessage message(String payload) {
        return new CanonicalOutboxMessage("msg-4", "evt-4", "EVENT", "InvoicePaid", "1.0.0", "CRITICAL", "app-billing",
            "TENANT", 910001L, "invoice:9", OffsetDateTime.parse("2026-12-10T08:00:00Z"), "corr-4", null, null, null,
            payload, 0);
    }
}
