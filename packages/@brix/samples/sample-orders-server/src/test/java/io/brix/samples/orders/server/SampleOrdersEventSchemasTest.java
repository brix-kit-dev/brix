/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.samples.orders.server;

import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Map;

import org.junit.jupiter.api.Test;

import io.brix.samples.orders.api.SampleOrderActivityPayload;
import io.brix.samples.orders.api.SampleOrderEvents;
import io.brix.samples.orders.api.SampleOrderPlacedPayload;
import io.brix.samples.orders.api.SampleOrderQuantityAdjustedPayload;
import io.runtime.orchestrator.event.conformance.EventSchemaContract;

/**
 * The payloads sample-orders publishes match the schemas its manifest names (Kafka design D24): a payload that drifts
 * from its schema fails the build, not the subscribers.
 */
class SampleOrdersEventSchemasTest {

    @Test
    void everyPublishedEventMatchesItsSchema() {
        EventSchemaContract.verify(SampleOrdersPlugin.class, Map.of(
            SampleOrderEvents.PLACED, new SampleOrderPlacedPayload(42L, "1001", "sku-1", 2, 1L),
            SampleOrderEvents.QUANTITY_ADJUSTED, new SampleOrderQuantityAdjustedPayload(42L, "1001", "sku-1", 5, 2L),
            SampleOrderEvents.ACTIVITY, new SampleOrderActivityPayload(42L, "1001", "placed")));
    }

    @Test
    void aDurationOrAPeriodIsTheStringTheCodecWrites() {
        // Standard-link plan D243: the contract types a member by the JSON the codec writes, "PT1M30S" and "P1M" here.
        record Timed(long tenantId, java.time.Duration orderId, java.time.Period activity) {
        }

        EventSchemaContract.verify(SampleOrdersPlugin.class, Map.of(
            SampleOrderEvents.PLACED, new SampleOrderPlacedPayload(42L, "1001", "sku-1", 2, 1L),
            SampleOrderEvents.QUANTITY_ADJUSTED, new SampleOrderQuantityAdjustedPayload(42L, "1001", "sku-1", 5, 2L),
            SampleOrderEvents.ACTIVITY, new Timed(42L, java.time.Duration.ofSeconds(90), java.time.Period.ofMonths(1))));
    }

    @Test
    void anIntegerBeyond64BitsFailsTheBuildAsAHostRefusesIt() {
        // D243: verify checks the sample under the rules a host checks a payload by when it is published; an integer
        // without a format is an int64, as the contract generator types it.
        record Huge(java.math.BigInteger tenantId, String orderId, String activity) {
        }

        AssertionError refused = assertThrows(AssertionError.class, () -> EventSchemaContract.verify(
            SampleOrdersPlugin.class, Map.of(
                SampleOrderEvents.PLACED, new SampleOrderPlacedPayload(42L, "1001", "sku-1", 2, 1L),
                SampleOrderEvents.QUANTITY_ADJUSTED, new SampleOrderQuantityAdjustedPayload(42L, "1001", "sku-1", 5, 2L),
                SampleOrderEvents.ACTIVITY, new Huge(java.math.BigInteger.TWO.pow(64), "1001", "placed"))));
        org.junit.jupiter.api.Assertions.assertTrue(refused.getMessage().contains(
            "payload validates against META-INF/brix/schemas/sample-orders/sample-order-activity/1.0.0.json"),
            refused.getMessage());
    }

    @Test
    void aPayloadTheSchemaDoesNotDescribeFailsTheBuild() {
        record Renamed(long tenantId, String orderId, String product, int quantity, long version) {
        }

        assertThrows(AssertionError.class, () -> EventSchemaContract.verify(SampleOrdersPlugin.class, Map.of(
            SampleOrderEvents.PLACED, new Renamed(42L, "1001", "sku-1", 2, 1L),
            // Every other event is right, so the rename alone fails it.
            SampleOrderEvents.QUANTITY_ADJUSTED, new SampleOrderQuantityAdjustedPayload(42L, "1001", "sku-1", 5, 2L),
            SampleOrderEvents.ACTIVITY, new SampleOrderActivityPayload(42L, "1001", "placed"))));
    }
}
