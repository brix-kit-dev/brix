/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.bootstrap;

import java.io.DataInput;
import java.io.IOException;
import java.io.InputStream;
import java.io.PushbackInputStream;
import java.io.Reader;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CoderResult;
import java.nio.charset.StandardCharsets;

import tools.jackson.core.exc.JacksonIOException;
import tools.jackson.core.io.IOContext;
import tools.jackson.core.io.InputDecorator;

/**
 * Has Jackson refuse a text whose bytes are not the UTF-8 they should be (standard-link plan §11.1, point 4c of the
 * 22). Jackson's own decoder does so, but it is the one with the table of names that
 * {@link RequestBodyAutoConfiguration} does without. Without it Jackson takes the JDK's, which puts U+FFFD in the place
 * of what it cannot read: the words of a caller that sends another charset would be lost, and what took their place
 * stored.
 *
 * <p>A text in UTF-16 or UTF-32, which Jackson knows by its first bytes, passes unchecked.</p>
 */
final class StrictUtf8 extends InputDecorator {

    private static final long serialVersionUID = 1L;

    @Override
    public InputStream decorate(IOContext context, byte[] text, int offset, int length) {
        if (!otherUnicode(text, offset, length)) {
            try {
                check(StandardCharsets.UTF_8.newDecoder(), ByteBuffer.wrap(text, offset, length), room(), true);
            } catch (CharacterCodingException broken) {
                throw JacksonIOException.construct(broken);
            }
        }
        // None: Jackson reads the array itself.
        return null;
    }

    @Override
    public InputStream decorate(IOContext context, InputStream text) {
        try {
            PushbackInputStream whole = new PushbackInputStream(text, 2);
            byte[] start = whole.readNBytes(2);
            whole.unread(start);
            return otherUnicode(start, 0, start.length) ? whole : new Checked(whole);
        } catch (IOException unreadable) {
            throw JacksonIOException.construct(unreadable);
        }
    }

    /** Jackson reads this one with its own decoder, which refuses such a text itself. */
    @Override
    public DataInput decorate(IOContext context, DataInput text) {
        return text;
    }

    @Override
    public Reader decorate(IOContext context, Reader text) {
        return text;
    }

    /** Whether a text begins with a byte order mark of UTF-16 or UTF-32, or with a zero among its first two bytes. */
    private static boolean otherUnicode(byte[] text, int offset, int length) {
        if (length < 2) {
            return false;
        }
        int first = text[offset] & 0xFF;
        int second = text[offset + 1] & 0xFF;
        return first == 0 || second == 0 || first == 0xFE && second == 0xFF || first == 0xFF && second == 0xFE;
    }

    /** Leaves the start of a character whose rest has not come in {@code bytes}, unless they are the {@code last}. */
    private static void check(CharsetDecoder utf8, ByteBuffer bytes, CharBuffer room, boolean last)
            throws CharacterCodingException {
        CoderResult result;
        do {
            result = utf8.decode(bytes, room.clear(), last);
        } while (result.isOverflow());
        if (result.isError()) {
            result.throwException();
        }
    }

    /** Room for characters that nobody reads. */
    private static CharBuffer room() {
        return CharBuffer.allocate(1024);
    }

    /** A text that is checked while it is read. */
    private static final class Checked extends InputStream {

        private final InputStream text;
        private final CharsetDecoder utf8 = StandardCharsets.UTF_8.newDecoder();
        private final ByteBuffer unchecked = ByteBuffer.allocate(8192);
        private final CharBuffer room = room();

        Checked(InputStream text) {
            this.text = text;
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            return read(one, 0, 1) < 0 ? -1 : one[0] & 0xFF;
        }

        @Override
        public int read(byte[] into, int offset, int length) throws IOException {
            int count = text.read(into, offset, Math.min(length, unchecked.remaining()));
            unchecked.put(into, offset, Math.max(count, 0)).flip();
            check(utf8, unchecked, room, count < 0);
            unchecked.compact();
            return count;
        }

        @Override
        public void close() throws IOException {
            text.close();
        }
    }
}
