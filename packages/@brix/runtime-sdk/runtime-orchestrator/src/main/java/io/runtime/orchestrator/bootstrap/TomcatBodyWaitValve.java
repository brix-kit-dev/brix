/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.bootstrap;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import jakarta.servlet.ServletException;
import org.apache.catalina.connector.Request;
import org.apache.catalina.connector.Response;
import org.apache.catalina.valves.ValveBase;
import org.apache.coyote.InputBuffer;
import org.apache.tomcat.util.net.ApplicationBufferHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponse;

import io.runtime.orchestrator.endpoint.RequestBodyLimitFilter;

/**
 * Limits how long Tomcat's own reads of the body of a request wait in all (standard-link plan §11.1, point 2b, D282).
 * Tomcat reads a form sent with {@code POST} itself as soon as anything asks for a parameter of the request, such as
 * the platform's filter for the tenant header, Spring Security or the identity provider's form endpoints, and a
 * multipart body as soon as anything asks for a part, as Spring's {@code DispatcherServlet} does before it looks for a
 * controller. Those reads do not go through the request that {@link RequestBodyLimitFilter} hands on, and each of them
 * waited for the next bytes as long as Tomcat waits once: a caller that sent such a body a byte at a time, who need not
 * have signed in, kept one of the host's request threads as long as it liked.
 *
 * <p>The valve counts how long the reads of a request's body wait, whoever makes them, through every dispatch of the
 * request. Once that reaches the host's time and the body has not all come, the next read fails with a
 * {@link SocketTimeoutException}, as one does when Tomcat's own wait for the next bytes ends, which ends the host's
 * wait too: Tomcat answers 408 itself, through the host's error page, when it was reading a multipart body for its
 * parts, 400 when it was reading one for the request's parameters, and closes the connection without an answer when it
 * was reading a form for them. The failure, the valve's or Tomcat's, is also a Spring {@link ErrorResponse} of 408, so
 * that a host's exception handler that finds it among the causes of a failure answers the same and takes it for no
 * failure of its own, as the platform's does when a controller then asks for the parts or the parameters again;
 * Tomcat's parser of multipart bodies drops it when the wait ends in the headers of a part, and the failure then has no
 * such cause. The filter counts the reads made through its request first, so it still answers those. Reads made while
 * the valve is not on the request's thread, such as those of a call that went on asynchronously, are counted by the
 * filter only.</p>
 *
 * <p>When a wait for the body ended, the valve's or Tomcat's own, the valve logs {@code event=request.body_timeout}
 * once for the request after its dispatch, unless the filter has logged it
 * ({@link RequestBodyLimitFilter#TIMEOUT_LOGGED}): a form read before the filter, as for the tenant header, would
 * otherwise leave no line of the host's own.</p>
 *
 * <p>While the valve is on a request, Tomcat's buffer of its body is the valve's. Tomcat's own form login, which puts
 * a saved body back into that buffer after the login, takes it for its own and fails; the host does not use it.</p>
 *
 * @author Runtime SDK Team
 * @since 3.4.0
 */
final class TomcatBodyWaitValve extends ValveBase {

    private static final Logger log = LoggerFactory.getLogger(TomcatBodyWaitValve.class);

    /** The note in which a request keeps its {@link Wait}, through all its dispatches. */
    private static final String WAIT = TomcatBodyWaitValve.class.getName() + ".wait";

    private final Duration timeout;
    private final long timeoutNanos;

    /**
     * Creates the valve, which lets a request go on asynchronously.
     *
     * @param timeout how long the reads of a body may wait in all; one too long to count in nanoseconds is no limit
     */
    TomcatBodyWaitValve(Duration timeout) {
        super(true);
        this.timeout = timeout;
        long nanos;
        try {
            nanos = timeout.toNanos();
        } catch (ArithmeticException tooLong) {
            nanos = Long.MAX_VALUE;
        }
        this.timeoutNanos = nanos;
    }

    @Override
    public void invoke(Request request, Response response) throws IOException, ServletException {
        org.apache.coyote.Request coyote = request.getCoyoteRequest();
        InputBuffer body = coyote.getInputBuffer();
        if (timeoutNanos == Long.MAX_VALUE || body instanceof Timed) {
            getNext().invoke(request, response);
            return;
        }
        Wait wait = (Wait) request.getNote(WAIT);
        if (wait == null) {
            wait = new Wait();
            request.setNote(WAIT, wait);
        }
        coyote.setInputBuffer(new Timed(coyote, body, wait));
        try {
            getNext().invoke(request, response);
        } finally {
            // Tomcat keeps its request for the next one on the connection.
            coyote.setInputBuffer(body);
            if (wait.ended && request.getAttribute(RequestBodyLimitFilter.TIMEOUT_LOGGED) == null
                    && wait.logged.compareAndSet(false, true)) {
                log.warn("event=request.body_timeout method={} path={} timeout_ms={}", request.getMethod(),
                    request.getRequestURI(), timeout.toMillis());
            }
        }
    }

    /** How long the reads of a request's body have waited, and whether a wait of them ended. */
    private static final class Wait {

        private final AtomicLong waited = new AtomicLong();
        private final AtomicBoolean logged = new AtomicBoolean();
        private volatile boolean ended;
    }

    /** Tomcat's buffer of a request's body, whose reads wait only while the host's time lasts. */
    private final class Timed implements InputBuffer {

        private final org.apache.coyote.Request request;
        private final InputBuffer body;
        private final Wait wait;

        Timed(org.apache.coyote.Request request, InputBuffer body, Wait wait) {
            this.request = request;
            this.body = body;
            this.wait = wait;
        }

        @Override
        public int doRead(ApplicationBufferHandler handler) throws IOException {
            // The wait is up: a body that has all come still ends, without a wait.
            if (wait.waited.get() >= timeoutNanos && !request.isFinished()) {
                wait.ended = true;
                throw new Ended(timeout, null);
            }
            long started = System.nanoTime();
            try {
                return body.doRead(handler);
            } catch (SocketTimeoutException tomcats) {
                // Tomcat's own wait for the next bytes ended, which is no longer than the host's time: so did the
                // host's.
                wait.ended = true;
                throw new Ended(timeout, tomcats);
            } finally {
                wait.waited.addAndGet(System.nanoTime() - started);
            }
        }

        @Override
        public int available() {
            return body.available();
        }
    }

    /**
     * The end of the host's wait for the body of a request: a {@link SocketTimeoutException}, for which Tomcat answers
     * 408, that is also a Spring {@link ErrorResponse} of 408, as the filter's {@code RequestBodyTimeoutException} is.
     */
    private static final class Ended extends SocketTimeoutException implements ErrorResponse {

        private static final long serialVersionUID = 1L;

        /**
         * Creates the failure.
         *
         * @param timeout how long the host waits for a body
         * @param tomcats Tomcat's own end of a wait for the next bytes, or {@code null} when the host's time ended it
         */
        Ended(Duration timeout, SocketTimeoutException tomcats) {
            super((tomcats == null ? "the host stopped waiting for the body of the request"
                : "Tomcat stopped waiting for the next bytes of the body of the request")
                + ", which the host waits for " + timeout.toMillis() + " ms in all");
            if (tomcats != null) {
                initCause(tomcats);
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
}
