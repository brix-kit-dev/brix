/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.endpoint;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectReader;

/**
 * The numbers of an endpoint's JSON, as the client wrote them (root BRX-RS-MANIFEST-022; standard-link plan queue
 * item 7, D123, D124).
 *
 * <p>A decimal reads into a {@link BigDecimal} with every digit; it is never rounded to a {@code double}. An exponent
 * cannot make a number longer than the host's parser takes it written out: {@code 1e999999999} is eleven characters,
 * but a billion digits for the request fingerprint to write and for a schema's {@code multipleOf} to divide. Nor do the
 * exponents of a request, however many numbers it has, stand for more than {@value #MOST_ZEROS} zeros in all
 * (standard-link plan point 4g of the 22).</p>
 */
final class EndpointNumbers {

    /** The rule such a number breaks: it is no number the platform takes. */
    private static final String RULE = "type";

    /** How many zeros the exponents of a request stand for in all: as many as a body has bytes by default. */
    private static final long MOST_ZEROS = 1 << 20;

    private EndpointNumbers() {
    }

    /**
     * Returns a reader of the host's mapper that keeps every decimal digit.
     *
     * @param json the host's mapper
     * @return the reader, with the mapper's other settings
     */
    static ObjectReader exactReader(ObjectMapper json) {
        return json.reader().with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
    }

    /**
     * Returns how many digits a number may have written out without an exponent: as many as the host's parser takes in
     * one number.
     *
     * @param json the host's mapper
     * @return the limit
     */
    static int maxDigits(ObjectMapper json) {
        return json.tokenStreamFactory().streamReadConstraints().getMaxNumberLength();
    }

    /**
     * Returns where a request has a number with more digits, written out without its exponent, than the limit, or one
     * whose exponent stands for more zeros than are left after those before it.
     *
     * @param request the request
     * @param maxDigits the limit
     * @param token writes a member name into a path: {@code *} for one the request schema does not declare
     *     (convergence list point 45k-4a)
     * @return the violations, in the order of the request; empty when there is none
     */
    static List<EndpointSchemas.Violation> tooLong(JsonNode request, int maxDigits, UnaryOperator<String> token) {
        EndpointViolations violations = new EndpointViolations();
        collect(request, new StringBuilder(), maxDigits, token, violations, 0);
        return violations.toList();
    }

    /**
     * Returns how many digits a number has written out without an exponent: {@code 1e3} has four ({@code 1000}),
     * {@code 1.5e-3} has four ({@code 0.0015}).
     *
     * @param value the number
     * @return its digits
     */
    static long writtenOut(BigDecimal value) {
        long scale = value.scale();
        return Math.max(value.precision() - scale, 0) + Math.max(scale, 0);
    }

    /** Looks through a value. Returns how many zeros the exponents up to its end stand for, given those before it. */
    private static long collect(JsonNode node, StringBuilder path, int maxDigits, UnaryOperator<String> token,
            EndpointViolations violations, long before) {
        if (violations.full()) {
            return before;
        }
        long zeros = before;
        int here = path.length();
        if (node.isBigDecimal()) {
            BigDecimal value = node.decimalValue();
            long digits = writtenOut(value);
            long added = digits - value.precision();
            zeros += added;
            if (digits > maxDigits || added > 0 && zeros > MOST_ZEROS) {
                violations.add(path, RULE);
            }
        } else if (node.isObject()) {
            for (Map.Entry<String, JsonNode> property : node.properties()) {
                zeros = collect(property.getValue(), path.append('/').append(token.apply(property.getKey())), maxDigits,
                    token, violations, zeros);
                path.setLength(here);
            }
        } else if (node.isArray()) {
            for (int index = 0; index < node.size(); index++) {
                zeros = collect(node.get(index), path.append('/').append(index), maxDigits, token, violations, zeros);
                path.setLength(here);
            }
        }
        return zeros;
    }
}
