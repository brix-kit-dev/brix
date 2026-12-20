/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.endpoint;

import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import tools.jackson.databind.JsonNode;

/**
 * What the runtime may keep of an endpoint's answer (root BRX-RS-SECURITY-008; idempotency design §4.6, D74): an answer
 * with a {@code secret} or {@code credential} field is not kept, so an endpoint that declares such a response cannot
 * have its results replayed. The check reads the response schema and every {@code brix://schemas} schema it refers to.
 *
 * @author Runtime SDK Team
 * @since 3.3.0
 */
public final class ReplayableAnswers {

    private static final String CLASSIFICATION = "x-brix-classification";
    private static final Set<String> NOT_KEPT = Set.of("secret", "credential");

    private ReplayableAnswers() {
    }

    /**
     * Finds a field of a response schema whose data class the runtime does not keep.
     *
     * @param schemaRef the response's {@code brix://schemas/...} reference
     * @param classes the class path of the schemas
     * @return where the field is declared, if there is one
     * @throws IllegalStateException when the schema, or one it refers to, is not on the class path: the runtime's start
     *     rules refuse such an endpoint before they ask this (convergence list point 45k-2b-1)
     */
    public static Optional<String> fieldNotKept(String schemaRef, ClassLoader classes) {
        for (Map.Entry<String, Optional<JsonNode>> schema
                : EndpointSchemaFiles.withReferred(schemaRef, classes).entrySet()) {
            Optional<String> found = find(schema.getValue()
                .orElseThrow(() -> EndpointSchemaFiles.notThere(schema.getKey())), schema.getKey());
            if (found.isPresent()) {
                return found;
            }
        }
        return Optional.empty();
    }

    private static Optional<String> find(JsonNode node, String path) {
        if (node.isArray()) {
            for (JsonNode element : node) {
                Optional<String> found = find(element, path);
                if (found.isPresent()) {
                    return found;
                }
            }
            return Optional.empty();
        }
        if (!node.isObject()) {
            return Optional.empty();
        }
        if (NOT_KEPT.contains(node.path(CLASSIFICATION).asString("").toLowerCase(Locale.ROOT))) {
            return Optional.of(path);
        }
        for (Map.Entry<String, JsonNode> member : node.properties()) {
            Optional<String> found = find(member.getValue(), path + "/" + member.getKey());
            if (found.isPresent()) {
                return found;
            }
        }
        return Optional.empty();
    }
}
