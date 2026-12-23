/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.endpoint;

import tools.jackson.databind.JsonNode;

/**
 * The answer to an endpoint call (root BRX-RS-MANIFEST-022, §5.4). The runtime makes it from the status the manifest
 * declares and what the handler returned, once that has passed the response schema, and the protocol adapter writes it.
 * A handler never sees one (convergence list point 45u-5).
 *
 * @param status the HTTP status
 * @param body the body, or {@code null} for an answer without one
 * @param replayed whether an earlier call with the same idempotency key did the work
 * @since 3.3.0
 */
public record EndpointResponse(int status, JsonNode body, boolean replayed) {

    /**
     * The answer of a call that did its own work.
     *
     * @param status the HTTP status
     * @param body the body, or {@code null} for an answer without one
     */
    public EndpointResponse(int status, JsonNode body) {
        this(status, body, false);
    }
}
