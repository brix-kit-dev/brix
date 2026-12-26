/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.event;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import io.runtime.orchestrator.event.conformance.PayloadVectors;
import io.runtime.orchestrator.event.conformance.PayloadVectors.Charge;
import io.runtime.orchestrator.event.conformance.PayloadVectors.Decimal;
import io.runtime.orchestrator.event.conformance.PayloadVectors.Status;

/**
 * The platform's payload codec writes and reads the format of standard-link plan D231 and D232, and a published enum
 * is open (root BRX-RS-CAP-021; standard-link plan L5.3).
 */
class MessagePayloadsTest {

    enum Shipping {
        PLACED, SHIPPED
    }

    record Tracked(String orderId, Shipping status) {
    }

    record Required(String orderId, Shipping status) {
        Required {
            Objects.requireNonNull(status, "status must not be null");
        }
    }

    /** What a subscriber of an earlier minor version declares: fewer members, and a primitive it requires. */
    record Seen(long tenantId, String orderId, BigDecimal amount, boolean refunded, Status status) {
    }

    record Amount(BigDecimal amount) {
    }

    record Untyped(Object amount) {
    }

    record Noted(String orderId, Optional<String> note) {
    }

    record WithLines(String orderId, Map<String, Optional<String>> lines) {
    }

    @Test
    void thePayloadIsWrittenAsTheVectorByteForByte() {
        assertEquals(PayloadVectors.CHARGE_JSON, MessagePayloads.write(PayloadVectors.CHARGE));
    }

    @Test
    void theVectorIsReadBackAsThePayloadWhateverTheOrderSpacesAndEscapes() {
        assertEquals(PayloadVectors.CHARGE, MessagePayloads.read(PayloadVectors.CHARGE_JSON, Charge.class));
        assertEquals(PayloadVectors.CHARGE, MessagePayloads.read(PayloadVectors.CHARGE_REWRITTEN, Charge.class));
        assertEquals(PayloadVectors.CHARGE,
            MessagePayloads.read(MessagePayloads.tree(PayloadVectors.CHARGE_REWRITTEN), Charge.class));
        assertEquals(MessagePayloads.tree(PayloadVectors.CHARGE_JSON),
            MessagePayloads.tree(PayloadVectors.CHARGE_REWRITTEN), "the same JSON value");
    }

    @Test
    void aDecimalKeepsItsScaleAndEveryDigitInPlainNotation() {
        for (Decimal decimal : PayloadVectors.DECIMALS) {
            String json = "{\"amount\":" + decimal.json() + "}";
            assertEquals(json, MessagePayloads.write(new Amount(decimal.value())), decimal.value() + " is written");
            assertEquals(new Amount(new BigDecimal(decimal.json())), MessagePayloads.read(json, Amount.class),
                decimal.json() + " is read from the JSON");
            assertEquals(new Amount(new BigDecimal(decimal.json())),
                MessagePayloads.read(MessagePayloads.tree(json), Amount.class), decimal.json() + " is read from a tree");
            assertEquals(json, MessagePayloads.write(MessagePayloads.tree(json)), decimal.json() + " survives a tree");
            assertEquals(decimal.json(), String.valueOf(MessagePayloads.read(json, Untyped.class).amount()),
                decimal.json() + " is exact in an untyped member");
        }
    }

