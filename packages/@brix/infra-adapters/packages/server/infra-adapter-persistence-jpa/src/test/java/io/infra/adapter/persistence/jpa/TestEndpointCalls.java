/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.persistence.jpa;

import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;
import java.util.function.Function;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;

import io.runtime.orchestrator.endpoint.EndpointRequestBody;
import io.runtime.sdk.plugin.EndpointInvocation;
import io.runtime.sdk.plugin.TypedEndpointHandler;

/**
 * What these tests pass to a dispatcher's one way in: the body {@code {}}, not read yet, and a receiver for the call's
 * trace id (convergence list point 45k-2b-2); and the handlers they give it, classes that name their request type
 * (point 45k-2b-3). The unit of work around a call is their subject, not its request.
 */
final class TestEndpointCalls {

    /** The body {@code {}}. */
    static final EndpointRequestBody EMPTY_OBJECT = () -> JsonNodeFactory.instance.objectNode();

    /** Takes the call's trace id and keeps nothing. */
    static final Consumer<String> NO_TRACE = traceId -> { };

    private TestEndpointCalls() {
    }

    /**
     * A handler whose class names the JSON object as its request type, doing what {@code work} does: the runtime
     * starts no lambda handler.
     *
     * @param work what the handler does
     * @param <R> its answer
     * @return the handler
     */
    static <R> TypedEndpointHandler<JsonNode, R> typed(
            Function<EndpointInvocation<JsonNode>, CompletionStage<R>> work) {
        return new Handling<>(work);
    }

    private static final class Handling<R> implements TypedEndpointHandler<JsonNode, R> {

        private final Function<EndpointInvocation<JsonNode>, CompletionStage<R>> work;

        Handling(Function<EndpointInvocation<JsonNode>, CompletionStage<R>> work) {
            this.work = work;
        }

        @Override
        public CompletionStage<R> handle(EndpointInvocation<JsonNode> invocation) {
            return work.apply(invocation);
        }
    }
}
