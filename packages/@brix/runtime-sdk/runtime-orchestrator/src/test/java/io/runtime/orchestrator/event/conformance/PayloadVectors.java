/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.event.conformance;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;

/**
 * The payload vectors the platform's payload format is checked against wherever a payload is written, carried or
 * read (standard-link plan D231, D232, D234; root BRX-RS-CAP-010): a payload of every type the contract subset
 * generates, with an optional property left null, the JSON the platform writes for it, and decimals.
 */
public final class PayloadVectors {

    /** An enum whose {@code toString()} is not its name, as a hand-written one may be: the format uses the name. */
    public enum Status {
        PAID, PARTLY_PAID;

        @Override
        public String toString() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /**
     * A nested object.
     *
     * @param sku the item
     * @param count how many
     */
    public record Line(String sku, int count) {
    }

    /**
     * A payload of every type of the contract subset: int64 and int32 integers, a string, a number, a date-time,
     * a date, an enum, a boolean, an array and an object, and an optional string.
     *
     * @param tenantId an int64 above 2^53, as the platform's ids are
     * @param orderId a string with characters outside ASCII
     * @param attempts an int32
     * @param amount a number with a trailing zero
     * @param paidAt a date-time with microseconds
     * @param dueDate a date
     * @param status an enum
     * @param refunded false, a primitive's default
     * @param items an array of one element
     * @param line an object
     * @param note an optional property, here null
     */
    public record Charge(long tenantId, String orderId, Integer attempts, BigDecimal amount, Instant paidAt,
            LocalDate dueDate, Status status, boolean refunded, List<Long> items, Line line, String note) {
    }

    /** The payload. */
    public static final Charge CHARGE = new Charge(1034986858917924864L, "订单-1001 café", 3, new BigDecimal("10.50"),
        Instant.parse("2026-12-08T11:30:16.123456Z"), LocalDate.of(2026, 12, 31), Status.PARTLY_PAID, false,
        List.of(7L), new Line("sku-1", 2), null);

    /** The JSON the platform writes for {@link #CHARGE}, byte for byte: {@code note} is left out (D232). */
    public static final String CHARGE_JSON = "{\"tenantId\":1034986858917924864,\"orderId\":\"订单-1001 café\","
        + "\"attempts\":3,\"amount\":10.50,\"paidAt\":\"2026-12-08T11:30:16.123456Z\",\"dueDate\":\"2026-12-31\","
        + "\"status\":\"PARTLY_PAID\",\"refunded\":false,\"items\":[7],\"line\":{\"sku\":\"sku-1\",\"count\":2}}";

    /**
     * The same value as PostgreSQL's JSONB gives it back, with an escape another writer may use: the members
     * reordered, spaces added and {@code é} escaped. Only the value is the format (D231).
     */
    public static final String CHARGE_REWRITTEN = "{\"line\": {\"sku\": \"sku-1\", \"count\": 2}, \"items\": [7],"
        + " \"amount\": 10.50, \"paidAt\": \"2026-12-08T11:30:16.123456Z\", \"status\": \"PARTLY_PAID\","
        + " \"dueDate\": \"2026-12-31\", \"orderId\": \"订单-1001 caf\\u00e9\", \"attempts\": 3,"
        + " \"refunded\": false, \"tenantId\": 1034986858917924864}";

    /**
     * A decimal and the JSON number the platform writes for it.
     *
     * @param value the decimal
     * @param json its JSON
     */
    public record Decimal(BigDecimal value, String json) {
    }

    /** Decimals keep their scale and every digit, in plain notation (D231). */
    public static final List<Decimal> DECIMALS = List.of(
        new Decimal(new BigDecimal("10.50"), "10.50"),
        new Decimal(new BigDecimal("12345678901234567890.123456789"), "12345678901234567890.123456789"),
        new Decimal(new BigDecimal("1E+3"), "1000"));

    private PayloadVectors() {
    }
}
