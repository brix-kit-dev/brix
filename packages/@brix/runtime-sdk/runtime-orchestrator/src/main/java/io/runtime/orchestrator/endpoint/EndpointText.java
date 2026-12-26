/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.endpoint;

import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

import tools.jackson.databind.JsonNode;

/**
 * The text of an endpoint's request that PostgreSQL cannot store (convergence list point 45k-4b): the character
 * U+0000, which a text column and a JSON column refuse, and half of a surrogate pair, which the driver writes as
 * {@code ?}. A call with either failed with 500 once its handler stored it, or stored other text than its answer
 * showed. Neither is text, so the runtime refuses it when it checks the request, before the handler runs, and no
 * plugin needs a {@code pattern} for it.
 */
final class EndpointText {

    /** The rule a string breaks: it is no text the platform takes, as a number too long written out is no number. */
    static final String VALUE_RULE = "type";

    /** The rule a member name breaks, at the object that has it, since the name is the caller's to keep. */
    static final String NAME_RULE = "propertyNames";

    private EndpointText() {
    }

    /**
     * Returns where a request has text PostgreSQL cannot store.
     *
     * @param request the request
     * @param token writes a member name into a path: {@code *} for one the request schema does not declare
     * @return the violations, in the order of the request; empty when there is none
     */
    static List<EndpointSchemas.Violation> unstorable(JsonNode request, UnaryOperator<String> token) {
        EndpointViolations violations = new EndpointViolations();
        collect(request, new StringBuilder(), token, violations);
        return violations.toList();
    }

    /**
     * Returns whether PostgreSQL stores a text as it is: without U+0000, and with every surrogate in a pair.
     *
     * @param text the text
     * @return whether it does
     */
    static boolean storable(String text) {
        // A pair reads as one code point; a surrogate that still reads as one is half of a pair.
        return text.codePoints().noneMatch(point -> point == 0 || Character.getType(point) == Character.SURROGATE);
    }

    private static void collect(JsonNode node, StringBuilder path, UnaryOperator<String> token,
            EndpointViolations violations) {
        if (violations.full()) {
            return;
        }
        int here = path.length();
        if (node.isString()) {
            if (!storable(node.asString())) {
                violations.add(path, VALUE_RULE);
            }
        } else if (node.isObject()) {
            for (Map.Entry<String, JsonNode> property : node.properties()) {
                if (!storable(property.getKey())) {
                    violations.add(path, NAME_RULE);
                }
                collect(property.getValue(), path.append('/').append(token.apply(property.getKey())), token, violations);
                path.setLength(here);
            }
        } else if (node.isArray()) {
            for (int index = 0; index < node.size(); index++) {
                collect(node.get(index), path.append('/').append(index), token, violations);
                path.setLength(here);
            }
        }
    }
}
