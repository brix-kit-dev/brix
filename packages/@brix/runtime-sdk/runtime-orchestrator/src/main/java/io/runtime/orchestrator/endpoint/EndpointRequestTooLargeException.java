/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.endpoint;

/**
 * A request's body is longer than the host or the endpoint takes, or has more JSON than the runtime builds a tree of
 * (standard-link plan §11.1, hardening item 6, D280; point 4a of the 22, D400): the call is answered {@value #STATUS}
 * {@value #CODE}. The dispatcher finds out only once the call has passed its access checks, because it reads the body
 * only then (root BRX-RS-MANIFEST-022). {@link RequestBodyLimitFilter} has the host's limit.
 *
 * @author Runtime SDK Team
 * @since 3.4.0
 */
public final class EndpointRequestTooLargeException extends RuntimeException {

    /** The HTTP status of the failure. */
    public static final int STATUS = 413;

    /** The wire code of the failure. */
    public static final String CODE = "endpoint.request_too_large";

    private static final long serialVersionUID = 1L;

    /** Creates the failure. */
    public EndpointRequestTooLargeException() {
        super(CODE, null, false, false);
    }
}
