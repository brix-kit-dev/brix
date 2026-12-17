/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.endpoint;

import java.io.IOException;

import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponse;

/**
 * A request's body is longer than the host takes, as whoever reads the body finds out (standard-link plan §11.1,
 * hardening item 6, D280). {@link RequestBodyLimitFilter} sets the limit. It carries the status the call is answered
 * with, {@code 413}, so that a host's exception handler finds it without knowing this type.
 *
 * @author Runtime SDK Team
 * @since 3.4.0
 */
public final class RequestBodyTooLargeException extends IOException implements ErrorResponse {

    private static final long serialVersionUID = 1L;

    private final long limit;

    /**
     * Creates the exception.
     *
     * @param limit how many bytes the host takes
     */
    public RequestBodyTooLargeException(long limit) {
        super("the request's body is longer than the " + limit + " bytes the host takes"
            + " (brix.runtime-shell.max-request-body-size)");
        this.limit = limit;
    }

    /**
     * Returns the host's limit.
     *
     * @return how many bytes the host takes
     */
    public long limit() {
        return limit;
    }

    @Override
    public HttpStatusCode getStatusCode() {
        return HttpStatus.CONTENT_TOO_LARGE;
    }

    @Override
    public ProblemDetail getBody() {
        return ProblemDetail.forStatus(HttpStatus.CONTENT_TOO_LARGE);
    }
}
