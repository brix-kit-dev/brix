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
import java.net.SocketTimeoutException;
import java.time.Duration;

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
 * Limits the body of a request to the host's port: how long it may be (standard-link plan §11.1, hardening item 6,
 * D280) and how long the host waits for it (point 2a, D281). Without them a single caller, who need not have signed in,
 * has the host read a body until its memory is used up, or keeps one of its request threads with a body that comes a
 * byte at a time.
 *
 * <p>While the call runs the filter reads nothing itself. It hands on a request whose body fails with
 * {@link RequestBodyTooLargeException}: at the first read, before anything is read, when the request announces a longer
 * one in its {@code Content-Length}, and otherwise once the limit and one more byte have been read. The body fails with
 * {@link RequestBodyTimeoutException} once the reads have waited for it as long as the host waits in all, or when the
 * servlet container's own wait for the next bytes ends first. So the limits hold for whatever reads the body as a
 * stream: the runtime's endpoints, a Spring controller, and Spring's filter for forms sent with {@code PUT},
 * {@code PATCH} or {@code DELETE}. They count only when the body is read, so a call to an endpoint that fails its
 * access checks is answered 401 or 403 however long or slow its body is (root BRX-RS-MANIFEST-022), unless the body is
 * a form or multipart: those can be read before any access check, forms sent with {@code PUT}, {@code PATCH} or
 * {@code DELETE} by Spring's filter, where this filter answers 413 or 408 when one is too long or too slow, unless the
 * servlet container's own wait ended and it has answered 408 itself, and the others by the servlet container as soon as
 * a filter asks for a parameter or a part. How long one read waits is the servlet container's: once for the next bytes
 * of a body with a {@code Content-Length}, and for a body sent in chunks once for each byte of a chunk's size line that
 * has not come, which the runtime's auto-configuration keeps to 15 on Tomcat.</p>
 *
 * <p>After the call the filter reads and drops what the call left of the body, as the servlet container would, so that
 * a caller that sends all of its body before it reads the answer gets to read it: at most as many bytes as it is given,
 * and only while the time the host waits for the body lasts; the end of the answer goes out after that. A body that the
 * call reads without waiting is left to its reader. The servlet container is to read once more at most after the answer
 * and close the connection; the runtime's auto-configuration sets Tomcat up so. It reads forms sent with {@code POST}
 * and multipart bodies itself, with limits of its own and not through this filter's request; the runtime's
 * auto-configuration has Tomcat count the waits of those reads too, against the same time, and log their end when this
 * filter has not ({@link #TIMEOUT_LOGGED}, point 2b, D282). The management port has a servlet context of its own,
 * without this filter.</p>
 *
 * @author Runtime SDK Team
 * @since 3.4.0
 */
public final class RequestBodyLimitFilter extends OncePerRequestFilter {

    /**
     * The request attribute that the filter sets when it logs that a wait for the body of the request ended,
     * {@code event=request.body_timeout}, so that the host logs it once (standard-link plan §11.1, point 2b, D282).
     */
    public static final String TIMEOUT_LOGGED = RequestBodyLimitFilter.class.getName() + ".timeoutLogged";

    private static final Logger log = LoggerFactory.getLogger(RequestBodyLimitFilter.class);

    /** How deep a failure's causes are looked through for the servlet container's own end of a wait. */
    private static final int CAUSES = 32;

    private final long limit;
    private final Duration timeout;
    private final long dropped;

    /**
     * Creates the filter.
     *
     * @param limit how many bytes a body may have
     * @param timeout how long the host waits for a body, in all; one too long to count in nanoseconds is no limit
     * @param dropped how many bytes of a body the call left the filter reads and drops after it; negative for no limit
     * @throws IllegalArgumentException when the limit is not positive or the time is shorter than a millisecond
     */
    public RequestBodyLimitFilter(long limit, Duration timeout, long dropped) {
        if (limit < 1) {
            throw new IllegalArgumentException("brix.runtime-shell.max-request-body-size must be at least 1 byte");
        }
        if (timeout == null || timeout.compareTo(Duration.ofMillis(1)) < 0) {
            throw new IllegalArgumentException("brix.runtime-shell.request-body-timeout must be at least 1 ms");
        }
        this.limit = limit;
        this.timeout = timeout;
        this.dropped = dropped;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        LimitedRequest limited = new LimitedRequest(request, limit, timeout);
        try {
            chain.doFilter(limited, response);
        } catch (RequestBodyTooLargeException tooLarge) {
            // Another filter read the body, as Spring's does for a form sent with PUT: no controller is there to answer.
            if (response.isCommitted()) {
                throw tooLarge;
            }
            log.warn("event=request.body_too_large method={} path={} limit_bytes={}", request.getMethod(),
                request.getRequestURI(), limit);
            response.sendError(HttpStatus.CONTENT_TOO_LARGE.value());
        } catch (RequestBodyTimeoutException late) {
            // When the servlet container's own wait for the next bytes ended, it has answered 408 itself, or failed the
            // answer it had begun: rethrown, the failure would only turn its 408 into a 500.
            if (!limited.endedByContainer()) {
                if (response.isCommitted()) {
                    throw late;
                }
                response.sendError(HttpStatus.REQUEST_TIMEOUT.value());
            }
        } finally {
            if (!request.isAsyncStarted()) {
                limited.dropTheRest(dropped);
                if (limited.late()) {
                    request.setAttribute(TIMEOUT_LOGGED, Boolean.TRUE);
                    log.warn("event=request.body_timeout method={} path={} timeout_ms={}", request.getMethod(),
                        request.getRequestURI(), RequestBodyTimeoutException.millis(timeout));
                }
            }
        }
    }

    /** The request with its body limited; the container's own reading of forms and parts stays the container's. */
    private static final class LimitedRequest extends HttpServletRequestWrapper {

        private final long limit;
        private final Duration timeout;
        private LimitedBody body;
        private BufferedReader reader;

        LimitedRequest(HttpServletRequest request, long limit, Duration timeout) {
            super(request);
            this.limit = limit;
            this.timeout = timeout;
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

        private LimitedBody body() throws IOException {
            if (body == null) {
                body = new LimitedBody(super.getInputStream(), limit, timeout, getContentLengthLong() > limit);
            }
            return body;
        }

        boolean late() {
            return body != null && body.late;
        }

        boolean endedByContainer() {
            return body != null && body.ended;
        }

        /** Reads and drops what is left of a body the request announces, as {@link LimitedBody#dropTheRest} says. */
        void dropTheRest(long most) {
            if (getContentLengthLong() <= 0 && getHeader("Transfer-Encoding") == null) {
                return;
            }
            try {
                body();
            } catch (IOException | IllegalStateException unreadable) {
                return;
            }
            body.dropTheRest(most);
        }
    }

    /**
     * A body that fails once it turns out to be longer than the limit, or once the host has waited for it as long as it
     * waits, and at every read after that.
     */
    private static final class LimitedBody extends ServletInputStream {

        private final ServletInputStream body;
        private final long limit;
        private final Duration timeout;
        private final long timeoutNanos;
        private long left;
        private boolean tooLarge;
        private long waited;
        private boolean late;
        private boolean ended;
        private volatile boolean nonBlocking;
        private boolean closed;

        LimitedBody(ServletInputStream body, long limit, Duration timeout, boolean tooLarge) {
            this.body = body;
            this.limit = limit;
            this.timeout = timeout;
            this.timeoutNanos = nanos(timeout);
            this.left = limit;
            this.tooLarge = tooLarge;
        }

        /** Reads a byte as {@link #read(byte[], int, int)} does; Tomcat's own read of one byte fails on no bytes. */
        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            int read = read(one, 0, 1);
            if (read == 0) {
                // Only a read that does not wait gives no bytes here.
                throw new IllegalStateException("no byte of the request's body is ready");
            }
            return read < 0 ? -1 : one[0] & 0xFF;
        }

        /**
         * Reads as the servlet container does, within the limits. Tomcat gives a blocking read no bytes, once, when it
         * refuses a chunk extension, and fails at the next one: a reader of characters such as the JDK's
         * {@code InputStreamReader} would take the no bytes for a failure of its own, so the read is made once more.
         */
        @Override
        public int read(byte[] target, int offset, int length) throws IOException {
            refuse();
            // One byte more than is left tells a body that ends at the limit from one that goes on.
            int asked = left < length ? (int) left + 1 : length;
            int read = timed(target, offset, asked);
            if (read == 0 && length > 0 && !nonBlocking) {
                refuse();
                read = timed(target, offset, asked);
                if (read == 0) {
                    throw new IOException("the request's body gave a read no bytes");
                }
            }
            count(read);
            return read;
        }

        private void count(int read) throws IOException {
            if (read > 0) {
                left -= read;
                tooLarge = left < 0;
                if (tooLarge) {
                    throw new RequestBodyTooLargeException(limit);
                }
            }
        }

        private void refuse() throws IOException {
            if (closed) {
                throw new IOException("the request's body has been closed");
            }
            if (tooLarge) {
                throw new RequestBodyTooLargeException(limit);
            }
            // The wait is up: a body that has all come still ends, without a wait.
            if (late || (waited >= timeoutNanos && !body.isFinished())) {
                late = true;
                throw new RequestBodyTimeoutException(timeout, null);
            }
        }

        /**
         * Reads from the body and counts the time the read took. The servlet container's own end of a wait for the
         * next bytes ends the body's time too: Tomcat has then answered 408 already.
         */
        private int timed(byte[] target, int offset, int length) throws IOException {
            long started = System.nanoTime();
            try {
                return body.read(target, offset, length);
            } catch (IOException failed) {
                if (endedWaiting(failed)) {
                    late = true;
                    ended = true;
                    throw new RequestBodyTimeoutException(timeout, failed);
                }
                throw failed;
            } finally {
                waited += System.nanoTime() - started;
            }
        }

        /** The time in nanoseconds; a time too long for them, about 292 years, is no limit. */
        private static long nanos(Duration time) {
            try {
                return time.toNanos();
            } catch (ArithmeticException tooLong) {
                return Long.MAX_VALUE;
            }
        }

        private static boolean endedWaiting(Throwable failed) {
            Throwable cause = failed;
            for (int depth = 0; cause != null && depth < CAUSES; depth++) {
                if (cause instanceof SocketTimeoutException) {
                    return true;
                }
                cause = cause.getCause();
            }
            return false;
        }

        /**
         * Reads and drops what is left of the body, whether or not it is longer than the limit: at most {@code most}
         * bytes, or all of it when {@code most} is negative, and only while the time the host waits for the body lasts.
         * It stops at the first failure, such as a caller that went away. A body read without waiting is its reader's.
         */
        void dropTheRest(long most) {
            if (nonBlocking) {
                return;
            }
            byte[] scratch = new byte[8192];
            long dropped = 0;
            try {
                while (!late && (most < 0 || dropped < most) && !body.isFinished()) {
                    if (waited >= timeoutNanos) {
                        late = true;
                        return;
                    }
                    int read = timed(scratch, 0, most < 0 ? scratch.length : (int) Math.min(scratch.length,
                        most - dropped));
                    if (read < 0) {
                        return;
                    }
                    dropped += read;
                }
            } catch (IOException gone) {
                // The caller went away, or the container's wait ended, which timed(..) marks as late: nothing to drop.
            }
        }

        @Override
        public int available() throws IOException {
            return body.available();
        }

        /**
         * Closes the body for the call only: what the call left of it is still read and dropped after the call, which a
         * closed stream of the servlet container would refuse.
         */
        @Override
        public void close() {
            closed = true;
        }

        @Override
        public boolean isFinished() {
            return body.isFinished();
        }

        @Override
        public boolean isReady() {
            return body.isReady();
        }

        /**
         * Hands the listener on; the reads do not wait from then on, and are known as such before it is handed on,
         * since Tomcat calls the listener before it returns when bytes have come already and the caller is not the
         * request's thread.
         */
        @Override
        public void setReadListener(ReadListener listener) {
            boolean before = nonBlocking;
            nonBlocking = true;
            try {
                body.setReadListener(listener);
            } catch (RuntimeException refused) {
                nonBlocking = before;
                throw refused;
            }
        }
    }
}
