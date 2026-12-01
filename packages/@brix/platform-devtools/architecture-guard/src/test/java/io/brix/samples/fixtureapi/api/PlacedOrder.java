/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.samples.fixtureapi.api;

import io.runtime.sdk.query.ContractSchema;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * An api module's contract type as the contract generator writes it: a record over JDK types with its schema's mark,
 * its nested enum and record, checking its values when it is made.
 *
 * @param id the order
 * @param lines what was ordered
 * @param status where the order stands
 * @param placedAt when it was placed
 */
@ContractSchema("brix://schemas/fixtureapi/placed-order/1.0.0")
public record PlacedOrder(String id, List<Line> lines, Status status, Instant placedAt) {

    /**
     * Checks the values and copies the lines.
     */
    public PlacedOrder {
        Objects.requireNonNull(id, "id must not be null");
        lines = List.copyOf(lines);
    }

    /** Where an order stands. */
    public enum Status {
        /** Placed, not shipped. */
        PLACED
    }

    /**
     * One line of an order.
     *
     * @param sku what
     * @param quantity how many
     */
    public record Line(String sku, int quantity) {
    }
}
