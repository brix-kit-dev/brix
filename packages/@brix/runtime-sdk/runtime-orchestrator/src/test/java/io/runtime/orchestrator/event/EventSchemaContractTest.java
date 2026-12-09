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

    @Test
    void thePayloadVectorValidatesAgainstItsSchemaAsTheOutboxWritesIt() {
        assertEquals(List.of(), EventSchemaContract.errors(MessagePayloads.tree(CHARGE_SCHEMA), PayloadVectors.CHARGE),
            "the null note is left out, and every other member has its schema's type");
    }
}
