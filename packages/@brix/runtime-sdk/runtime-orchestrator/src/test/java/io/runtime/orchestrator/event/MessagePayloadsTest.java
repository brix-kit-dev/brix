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
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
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

    /** What a subscriber of an earlier minor version declares: fewer members, and primitives, which it requires. */
    record Seen(long tenantId, String orderId, BigDecimal amount, boolean refunded, Status status) {
    }

    record Paid(Status status) {
    }

    record Counted(int attempts, Long total) {
    }

    /** Not a record: Jackson makes the object first, and then sets the members that came. */
    static class Refund {
        public String orderId;
        private boolean refunded;

        public void setRefunded(boolean refunded) {
            this.refunded = refunded;
        }
    }

    record Refunds(List<Refund> refunds) {
    }

    /** Its setter can say that the member did not come; its field cannot. */
    static class RefundBySetter {
        private boolean refunded;

        public void setRefunded(Boolean refunded) {
            this.refunded = refunded;
        }
    }

    /** Nothing sets its field, so the member that came is lost, too. */
    static class RefundUnset {
        public String orderId;
        boolean refunded;
    }

    /** It inherits such a field. */
    static class RefundOfALine extends RefundUnset {
        public String line;
    }

    /** What is transient is no member, except when there is a setter for it, whatever the field is called. */
    static class RefundTransient {
        private transient boolean isRefunded;

        public void setRefunded(boolean refunded) {
            this.isRefunded = refunded;
        }
    }

    /** It has no primitive field, and yet its count is 0 when none came. */
    static class RefundCounted {
        private final AtomicInteger count = new AtomicInteger();

        public void setCount(int count) {
            this.count.set(count);
        }
    }

    /** Not a record, but its constructor takes the primitive: without the member there is no object. */
    static class Attempt {
        static final int LIMIT = 6;
        private final int number;
        private transient int hash;

        @JsonCreator
        Attempt(@JsonProperty("number") int number) {
            this.number = number;
        }
    }

    record Due(LocalDate day, LocalDateTime at, Status status, Boolean refunded) {
    }

    record Sent(OffsetDateTime at) {
    }

    /** Such a class too, whose members can say that they did not come. */
    static class RefundNote {
        public String orderId;
        public Boolean refunded;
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
    void aMemberLeftOutReadsAsNullAndNeverAsAPrimitivesDefault() {
        // Root BRX-RS-MESSAGE-032 item 4 (standard-link plan §11.1, item 16 of the 22).
        assertEquals(new Seen(7L, "o-1", null, false, null),
            MessagePayloads.read("{\"tenantId\":7,\"orderId\":\"o-1\",\"refunded\":false}", Seen.class));
        for (String without : List.of("{\"orderId\":\"o-1\",\"refunded\":false}", "{\"tenantId\":7,\"orderId\":\"o-1\"}",
                "{\"tenantId\":null,\"orderId\":\"o-1\",\"refunded\":false}")) {
            assertThrows(JacksonException.class, () -> MessagePayloads.read(without, Seen.class), without);
            assertThrows(JacksonException.class,
                () -> MessagePayloads.read(MessagePayloads.tree(without), Seen.class), without + " as a tree");
        }
    }

    @Test
    void aClassThatIsFilledMemberByMemberTakesNoPrimitive() {
        // What did not come would stay 0 or false in it (item 16 of the 22, D412). The first message says so.
        for (String json : List.of("{\"orderId\":\"o-1\"}", "{\"orderId\":\"o-1\",\"refunded\":true}")) {
            assertThrows(JacksonException.class, () -> MessagePayloads.read(json, Refund.class), json);
            assertThrows(JacksonException.class,
                () -> MessagePayloads.read(MessagePayloads.tree(json), Refund.class), json + " as a tree");
        }
        assertThrows(JacksonException.class,
            () -> MessagePayloads.read("{\"refunds\":[{\"orderId\":\"o-1\"}]}", Refunds.class), "inside a record");
        assertNull(MessagePayloads.read("{\"orderId\":\"o-1\"}", RefundNote.class).refunded);
        for (Class<?> type : List.of(RefundBySetter.class, RefundUnset.class, RefundOfALine.class,
                RefundTransient.class, RefundCounted.class)) {
            assertThrows(JacksonException.class, () -> MessagePayloads.read("{\"orderId\":\"o-1\"}", type), type.getName());
        }
        assertEquals(3, MessagePayloads.read("{\"number\":3}", Attempt.class).number);
        assertThrows(JacksonException.class, () -> MessagePayloads.read("{}", Attempt.class));
    }

    @Test
    void aValueOfAnotherKindIsRefusedAndNotMadeToFit() {
        // Each read as a value that nobody sent (item 16 of the 22, D412): a date without its time, the days since 1970,
        // the constant at that place, true.
        for (String member : List.of("\"day\":\"2026-12-08T23:30:00Z\"", "\"at\":\"2026-12-08T23:30:00Z\"", "\"day\":20000",
                "\"status\":1", "\"refunded\":5")) {
            assertThrows(JacksonException.class, () -> MessagePayloads.read("{" + member + "}", Due.class), member);
            assertThrows(JacksonException.class,
                () -> MessagePayloads.read(MessagePayloads.tree("{" + member + "}"), Due.class), member + " as a tree");
        }
        assertEquals(new Due(LocalDate.of(2026, 12, 8), LocalDateTime.of(2026, 12, 8, 23, 30), Status.PARTLY_PAID, true),
            MessagePayloads.read("{\"day\":\"2026-12-08\",\"at\":\"2026-12-08T23:30:00\",\"status\":\"PARTLY_PAID\","
                + "\"refunded\":true}", Due.class));
        assertNull(MessagePayloads.read("{\"status\":\"1\"}", Due.class).status(), "a name the enum does not know");
    }

    @Test
    void aDateTimeKeepsTheOffsetItWasSentWith() {
        // In UTC it is the day before (item 16 of the 22, D412).
        Sent sent = new Sent(OffsetDateTime.parse("2026-12-09T08:00:00+09:00"));

        assertEquals(sent, MessagePayloads.read(MessagePayloads.write(sent), Sent.class));
    }

    @Test
    void aNumberWithADecimalPointIsNoInteger() {
        // An integer type kept the 10 of 10.50 (item 16 of the 22, D412).
        assertEquals(new Counted(3, 7L), MessagePayloads.read("{\"attempts\":3,\"total\":7}", Counted.class));
        for (String json : List.of("{\"attempts\":10.50,\"total\":7}", "{\"attempts\":3,\"total\":10.50}")) {
            assertThrows(JacksonException.class, () -> MessagePayloads.read(json, Counted.class), json);
            assertThrows(JacksonException.class,
                () -> MessagePayloads.read(MessagePayloads.tree(json), Counted.class), json + " as a tree");
        }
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
        assertNull(MessagePayloads.read("{\"status\":\"partly_paid\"}", Paid.class).status());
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
