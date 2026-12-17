/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.endpoint;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Limits how long the body of a request to the host's port may be (standard-link plan §11.1, hardening item 6, D280).
 * Without a limit a single caller, who need not have signed in, has the host read a body until its memory is used up.
 *
 * <p>The filter reads nothing itself. It hands on a request whose body fails with
 * {@link RequestBodyTooLargeException}: at the first read, before anything is read, when the request announces a longer
 * one in its {@code Content-Length}, and otherwise once the limit and one more byte have been read. So the limit holds
 * for whatever reads the body as a stream: the runtime's endpoints, a Spring controller, and Spring's filter for forms
 * sent with {@code PUT}, {@code PATCH} or {@code DELETE}. It counts only when the body is read, so a call to an
 * endpoint that fails its access checks is answered 401 or 403 however long its body is (root BRX-RS-MANIFEST-022),
 * unless the body is a form or multipart: those can be read before any access check, forms sent with {@code PUT},
 * {@code PATCH} or {@code DELETE} by Spring's filter, where this filter answers 413 when one is longer than the limit,
 * and the others by the servlet container as soon as a filter asks for a parameter or a part.</p>
 *
 * <p>The servlet container reads forms sent with {@code POST} and multipart bodies itself and has limits of its own for
 * them. After the answer it reads and drops up to {@code server.tomcat.max-swallow-size} of a body that is left, so that
 * the caller can read the answer. The management port has a servlet context of its own, without this filter.</p>
 *
 * @author Runtime SDK Team
 * @since 3.4.0
 */
public final class RequestBodyLimitFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(RequestBodyLimitFilter.class);

    private final long limit;

    /**
     * Creates the filter.
     *
     * @param limit how many bytes a body may have
     * @throws IllegalArgumentException when the limit is not positive
     */
    public RequestBodyLimitFilter(long limit) {
        if (limit < 1) {
            throw new IllegalArgumentException("brix.runtime-shell.max-request-body-size must be at least 1 byte");
        }
        this.limit = limit;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        try {
            chain.doFilter(new LimitedRequest(request, limit), response);
        } catch (RequestBodyTooLargeException tooLarge) {
            // Another filter read the body, as Spring's does for a form sent with PUT: no controller is there to answer.
            if (response.isCommitted()) {
                throw tooLarge;
            }
            log.warn("event=request.body_too_large method={} path={} limit_bytes={}", request.getMethod(),
                request.getRequestURI(), limit);
            response.sendError(HttpStatus.CONTENT_TOO_LARGE.value());
        }
    }

    /** The request with its body limited; the container's own reading of forms and parts stays the container's. */
    private static final class LimitedRequest extends HttpServletRequestWrapper {

        private final long limit;
        private ServletInputStream body;
        private BufferedReader reader;

        LimitedRequest(HttpServletRequest request, long limit) {
            super(request);
            this.limit = limit;
        }

        @Override
        public ServletInputStream getInputStream() throws IOException {
            if (reader != null) {
                throw new IllegalStateException("getReader() has been called already");
            }
            return body();
        }

        @Override
        public BufferedReader getReader() throws IOException {
            if (reader == null) {
                if (body != null) {
                    throw new IllegalStateException("getInputStream() has been called already");
                }
                String charset = getCharacterEncoding();
                reader = new BufferedReader(new InputStreamReader(body(), charset != null ? charset : "ISO-8859-1"));
            }
            return reader;
        }

        private ServletInputStream body() throws IOException {
            if (body == null) {
                body = new LimitedBody(super.getInputStream(), limit, getContentLengthLong() > limit);
            }
            return body;
        }
    }

    /** A body that fails once it turns out to be longer than the limit, and at every read after that. */
    private static final class LimitedBody extends ServletInputStream {

        private final ServletInputStream body;
        private final long limit;
        private long left;
        private boolean tooLarge;

        LimitedBody(ServletInputStream body, long limit, boolean tooLarge) {
            this.body = body;
            this.limit = limit;
            this.left = limit;
            this.tooLarge = tooLarge;
        }

        @Override
        public int read() throws IOException {
            refuseTooLarge();
            int read = body.read();
            count(read < 0 ? 0 : 1);
            return read;
        }

        @Override
        public int read(byte[] target, int offset, int length) throws IOException {
            refuseTooLarge();
            // One byte more than is left tells a body that ends at the limit from one that goes on.
            int read = body.read(target, offset, left < length ? (int) left + 1 : length);
            count(read);
            return read;
        }

        private void count(int read) throws IOException {
            if (read > 0) {
                left -= read;
                tooLarge = left < 0;
                refuseTooLarge();
            }
        }

        private void refuseTooLarge() throws IOException {
            if (tooLarge) {
                throw new RequestBodyTooLargeException(limit);
            }
        }

        @Override
        public int available() throws IOException {
            return body.available();
        }

        @Override
        public void close() throws IOException {
            body.close();
        }

        @Override
        public boolean isFinished() {
            return body.isFinished();
        }

        @Override
        public boolean isReady() {
            return body.isReady();
        }

        @Override
        public void setReadListener(ReadListener listener) {
            body.setReadListener(listener);
        }
    }
}
