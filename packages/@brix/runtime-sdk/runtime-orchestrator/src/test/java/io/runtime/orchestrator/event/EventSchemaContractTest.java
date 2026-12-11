/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.event;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.Test;

import io.runtime.orchestrator.event.conformance.EventSchemaContract;
import io.runtime.orchestrator.event.conformance.PayloadVectors;

/**
 * The build check validates a sample payload as the outbox writes it (Kafka design D24; standard-link plan D233,
 * D234).
 */
class EventSchemaContractTest {

    /** The schema of the payload vector, as the contract subset spells it: an optional property has its plain type. */
    private static final String CHARGE_SCHEMA = """
        {
          "$schema": "https://json-schema.org/draft/2020-12/schema",
          "$id": "brix://schemas/conformance/charge/1.0.0",
          "type": "object",
          "additionalProperties": false,
          "required": ["tenantId", "orderId", "amount", "paidAt", "dueDate", "status", "refunded", "items", "line"],
          "properties": {
            "tenantId": { "type": "integer", "format": "int64" },
            "orderId": { "type": "string" },
            "attempts": { "type": "integer", "format": "int32" },
            "amount": { "type": "number" },
            "paidAt": { "type": "string", "format": "date-time" },
            "dueDate": { "type": "string", "format": "date" },
            "status": { "type": "string", "enum": ["PAID", "PARTLY_PAID"] },
            "refunded": { "type": "boolean" },
            "items": { "type": "array", "items": { "type": "integer", "format": "int64" } },
            "line": {
              "type": "object",
              "additionalProperties": false,
              "required": ["sku", "count"],
              "properties": {
                "sku": { "type": "string" },
                "count": { "type": "integer", "format": "int32" }
              }
            },
            "note": { "type": "string" }
          }
        }
        """;

    /** A payload with a type outside the contract subset, which the codec writes without an offset. */
    record Local(java.time.LocalDateTime paidAt) {
    }

    record Counted(long count) {
    }

    record Measured(double value) {
    }

    @Test
    void thePayloadVectorValidatesAgainstItsSchemaAsTheOutboxWritesIt() {
        assertEquals(List.of(), EventSchemaContract.errors(MessagePayloads.tree(CHARGE_SCHEMA), PayloadVectors.CHARGE),
            "the null note is left out, and every other member has its schema's type");
    }

    @Test
    void theContractChecksFormatsAndIntegerRangesAsAHostDoesAtPublish() {
        // D243: the build-time contract uses the platform's payload validator, so it fails what a host refuses.
        String dated = "{\"type\":\"object\",\"properties\":{\"paidAt\":{\"type\":\"string\",\"format\":\"date-time\"}}}";
        assertEquals(List.of("format"), keywords(dated, new Local(java.time.LocalDateTime.of(2026, 12, 10, 12, 0))),
            "a LocalDateTime is written without an offset");
        String counted = "{\"type\":\"object\",\"properties\":{\"count\":{\"type\":\"integer\",\"format\":\"int32\"}}}";
        assertEquals(List.of("format"), keywords(counted, new Counted(3_000_000_000L)));
        assertEquals(List.of(), keywords(counted, new Counted(Integer.MAX_VALUE)));
        String unformatted = "{\"type\":\"object\",\"properties\":{\"count\":{\"type\":\"integer\"}}}";
        assertEquals(List.of(), keywords(unformatted, new Counted(Long.MAX_VALUE)), "an int64 by default");
    }

    @Test
    void aDoubleIsTheNumberItIsWrittenAsAndNotANumberIsRefused() {
        // D243: the JSON decides. The codec writes NaN and the infinities as strings, which a number refuses.
        String measured = "{\"type\":\"object\",\"properties\":{\"value\":{\"type\":\"number\"}}}";
        assertEquals(List.of(), keywords(measured, new Measured(0.1)));
        assertEquals(List.of(), keywords(measured, new Measured(1e300)));
        assertEquals(List.of("type"), keywords(measured, new Measured(Double.NaN)));
        assertEquals(List.of("type"), keywords(measured, new Measured(Double.POSITIVE_INFINITY)));
    }

    private static List<String> keywords(String schema, Object payload) {
        return EventSchemaContract.errors(MessagePayloads.tree(schema), payload).stream()
            .map(com.networknt.schema.Error::getKeyword)
            .toList();
    }
}
