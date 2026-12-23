/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.endpoint;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;

import io.runtime.sdk.plugin.EndpointHandler;
import io.runtime.sdk.plugin.EndpointInvocation;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Endpoint handlers for the runtime's tests, and what the runtime answers for them.
 */
public final class TestEndpointHandlers {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private TestEndpointHandlers() {
    }

    /**
     * A handler that answers at once with what {@code answer} returns, or throws what it throws. Its class names
     * {@code ObjectNode} as its request type, so it gets the request as the JSON object the runtime built and checked:
     * the runtime starts no handler whose class names none, such as a lambda (convergence list point 45k-2b-3).
     *
     * @param answer the handler's work
     * @return the handler
     */
    public static EndpointHandler<ObjectNode, Object> typed(
            Function<EndpointInvocation<ObjectNode>, Object> answer) {
        return new Typed(answer);
    }

    /**
     * The body of what the runtime answered, as plain values: a text is a {@link String}, an object a
     * {@link java.util.Map}.
     *
     * @param answer what the dispatcher answered
     * @return its body
     */
    public static Object body(EndpointResponse answer) {
        return answer.body() == null ? null : JSON.treeToValue(answer.body(), Object.class);
    }

    /**
     * Asserts that an answer is the kept one of an earlier call.
     *
     * @param answer what the dispatcher answered
     * @return the answer
     */
    static EndpointResponse replayed(EndpointResponse answer) {
        assertTrue(answer.replayed(), () -> "an answer of its own: " + answer);
        return answer;
    }

    /** The handler {@link #typed(Function)} returns: a class, which names its request type. */
    private static final class Typed implements EndpointHandler<ObjectNode, Object> {

        private final Function<EndpointInvocation<ObjectNode>, Object> answer;

        Typed(Function<EndpointInvocation<ObjectNode>, Object> answer) {
            this.answer = answer;
        }

        @Override
        public CompletionStage<Object> handle(EndpointInvocation<ObjectNode> invocation) {
            return CompletableFuture.completedFuture(answer.apply(invocation));
        }
    }
}
