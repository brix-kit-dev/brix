/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.endpoint;

import java.util.function.Consumer;

import tools.jackson.databind.json.JsonMapper;

/**
 * What a test passes to {@link PluginEndpointDispatcher#invoke}: a body not read yet, as the runtime's controller passes
 * it, and a receiver for the call's trace id (convergence list point 45k-2b-2). A body reads as the runtime reads the
 * JSON text a client sends, with every decimal digit.
 */
public final class TestEndpointCalls {

    /** The body of a request that has none. */
    public static final EndpointRequestBody NO_BODY = () -> null;

    /** Takes the call's trace id and keeps nothing. */
    public static final Consumer<String> NO_TRACE = traceId -> { };

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private TestEndpointCalls() {
    }

    /**
     * Returns the body a client sends as a value's JSON text.
     *
     * @param value the value; {@code null} for a request without a body
     * @return the body, not read yet
     */
    public static EndpointRequestBody bodyOf(Object value) {
        return value == null ? NO_BODY : bodyText(JSON.writeValueAsString(value));
    }

    /**
     * Returns a body of JSON text.
     *
     * @param text the text
     * @return the body, not read yet
     */
    public static EndpointRequestBody bodyText(String text) {
        return () -> EndpointNumbers.exactReader(JSON).readTree(text);
    }
}
