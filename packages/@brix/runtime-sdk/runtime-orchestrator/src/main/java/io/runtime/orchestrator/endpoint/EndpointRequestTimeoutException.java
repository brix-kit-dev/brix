/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.endpoint;

/**
 * A request's body did not arrive in the time the host waits for it (standard-link plan §11.1, point 2a, D281): the
 * call is answered {@value #STATUS} {@value #CODE}. The dispatcher finds out only once the call has passed its access
 * checks, because it reads the body only then (root BRX-RS-MANIFEST-022). {@link RequestBodyLimitFilter} has the time.
 *
 * @author Runtime SDK Team
 * @since 3.4.0
 */
public final class EndpointRequestTimeoutException extends RuntimeException {

    /** The HTTP status of the failure. */
    public static final int STATUS = 408;

    /** The wire code of the failure. */
    public static final String CODE = "endpoint.request_timeout";

    private static final long serialVersionUID = 1L;

    /** Creates the failure. */
    public EndpointRequestTimeoutException() {
        super(CODE, null, false, false);
    }
}
