/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.event;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.Test;

import tools.jackson.core.JacksonException;

/**
 * The size limit of an event's or a command's payload (standard-link plan D242; RFC-019 draft MESSAGE-034 items 1 and
 * 4).
 */
class PayloadLimitTest {

    /** A payload of one text: {@code {"text":"..."}} takes 11 bytes around it. */
    record Note(String text) {
    }

    /** A payload of numbers: {@code {"values":[...]}} takes 13 bytes around them. */
    record Readings(List<Double> values) {
    }

    /** A payload of one decimal. */
    record Amount(BigDecimal value) {
    }

    @Test
    void theLimitIs256KiB() {
        assertEquals(262_144, PayloadLimit.MAX_BYTES);
    }

    @Test
    void aTextIsCountedInUtf8Bytes() {
        assertEquals(0, PayloadLimit.utf8Bytes(""));
        assertEquals(1, PayloadLimit.utf8Bytes("a"));
        assertEquals(2, PayloadLimit.utf8Bytes("é"));
        assertEquals(3, PayloadLimit.utf8Bytes("汉"));
        assertEquals(4, PayloadLimit.utf8Bytes("😀"), "a pair of surrogates is one character of four bytes");
        String mixed = "a\u007f\u0080߿ࠀ汉￿😀􏿿";
        assertEquals(mixed.getBytes(StandardCharsets.UTF_8).length, PayloadLimit.utf8Bytes(mixed));
        // No encoder writes an unpaired surrogate as itself; the replacement character it may become takes three bytes.
        assertEquals(3, PayloadLimit.utf8Bytes("\ud83d"));
        assertEquals(3, PayloadLimit.utf8Bytes("\ude00"));
        assertEquals(4, PayloadLimit.utf8Bytes("\ud83da"));
    }

    @Test
    void aPayloadOfExactlyTheLimitIsWithinItAndOneByteMoreIsOver() {
        String exactly = MessagePayloads.write(new Note("a".repeat(PayloadLimit.MAX_BYTES - 11)));

        PayloadLimit.Measured measured = PayloadLimit.measure(exactly);

        assertEquals(PayloadLimit.MAX_BYTES, measured.bytes());
        assertFalse(measured.exceeds());
        assertEquals(MessagePayloads.tree(exactly), measured.tree(), "the tree its schema is checked against");

        String oneByteMore = MessagePayloads.write(new Note("a".repeat(PayloadLimit.MAX_BYTES - 12) + "é"));
        assertEquals(PayloadLimit.MAX_BYTES, oneByteMore.length(), "as many characters, one of them of two bytes");

        PayloadLimit.Measured over = PayloadLimit.measure(oneByteMore);

        assertEquals(PayloadLimit.MAX_BYTES + 1, over.bytes(), "counted in bytes, not in characters");
        assertTrue(over.exceeds());
        assertNull(over.tree(), "not read once it is over as written");
    }

    @Test
    void aPayloadIsMeasuredAsTheTransportsCarryItWithEveryNumberInPlainNotation() {
        // Java writes 1.0E300 with an exponent, in 7 bytes; the Kafka envelope carries its 301 digits (MESSAGE-034
        // item 4), so 900 of them are small as written and over the limit as carried.
        String written = MessagePayloads.write(new Readings(Collections.nCopies(900, 1.0E300)));
        assertEquals(13 + 900 * 7 + 899, PayloadLimit.utf8Bytes(written), "as written");

        PayloadLimit.Measured measured = PayloadLimit.measure(written);

        assertEquals(13 + 900 * 301 + 899, measured.bytes(), "as carried");
        assertTrue(measured.exceeds());
        assertEquals(MessagePayloads.write(MessagePayloads.tree(written)).length(), measured.bytes(),
            "what the envelope writes for it");
    }

    @Test
    void aPayloadThatDoesNotReadBackCannotBeMeasuredAsCarried() {
        // The codec writes a number of any length; its reader, and so every subscriber, takes 1,000 digits at most.
        String written = MessagePayloads.write(new Amount(new BigDecimal("1E+1000")));
        assertEquals(1_001 + 10, PayloadLimit.utf8Bytes(written), "{\"value\":...} around 1,001 digits");

        assertThrows(JacksonException.class, () -> PayloadLimit.measure(written));
    }
}