    @Test
    void aMemberWhoseValueIsNullIsLeftOutOfARecordAMapAndATree() {
        assertEquals("{\"orderId\":\"o-1\"}", MessagePayloads.write(new Tracked("o-1", null)));
        assertEquals("{\"orderId\":\"o-1\"}", MessagePayloads.write(new Noted("o-1", Optional.empty())));
        assertEquals("{\"orderId\":\"o-1\",\"note\":\"n\"}", MessagePayloads.write(new Noted("o-1", Optional.of("n"))));
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("orderId", "o-1");
        map.put("note", null);
        assertEquals("{\"orderId\":\"o-1\"}", MessagePayloads.write(map));
        // D243: a map's empty Optional too, as a record's; a present one is its value.
        map.put("note", Optional.empty());
        map.put("tag", Optional.of("t"));
        assertEquals("{\"orderId\":\"o-1\",\"tag\":\"t\"}", MessagePayloads.write(map));
        Map<String, Optional<String>> typed = new LinkedHashMap<>();
        typed.put("note", Optional.empty());
        typed.put("tag", Optional.of("t"));
        assertEquals("{\"tag\":\"t\"}", MessagePayloads.write(typed));
        assertEquals("{\"orderId\":\"o-1\",\"lines\":{\"tag\":\"t\"}}",
            MessagePayloads.write(new WithLines("o-1", typed)), "a map inside a record");
        ObjectNode tree = JsonNodeFactory.instance.objectNode().put("orderId", "o-1");
        tree.putNull("note");
        assertEquals("{\"orderId\":\"o-1\"}", MessagePayloads.write(tree));
        List<String> elements = new ArrayList<>();
        elements.add("a");
        elements.add(null);
        assertEquals("[\"a\",null]", MessagePayloads.write(elements), "an array keeps its positions");
    }

    @Test
    void aMemberLeftOutReadsAsNullAndAMissingPrimitiveAsItsDefault() {
        assertEquals(new Seen(0L, "o-1", null, false, null), MessagePayloads.read("{\"orderId\":\"o-1\"}", Seen.class));
    }

    @Test
    void aMemberTheTypeDoesNotKnowIsIgnored() {
        Seen seen = MessagePayloads.read(PayloadVectors.CHARGE_JSON, Seen.class);

        assertEquals(new Seen(1034986858917924864L, "订单-1001 café", new BigDecimal("10.50"), false,
            Status.PARTLY_PAID), seen);
    }

    @Test
    void anEnumIsWrittenAndReadByItsNameNeverItsToString() {
        assertFalse(Status.PARTLY_PAID.name().equals(Status.PARTLY_PAID.toString()));
        assertEquals("[\"PARTLY_PAID\"]", MessagePayloads.write(List.of(Status.PARTLY_PAID)));
        assertNull(MessagePayloads.read("{\"status\":\"partly_paid\"}", Seen.class).status());
    }

    @Test
    void aKnownValueIsRead() {
        assertEquals(new Tracked("o-1", Shipping.SHIPPED),
            MessagePayloads.read("{\"orderId\":\"o-1\",\"status\":\"SHIPPED\"}", Tracked.class));
    }

    @Test
    void aValueANewerMinorAddedLeavesAnOptionalPropertyEmpty() {
        Tracked read = MessagePayloads.read("{\"orderId\":\"o-1\",\"status\":\"CANCELLED\"}", Tracked.class);

        assertEquals("o-1", read.orderId());
        assertNull(read.status());
    }

    @Test
    void aValueANewerMinorAddedMakesAPayloadThatRequiresThePropertyInvalid() {
        assertThrows(JacksonException.class,
            () -> MessagePayloads.read("{\"orderId\":\"o-1\",\"status\":\"CANCELLED\"}", Required.class));
        assertThrows(JacksonException.class, () -> MessagePayloads.read(
            MessagePayloads.tree("{\"orderId\":\"o-1\",\"status\":\"CANCELLED\"}"), Required.class));
    }

    @Test
    void aPayloadThatIsNotTheTypesIsInvalid() {
        assertThrows(JacksonException.class, () -> MessagePayloads.read("{\"items\":7}", Charge.class),
            "a single value is not an array");
        assertThrows(JacksonException.class, () -> MessagePayloads.read("{\"orderId\":", Tracked.class));
        JsonNode tree = MessagePayloads.tree("{\"amount\":\"ten\"}");
        assertThrows(JacksonException.class, () -> MessagePayloads.read(tree, Amount.class));
    }

    @Test
    void itKeepsNoNameItHasRead() {
        // A payload may hold names that a caller chose; from the table of its names Jackson would give the same String.
        assertNotSame(MessagePayloads.tree("{\"named\":0}").propertyNames().iterator().next(),
            MessagePayloads.tree("{\"named\":0}").propertyNames().iterator().next());
    }
}
