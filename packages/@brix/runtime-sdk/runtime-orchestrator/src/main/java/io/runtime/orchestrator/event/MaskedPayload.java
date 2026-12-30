/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.event;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

import io.runtime.orchestrator.operational.RuntimeMessageView;
import io.runtime.orchestrator.operational.RuntimeMessageView.Part;
import tools.jackson.databind.JsonNode;

/**
 * Writes a payload for an operator, without the values its schema does not class as fit to show (root BRX-RS-HOST-025
 * item 2, SECURITY-009; message page design §3).
 *
 * <p>A value is shown only when the schema gives it one of the classes in {@link #SHOWN}, spelled as there. Whatever else
 * the schema says of it, or does not say, leaves a gap that names the reason:</p>
 * <ul>
 *   <li>each member of an object needs a class of its own, on the property or at the root of the schema it refers to;
 *       where both have one, the stricter counts. An object without a class whose schema names its members is entered,
 *       and each member goes by its own;</li>
 *   <li>the elements of an array have the array's class unless they have one of their own;</li>
 *   <li>a member the schema does not name is a gap, and so is its name, which is the payload's data;</li>
 *   <li>a schema with a keyword that is not in {@link #UNDERSTOOD}, or that refers to one that is not there, says
 *       nothing: a rule this class does not know may be the one that matters.</li>
 * </ul>
 *
 * <p>Numbers are written as the payload has them, digit for digit ({@link MessagePayloads}).</p>
 */
final class MaskedPayload {

    /** The classes an operator may see: work data, the kinds of numbers, and what was masked when it was written. */
    static final Set<String> SHOWN = Set.of("operational", "internal-identifier", "technical-identifier",
        "pseudonymous-identifier", "personal-masked");

    /** The keywords a contract may use, as its generator takes them, and with them all this class understands. */
    static final Set<String> UNDERSTOOD = Set.of("$schema", "$id", "title", "description", "type",
        "additionalProperties", "required", "properties", "minLength", "maxLength", "pattern", "format", "minimum",
        "maximum", "enum", "items", "minItems", "maxItems", "$ref", "x-brix-java-name", "x-brix-since",
        "x-brix-classification");

    private static final String CLASSIFICATION = "x-brix-classification";
    private static final String REFERENCE = "$ref";
    private static final String PROPERTIES = "properties";
    private static final String ITEMS = "items";
    private static final String TYPE = "type";
    private static final String STEP = "  ";

    /** How many schemas a member may refer through; more is a circle. */
    private static final int MOST_REFERENCES = 8;

    private final Function<String, Optional<JsonNode>> schemas;
    private final List<Part> parts = new ArrayList<>();
    private final StringBuilder text = new StringBuilder();

    private MaskedPayload(Function<String, Optional<JsonNode>> schemas) {
        this.schemas = schemas;
    }

    /**
     * Writes a payload.
     *
     * @param payload the payload, as {@link MessagePayloads#tree(String)} reads it
     * @param schema its schema
     * @param schemas finds a schema another one refers to
     * @return the payload's JSON in pieces, with a gap for each value that must not be shown
     */
    static List<Part> of(JsonNode payload, JsonNode schema, Function<String, Optional<JsonNode>> schemas) {
        MaskedPayload written = new MaskedPayload(schemas);
        written.value(payload, schema, null, "\n");
        written.endText();
        return List.copyOf(written.parts);
    }

