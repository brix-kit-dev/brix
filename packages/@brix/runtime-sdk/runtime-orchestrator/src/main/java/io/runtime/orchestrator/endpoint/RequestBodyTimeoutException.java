/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.endpoint;

import java.io.IOException;
import java.time.Duration;

import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponse;

/**
 * A request's body did not arrive in the time the host waits for it, as whoever reads the body finds out
 * (standard-link plan §11.1, point 2a, D281). {@link RequestBodyLimitFilter} sets the time. It carries the status the
 * call is answered with, {@code 408}, so that a host's exception handler finds it without knowing this type.
 *
 * @author Runtime SDK Team
 * @since 3.4.0
 */
public final class RequestBodyTimeoutException extends IOException implements ErrorResponse {

    private static final long serialVersionUID = 1L;

    private final Duration timeout;

    /**
     * Creates the exception.
     *
     * @param timeout how long the host waits for a body
     * @param cause the servlet container's own time limit that ended the wait, or {@code null}
     */
    public RequestBodyTimeoutException(Duration timeout, Throwable cause) {
        super("the request's body did not arrive within the " + millis(timeout) + " ms the host waits for it"
            + " (brix.runtime-shell.request-body-timeout)", cause);
        this.timeout = timeout;
    }

    /**
     * Returns how long the host waits for a body.
     *
     * @return the time
     */
    public Duration timeout() {
        return timeout;
    }

    /**
     * Returns a time in milliseconds; a time too long for them, about 292 million years, as the most a {@code long}
     * holds.
     *
     * @param time the time
     * @return its milliseconds
     */
    static long millis(Duration time) {
        try {
            return time.toMillis();
        } catch (ArithmeticException tooLong) {
            return Long.MAX_VALUE;
        }
    }

    @Override
    public HttpStatusCode getStatusCode() {
        return HttpStatus.REQUEST_TIMEOUT;
    }

    @Override
    public ProblemDetail getBody() {
        return ProblemDetail.forStatus(HttpStatus.REQUEST_TIMEOUT);
    }
}
