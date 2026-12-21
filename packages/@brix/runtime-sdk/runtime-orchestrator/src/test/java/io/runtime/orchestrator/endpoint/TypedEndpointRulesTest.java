/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.endpoint;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;

import io.runtime.sdk.plugin.EndpointInvocation;
import io.runtime.sdk.plugin.TypedEndpointHandler;

/**
 * What an endpoint needs in order to start (root BRX-RS-MANIFEST-018: a schema reference resolves at start;
 * convergence list point 45k-2b-1; a handler names its request type, point 45k-2b-3).
 */
class TypedEndpointRulesTest {

    private static final ClassLoader CLASSES = TypedEndpointRulesTest.class.getClassLoader();
    private static final String CREATE = "brix://schemas/test-endpoints/create-thing-request/1.0.0";
    private static final String REFERS = "brix://schemas/test-endpoints/refers-to-absent/1.0.0";
    private static final String ABSENT = "brix://schemas/test-endpoints/absent/1.0.0";

    private static final String SESSION = "brix://schemas/test-endpoints/session-envelope/1.0.0";

    static final class Handler implements TypedEndpointHandler<JsonNode, JsonNode> {
        @Override
        public CompletionStage<JsonNode> handle(EndpointInvocation<JsonNode> invocation) {
            return CompletableFuture.completedFuture(invocation.body());
        }
    }

    static final class NamesObject implements TypedEndpointHandler<Object, JsonNode> {
        @Override
        public CompletionStage<JsonNode> handle(EndpointInvocation<Object> invocation) {
            return CompletableFuture.completedFuture(null);
        }
    }

    static class LeavesItOpen<T> implements TypedEndpointHandler<T, JsonNode> {
        @Override
        public CompletionStage<JsonNode> handle(EndpointInvocation<T> invocation) {
            return CompletableFuture.completedFuture(null);
        }
    }

    static final class NamesItThroughItsSuperclass extends LeavesItOpen<JsonNode> {
    }

    static final class TakesNoParameters implements TypedEndpointHandler<Void, JsonNode> {
        @Override
        public CompletionStage<JsonNode> handle(EndpointInvocation<Void> invocation) {
            return CompletableFuture.completedFuture(null);
        }
    }

    private static CompletionStage<JsonNode> echo(EndpointInvocation<JsonNode> invocation) {
        return CompletableFuture.completedFuture(invocation.body());
    }

    @Test
    void aHandlerWhoseClassNamesNoRequestTypeDoesNotStart() {
        // Convergence list point 45k-2b-3: the runtime reads the request into the type the class names. A lambda's
        // class names none; a class that names Object, or leaves it open, does not name one either.
        TypedEndpointHandler<JsonNode, JsonNode> lambda = invocation -> CompletableFuture.completedFuture(null);
        TypedEndpointHandler<JsonNode, JsonNode> reference = TypedEndpointRulesTest::echo;
        for (TypedEndpointHandler<?, ?> handler : List.<TypedEndpointHandler<?, ?>>of(lambda, reference,
                new NamesObject(), new LeavesItOpen<JsonNode>())) {
            assertEquals(Optional.of("has a handler whose class names no request type (" + handler.getClass().getName()
                    + "): the runtime reads the request into the B of TypedEndpointHandler<B, R>, so it starts only a "
                    + "class that names a B other than Object, Void for a request without parameters; a lambda or a "
                    + "method reference names none"),
                TypedEndpointRules.problem(handler, new EndpointContract(CREATE, SESSION, 201), CLASSES));
        }
    }

    @Test
    void aHandlerWhoseClassNamesItsRequestTypeStartsAlsoThroughItsSuperclass() {
        for (TypedEndpointHandler<?, ?> handler : List.<TypedEndpointHandler<?, ?>>of(new Handler(),
                new TakesNoParameters(), new NamesItThroughItsSuperclass())) {
            assertEquals(Optional.empty(), TypedEndpointRules.problem(handler,
                new EndpointContract(CREATE, SESSION, 201), CLASSES), handler.getClass().getSimpleName());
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
            new EndpointContract(CREATE, SESSION, 201), CLASSES));
    }
}
