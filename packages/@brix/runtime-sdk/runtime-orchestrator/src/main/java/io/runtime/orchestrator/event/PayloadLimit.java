/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.event;

import tools.jackson.databind.JsonNode;

/**
 * The size limit of an event's or a command's payload: at most 262,144 UTF-8 bytes (256 KiB), the same on every host
 * and transport and not configurable (root BRX-RS-CAP-005; standard-link plan D242; RFC-019 draft MESSAGE-034).
 *
 * <p>A payload is measured as the platform's codec writes it ({@link MessagePayloads#write(Object)}) and, when that
 * is within the limit, as the transports carry it: the codec's tree of it, written again, which is what the Kafka
 * envelope holds. The two are the same but for a {@code double} or {@code float} that Java writes with an exponent,
 * because the tree writes every number in plain notation: {@code 1.0E300} takes 7 bytes as written and 301 as carried.
 * A payload over the limit either way is refused, so each transport and its parking can carry and replay every payload
 * the runtime accepts.</p>
 *
 * @author Runtime SDK Team
 * @since 3.3.0
 */
public final class PayloadLimit {

    /** The most UTF-8 bytes a payload takes: 256 KiB. */
    public static final int MAX_BYTES = 262_144;

    private PayloadLimit() {
    }

    /**
     * Measures a payload as written and, when that is within the limit, as carried.
     *
     * @param json the payload as the codec writes it
     * @return the measure
     * @throws tools.jackson.core.JacksonException when the payload does not read back: it is not JSON, or it holds a
     *     number of more than 1,000 digits, which the codec writes and does not read
     */
    public static Measured measure(String json) {
        long written = utf8Bytes(json);
        if (written > MAX_BYTES) {
            return new Measured(written, null);
        }
        JsonNode tree = MessagePayloads.tree(json);
        return new Measured(utf8Bytes(MessagePayloads.write(tree)), tree);
    }

    /**
     * Counts the UTF-8 bytes of a text without encoding it. An unpaired surrogate, which no encoder writes as itself,
     * counts three bytes, the most it takes: as the replacement character.
     *
     * @param text the text
     * @return its UTF-8 bytes
     */
    static long utf8Bytes(CharSequence text) {
        long bytes = 0;
        int length = text.length();
        for (int i = 0; i < length; i++) {
            char c = text.charAt(i);
            if (c < 0x80) {
                bytes += 1;
            } else if (c < 0x800) {
                bytes += 2;
            } else if (Character.isHighSurrogate(c) && i + 1 < length && Character.isLowSurrogate(text.charAt(i + 1))) {
                bytes += 4;
                i++;
            } else {
                bytes += 3;
            }
        }
        return bytes;
    }

    /**
     * A measured payload.
     *
     * @param bytes its UTF-8 bytes as written when they are over the limit, otherwise as carried
     * @param tree the payload's tree, as {@link MessagePayloads#tree(String)} reads it; {@code null} when the payload
     *     was over the limit as written and was not read
     */
    public record Measured(long bytes, JsonNode tree) {

        /**
         * Says whether the payload is over the limit.
         *
         * @return true when it takes more than {@link #MAX_BYTES}
         */
        public boolean exceeds() {
            return bytes > MAX_BYTES;
        }
    }
}
