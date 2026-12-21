/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.persistence.jpa;

import java.util.function.Consumer;

import tools.jackson.databind.node.JsonNodeFactory;

import io.runtime.orchestrator.endpoint.EndpointRequestBody;

/**
 * What these tests pass to a dispatcher's one way in: the body {@code {}}, not read yet, and a receiver for the call's
 * trace id (convergence list point 45k-2b-2). The unit of work around a call is their subject, not its request.
 */
final class TestEndpointCalls {

    /** The body {@code {}}. */
    static final EndpointRequestBody EMPTY_OBJECT = () -> JsonNodeFactory.instance.objectNode();

    /** Takes the call's trace id and keeps nothing. */
    static final Consumer<String> NO_TRACE = traceId -> { };

    private TestEndpointCalls() {
    }
}
