/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.endpoint;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;

import io.runtime.sdk.plugin.EndpointInvocation;
import io.runtime.sdk.plugin.TypedEndpointHandler;

/**
 * What an endpoint needs in order to start (root BRX-RS-MANIFEST-018: a schema reference resolves at start;
 * convergence list point 45k-2b-1).
 */
class TypedEndpointRulesTest {

    private static final ClassLoader CLASSES = TypedEndpointRulesTest.class.getClassLoader();
    private static final String CREATE = "brix://schemas/test-endpoints/create-thing-request/1.0.0";
    private static final String REFERS = "brix://schemas/test-endpoints/refers-to-absent/1.0.0";
    private static final String ABSENT = "brix://schemas/test-endpoints/absent/1.0.0";

    static final class Handler implements TypedEndpointHandler<JsonNode, JsonNode> {
        @Override
        public CompletionStage<JsonNode> handle(EndpointInvocation<JsonNode> invocation) {
            return CompletableFuture.completedFuture(invocation.body());
        }
    }

    @Test
    void aSchemaThatRefersToOneThatIsNotThereDoesNotStart() {
        assertEquals(Optional.of("names the request schema '" + REFERS + "', which refers to '" + ABSENT
                + "', which is not on its class path"),
            TypedEndpointRules.problem(new Handler(), new EndpointContract(REFERS, CREATE, 201), CLASSES));
        assertEquals(Optional.of("names the response schema '" + REFERS + "', which refers to '" + ABSENT
                + "', which is not on its class path"),
            TypedEndpointRules.problem(new Handler(), new EndpointContract(CREATE, REFERS, 201), CLASSES));
    }

    @Test
    void aSchemaWhoseReferencesAreAllThereStarts() {
        assertEquals(Optional.empty(), TypedEndpointRules.problem(new Handler(),
            new EndpointContract(CREATE, "brix://schemas/test-endpoints/session-envelope/1.0.0", 201), CLASSES));
    }
}
