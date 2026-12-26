/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.bootstrap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayInputStream;
import java.io.DataInput;
import java.io.DataInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.util.HexFormat;
import java.util.List;

import org.junit.jupiter.api.Test;

import tools.jackson.core.JacksonException;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.json.JsonMapper;

/** What the host's mapper takes for UTF-8 once it keeps no names (standard-link plan §11.1, point 4c of the 22). */
class StrictUtf8Test {

    private static final JsonMapper JSON =
        JsonMapper.builder(RequestBodyAutoConfiguration.keepNoNames(JsonFactory.builder()).build()).build();

    @Test
    void utf8ReadsAsItIsHoweverItsBytesCome() {
        // Characters of one to four bytes, more of them than are checked at once, begun at each of four places.
        String words = "aé张😀".repeat(3_000);
        for (String text : List.of("", words, "a" + words, "aa" + words, "aaa" + words)) {
            byte[] json = JSON.writeValueAsBytes(text);
            assertEquals(text, JSON.readValue(json, String.class));
            for (int most : List.of(1, 7, Integer.MAX_VALUE)) {
                assertEquals(text, JSON.readValue(coming(json, most), String.class), most + " bytes at a time");
            }
        }
    }

    @Test
    void whatIsNotUtf8IsRefused() {
        // GBK, a byte that continues nothing, a NUL in two bytes, half a surrogate pair, and a character cut short.
        for (String broken : List.of("22d5c5c8fd22", "228022", "22c08022", "22eda08022", "226122e5bc")) {
            byte[] json = HexFormat.of().parseHex(broken);
            refused(broken, assertThrows(JacksonException.class, () -> JSON.readTree(json), broken));
            for (int most : List.of(1, Integer.MAX_VALUE)) {
                refused(broken, assertThrows(JacksonException.class, () -> JSON.readTree(coming(json, most)), broken));
            }
        }
    }

    @Test
    void utf16AndUtf32ReadAsBeforeWithTheirByteOrderMarkOrWithout() {
        // Two characters whose bytes are no UTF-8 in any of them.
        for (String charset : List.of("UTF-16BE", "UTF-16LE", "UTF-32BE", "UTF-32LE")) {
            for (String mark : List.of("", "\uFEFF")) {
                byte[] json = (mark + "{\"name\":\"请é\"}").getBytes(Charset.forName(charset));
                assertEquals("请é", JSON.readTree(json).get("name").asString(), charset);
                assertEquals("请é", JSON.readTree(coming(json, 1)).get("name").asString(), charset);
            }
        }
    }

    @Test
    void whatEndsTheReadingStaysItsCause() {
        // By the cause the host tells a Spring controller's body that is too long, or late, from one that is no JSON.
        for (int read : List.of(0, 1, 2, 9)) {
            IOException end = new IOException("too long, or late");
            InputStream body = new InputStream() {
                private int left = read;

                @Override
                public int read() throws IOException {
                    if (left == 0) {
                        throw end;
                    }
                    left--;
                    return ' ';
                }
            };
            JacksonException ended = assertThrows(JacksonException.class, () -> JSON.readTree(body));
            assertSame(end, ended.getCause(), "after " + read + " bytes");
        }
    }

    @Test
    void aDataInputReadsAsBefore() {
        assertEquals("张三", JSON.readValue((DataInput) new DataInputStream(new ByteArrayInputStream(
            JSON.writeValueAsBytes("张三"))), String.class));
    }

    private static void refused(String text, JacksonException refusal) {
        assertInstanceOf(CharacterCodingException.class, refusal.getCause(), text);
    }

    /** The bytes, {@code most} at a time. */
    private static InputStream coming(byte[] bytes, int most) {
        return new FilterInputStream(new ByteArrayInputStream(bytes)) {
            @Override
            public int read(byte[] into, int offset, int length) throws IOException {
                return super.read(into, offset, Math.min(length, most));
            }
        };
    }
}