    /**
     * Writes a value or its gap.
     *
     * @param value the value
     * @param declared what the schema says of it
     * @param around the class of the array it is in, or {@code null}
     * @param line a line's end and the indentation of the line the value begins on
     */
    private void value(JsonNode value, JsonNode declared, String around, String line) {
        Rule rule = rule(declared);
        if (rule == null) {
            gap(RuntimeMessageView.UNCLASSIFIED);
            return;
        }
        String classified = rule.classified() == null ? around : rule.classified();
        if (classified != null && !SHOWN.contains(classified)) {
            gap(classified);
        } else if (value.isObject()) {
            object(value, rule.schema().get(PROPERTIES), line);
        } else if (value.isArray()) {
            array(value, rule.schema().get(ITEMS), classified, line);
        } else if (classified == null || holdsOthers(rule.schema())) {
            // Where members or elements belong, which have classes of their own, their values may be in this one.
            gap(RuntimeMessageView.UNCLASSIFIED);
        } else {
            text.append(MessagePayloads.write(value));
        }
    }

    private static boolean holdsOthers(JsonNode schema) {
        String type = String.valueOf(schema.get(TYPE));
        return schema.has(PROPERTIES) || schema.has(ITEMS) || type.contains("object") || type.contains("array");
    }

    private void object(JsonNode object, JsonNode properties, String line) {
        if (properties == null || !properties.isObject()) {
            gap(RuntimeMessageView.UNCLASSIFIED);
            return;
        }
        String inner = line + STEP;
        text.append('{');
        for (Iterator<Map.Entry<String, JsonNode>> members = object.properties().iterator(); members.hasNext();) {
            Map.Entry<String, JsonNode> member = members.next();
            JsonNode declared = properties.get(member.getKey());
            text.append(inner).append(MessagePayloads.write(declared == null ? "*" : member.getKey())).append(": ");
            if (declared == null) {
                gap(RuntimeMessageView.UNCLASSIFIED);
            } else {
                value(member.getValue(), declared, null, inner);
            }
            text.append(members.hasNext() ? "," : line);
        }
        text.append('}');
    }

    private void array(JsonNode array, JsonNode items, String classified, String line) {
        Rule each = items == null ? null : rule(items);
        // Elements that are a gap each make one gap, which does not tell how many there are.
        if (each == null || classified == null && each.classified() == null && !each.schema().has(PROPERTIES)) {
            gap(RuntimeMessageView.UNCLASSIFIED);
            return;
        }
        if (each.classified() != null && !SHOWN.contains(each.classified())) {
            gap(each.classified());
            return;
        }
        String inner = line + STEP;
        text.append('[');
        for (Iterator<JsonNode> elements = array.iterator(); elements.hasNext();) {
            text.append(inner);
            value(elements.next(), items, classified, inner);
            text.append(elements.hasNext() ? "," : line);
        }
        text.append(']');
    }

    /** What a schema says of a value, through the schemas it refers to; {@code null} when that is not understood. */
    private Rule rule(JsonNode declared) {
        String classified = null;
        JsonNode schema = declared;
        for (int references = 0; references <= MOST_REFERENCES; references++) {
            if (!schema.isObject() || !UNDERSTOOD.containsAll(schema.propertyNames())) {
                return null;
            }
            JsonNode own = schema.get(CLASSIFICATION);
            if (own != null && (!own.isString() || own.asString().isBlank())) {
                return null;
            }
            if (own != null && (classified == null || SHOWN.contains(classified))) {
                classified = own.asString();
            }
            JsonNode reference = schema.get(REFERENCE);
            if (reference == null) {
                return new Rule(schema, classified);
            }
            if (!reference.isString() || schema.has(PROPERTIES) || schema.has(ITEMS)) {
                return null;
            }
            Optional<JsonNode> referred = schemas.apply(reference.asString());
            if (referred.isEmpty()) {
                return null;
            }
            schema = referred.get();
        }
        return null;
    }

    private void gap(String reason) {
        endText();
        parts.add(new Part(null, reason));
    }

    private void endText() {
        if (!text.isEmpty()) {
            parts.add(new Part(text.toString(), null));
            text.setLength(0);
        }
    }

    /**
     * What a schema says of a value.
     *
     * @param schema the schema that describes the value, after the references
     * @param classified the class of the value, or {@code null} when the schema gives it none
     */
    private record Rule(JsonNode schema, String classified) {
    }
}
