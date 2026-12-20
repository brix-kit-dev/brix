/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.endpoint;

import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

import io.runtime.sdk.plugin.EndpointInvocation;
import io.runtime.sdk.plugin.EndpointResponse;
import io.runtime.sdk.plugin.TypedEndpointHandler;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Typed handlers for the runtime's tests, and what the runtime answers for them: the runtime runs only typed handlers
 * (convergence list point 45k-2a).
 */
public final class TestEndpointHandlers {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private TestEndpointHandlers() {
    }

    /**
     * A typed handler that answers at once with what {@code answer} returns, or throws what it throws. Its class names
     * no request type, so it gets the request as the JSON object the runtime built.
     *
     * @param answer the handler's work
     * @return the handler
     */
    public static TypedEndpointHandler<Object, Object> typed(Function<EndpointInvocation<Object>, Object> answer) {
        return invocation -> CompletableFuture.completedFuture(answer.apply(invocation));
    }

    /**
     * The body of what the runtime answered, as plain values: a text is a {@link String}, an object a
     * {@link java.util.Map}.
     *
     * @param answer what the dispatcher returned for a typed handler
     * @return its body
     */
    public static Object body(Object answer) {
        if (!(answer instanceof EndpointResponse response)) {
            throw new AssertionError("the runtime answers a typed handler with an EndpointResponse, not " + answer);
        }
        return response.body() instanceof JsonNode tree ? JSON.treeToValue(tree, Object.class) : response.body();
    }
}
