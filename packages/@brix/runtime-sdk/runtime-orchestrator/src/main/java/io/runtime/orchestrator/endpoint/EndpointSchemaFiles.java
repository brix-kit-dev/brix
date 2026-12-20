/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.endpoint;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import io.runtime.orchestrator.event.EventPolicies;

/**
 * The schema files of endpoint contracts on a class path (root BRX-RS-MANIFEST-018): a {@code brix://schemas/...}
 * reference names {@code META-INF/brix/schemas/....json}, and each {@code $ref} to another such reference names that
 * one's file (convergence list point 45k-2b-1).
 */
final class EndpointSchemaFiles {

    private static final String REFERENCE = "$ref";
    private static final ObjectMapper JSON = JsonMapper.builder().build();

    private EndpointSchemaFiles() {
    }

    /**
     * Reads a schema and every schema it refers to, directly or through another.
     *
     * @param schemaRef the schema's reference
     * @param classes the class path of the schemas
     * @return each schema by its reference, the named one first; empty for one that is not on the class path
     */
    static Map<String, Optional<JsonNode>> withReferred(String schemaRef, ClassLoader classes) {
        Map<String, Optional<JsonNode>> schemas = new LinkedHashMap<>();
        Deque<String> next = new ArrayDeque<>();
        next.add(schemaRef);
        while (!next.isEmpty()) {
            String ref = next.removeFirst();
            if (!schemas.containsKey(ref)) {
                Optional<JsonNode> schema = read(ref, classes);
                schemas.put(ref, schema);
                schema.ifPresent(document -> referred(document, next));
            }
        }
        return schemas;
    }

    /**
     * Returns the failure of a schema the runtime needs and does not find. It starts no endpoint without its schemas,
     * so this is its own mistake, not a request or an answer to leave unchecked.
     *
     * @param schemaRef the schema's reference
     * @return the failure
     */
    static IllegalStateException notThere(String schemaRef) {
        return new IllegalStateException("The endpoint schema '" + schemaRef + "' is not on the class path; the "
            + "runtime starts no endpoint without its schemas");
    }

    private static Optional<JsonNode> read(String schemaRef, ClassLoader classes) {
        String resource = EventPolicies.schemaResource(schemaRef);
        if (resource == null) {
            return Optional.empty();
        }
        try (InputStream in = classes.getResourceAsStream(resource)) {
            return in == null ? Optional.empty() : Optional.of(JSON.readTree(in));
        } catch (IOException unreadable) {
            throw new UncheckedIOException("cannot read " + resource, unreadable);
        }
    }

    /** Adds the schemas a node refers to; a {@code $ref} to a place in its own document refers to none. */
    private static void referred(JsonNode node, Deque<String> into) {
        if (node.isArray()) {
            node.forEach(element -> referred(element, into));
        } else if (node.isObject()) {
            for (Map.Entry<String, JsonNode> member : node.properties()) {
                if (REFERENCE.equals(member.getKey()) && member.getValue().isString()) {
                    String ref = member.getValue().asString();
                    int place = ref.indexOf('#');
                    String schema = place < 0 ? ref : ref.substring(0, place);
                    if (EventPolicies.schemaResource(schema) != null) {
                        into.add(schema);
                    }
                } else {
                    referred(member.getValue(), into);
                }
            }
        }
    }
}
