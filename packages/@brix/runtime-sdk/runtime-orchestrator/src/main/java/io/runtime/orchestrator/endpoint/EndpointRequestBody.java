/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.endpoint;

import tools.jackson.databind.JsonNode;

/**
 * The body of a request to a Runtime Shell endpoint, read only when the dispatcher asks for it (root
 * BRX-RS-MANIFEST-022, 3.4.0; standard-link plan queue item 10, Q10b, D130). The protocol adapter hands it over
 * unread; the dispatcher reads it after the authentication, tenant context and permission checks, as the first step
 * of the request's normalization, so a call those checks refuse never has its body read.
 *
 * <p>A body is JSON: {@code application/json} or {@code application/*+json}. A body that is not JSON text fails with
 * {@link EndpointRequestInvalidException} (D131); one of another content type fails with
 * {@link EndpointMediaTypeUnsupportedException} (D132), one longer than the host or the endpoint takes, or of more JSON
 * than the runtime builds a tree of, with {@link EndpointRequestTooLargeException} (D280, D400), and one that does not
 * arrive in the time the host waits for it with {@link EndpointRequestTimeoutException} (D281).</p>
 *
 * <p>It is read once, into the tree the handler's request is built from, which keeps every decimal digit the client
 * wrote (queue item 7, D123). The dispatcher takes no body read already (convergence list point 45k-2b-2).</p>
 *
 * @author Runtime SDK Team
 * @since 3.4.0
 */
public interface EndpointRequestBody {

    /**
     * Receives the body without building its tree, so that {@link #read} waits for no caller any more.
     *
     * <p>A dispatcher asks for it before {@link #read}, since it builds the trees of few large bodies at once.</p>
     *
     * @param longest as for {@link #read}
     * @return how many bytes it has; 0 when the request has no JSON body, or the implementation cannot tell
     * @throws EndpointMediaTypeUnsupportedException as {@link #read}
     * @throws EndpointRequestTooLargeException when it is longer than the host or the endpoint takes
     * @throws EndpointRequestTimeoutException when it does not arrive in the time the host waits for it
     */
    default int receive(int longest) {
        return 0;
    }

    /**
     * Reads the body into a tree that keeps every decimal digit the client wrote (queue item 7, D123).
     *
     * <p>A dispatcher asks for it once for every call that passed its access checks, also for a {@code GET}: a query
     * that the host cannot read is reported here (standard-link plan §11.1, point 45i).</p>
     *
     * @param longest how many bytes the endpoint takes at most; the host's own limit holds besides
     * @return the body; {@code null} when the request has none
     * @throws EndpointRequestInvalidException when the body is not JSON text, or the request's query cannot be read
     * @throws EndpointMediaTypeUnsupportedException when its content type is not JSON
     * @throws EndpointRequestTooLargeException when it is longer than the host or the endpoint takes, or has more JSON
     *     than the runtime builds a tree of
     * @throws EndpointRequestTimeoutException when it does not arrive in the time the host waits for it
     */
    JsonNode read(int longest);
}
