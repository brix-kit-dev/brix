/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.event;

import java.util.regex.Pattern;

import com.networknt.schema.regex.RegularExpression;
import com.networknt.schema.regex.RegularExpressionFactory;
import com.networknt.schema.regex.RegularExpressions;

import io.runtime.orchestrator.invocation.RunningCall;

/**
 * How the platform's validators read a schema's regular expressions, such as a {@code pattern}: JSON Schema reads them
 * in the dialect of ECMA-262 (JSON Schema 2020-12 core, section 6.4). The library compiles them with
 * {@link java.util.regex.Pattern}, where {@code \s} is only the six ASCII white-space characters. Here {@code \s} is
 * ECMA-262's white space and line terminators: tab, vertical tab, form feed, U+FEFF, every Unicode space separator
 * (such as U+0020, U+00A0 and U+3000) and LF, CR, U+2028 and U+2029; {@code \S} is any other character (convergence
 * list point 45k-4c). {@code "pattern": "\\S"} so refuses a value of full-width spaces, as every validator that reads
 * the pattern the JSON Schema way does. The rest of a regular expression reads as the library reads it.
 *
 * <p>A pattern reads no longer than the call it reads for has time ({@link RunningCall#over}), and then fails with
 * {@link SchemaTimeoutException}. {@code Pattern} tries one way through a value after the other, and in a long value a
 * pattern such as {@code ^\S+@\S+\.\S+$} finds so many that it would hold its thread for good (standard-link plan
 * point 4g of the 22).</p>
 *
 * @author Runtime SDK Team
 * @since 3.3.0
 */
public final class SchemaPatterns implements RegularExpressionFactory {

    /** The factory: it keeps no state. */
    public static final SchemaPatterns INSTANCE = new SchemaPatterns();

    /** ECMA-262's WhiteSpace and LineTerminator, as the members of a {@link java.util.regex.Pattern} class. */
    private static final String WHITE_SPACE = "\\t\\n\\x0B\\f\\r\\uFEFF\\u2028\\u2029\\p{Zs}";

    private SchemaPatterns() {
    }

    @Override
    public RegularExpression getRegularExpression(String regex) {
        // As the library's own factory compiles it; that one reads nothing but a String.
        Pattern pattern = Pattern.compile(RegularExpressions.replaceLongformCharacterProperties(
            RegularExpressions.replaceDollarAnchors(java(regex))));
        return value -> pattern.matcher(new Timed(value, regex)).find();
    }

    /**
     * Writes each {@code \s} and {@code \S} of an ECMA-262 regular expression as a class; every other character and
     * escape, such as an escaped backslash before an {@code s}, stays as it is. The class is written whole, so it means
     * the same inside another class, which {@link java.util.regex.Pattern} reads as a union: {@code [^\s@]} is neither
     * white space nor {@code @}.
     *
     * @param regex the regular expression as the schema writes it
     * @return the regular expression as {@link java.util.regex.Pattern} reads it alike
     */
    private static String java(String regex) {
        StringBuilder java = new StringBuilder(regex.length());
        for (int i = 0; i < regex.length(); i++) {
            char c = regex.charAt(i);
            if (c != '\\' || i + 1 == regex.length()) {
                java.append(c);
                continue;
            }
            char escaped = regex.charAt(++i);
            switch (escaped) {
                case 's' -> java.append('[').append(WHITE_SPACE).append(']');
                case 'S' -> java.append("[^").append(WHITE_SPACE).append(']');
                default -> java.append(c).append(escaped);
            }
        }
        return java.toString();
    }

    /** A value that asks now and then, as it is read, whether the call still has time. */
    private static final class Timed implements CharSequence {

        /** Some tenth of a millisecond. */
        private static final int READS_BETWEEN = 1 << 16;

        private final String value;
        private final String regex;
        private int reads;

        private Timed(String value, String regex) {
            this.value = value;
            this.regex = regex;
        }

        @Override
        public char charAt(int index) {
            if (reads++ % READS_BETWEEN == 0 && RunningCall.over()) {
                throw new SchemaTimeoutException("pattern " + regex);
            }
            return value.charAt(index);
        }

        @Override
        public int length() {
            return value.length();
        }

        @Override
        public CharSequence subSequence(int start, int end) {
            return value.subSequence(start, end);
        }

        @Override
        public String toString() {
            return value;
        }
    }
}
