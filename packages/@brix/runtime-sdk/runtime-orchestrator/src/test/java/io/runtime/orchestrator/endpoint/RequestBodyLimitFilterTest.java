/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.endpoint;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.mock.web.DelegatingServletInputStream;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.filter.FormContentFilter;

/**
 * The body of a request to the host has a limit, whoever reads it, and nothing more than one byte beyond it is read for
 * a call (standard-link plan §11.1, hardening item 6, D280); the host waits for it only so long, and drops what a call
 * left of it within that time (point 2a, D281).
 */
class RequestBodyLimitFilterTest {

    private static final int LIMIT = 20_000;

    /** Spring Boot's {@code server.tomcat.max-swallow-size} unless set. */
    private static final long DROPPED = 2 * 1024 * 1024;

    private final RequestBodyLimitFilter filter = new RequestBodyLimitFilter(LIMIT, Duration.ofSeconds(30), DROPPED);

    /** Something that reads a body and says how long it was. */
    private interface Reading {
        long of(ServletRequest request) throws IOException;
    }

    /** The ways a reader can take: each passes the limit on its own. */
    private static Map<String, Reading> readings() {
        Map<String, Reading> readings = new LinkedHashMap<>();
        readings.put("readAllBytes", request -> request.getInputStream().readAllBytes().length);
        readings.put("transferTo", request -> request.getInputStream().transferTo(OutputStream.nullOutputStream()));
        readings.put("one byte at a time", request -> {
            InputStream body = request.getInputStream();
            long length = 0;
            while (body.read() != -1) {
                length++;
            }
            return length;
        });
        readings.put("skip", request -> {
            InputStream body = request.getInputStream();
            long length = 0;
            for (long skipped = body.skip(4096); skipped > 0; skipped = body.skip(4096)) {
                length += skipped;
            }
            return length;
        });
        readings.put("getReader", request -> request.getReader().transferTo(java.io.Writer.nullWriter()));
        return readings;
    }

    @Test
    void aBodyUpToTheLimitIsReadWhole() throws Exception {
        for (Map.Entry<String, Reading> reading : readings().entrySet()) {
            for (long length : new long[] {0, 1, LIMIT - 1, LIMIT}) {
                for (boolean announced : new boolean[] {true, false}) {
                    Sent request = new Sent(length, announced);
                    MockHttpServletResponse response = new MockHttpServletResponse();

                    filter.doFilter(request, response, (limited, answer) ->
                        assertEquals(length, reading.getValue().of(limited), reading.getKey()));

                    assertEquals(200, response.getStatus(), reading.getKey());
                }
            }
        }
    }

    @Test
    void aLongerBodyFailsWithOneByteMoreThanTheLimitRead() throws Exception {
        for (Map.Entry<String, Reading> reading : readings().entrySet()) {
            for (long length : new long[] {LIMIT + 1, Long.MAX_VALUE}) {
                Sent request = new Sent(length, false);

                filter.doFilter(request, new MockHttpServletResponse(), (limited, answer) -> {
                    RequestBodyTooLargeException tooLarge = assertThrows(RequestBodyTooLargeException.class,
                        () -> reading.getValue().of(limited), reading.getKey());
                    assertEquals(LIMIT, tooLarge.limit());
                    assertEquals(LIMIT + 1, request.read, reading.getKey());
                    // Whoever tries again gets no further.
                    if (!"getReader".equals(reading.getKey())) {
                        assertThrows(RequestBodyTooLargeException.class, () -> limited.getInputStream().read());
                    }
                    assertEquals(LIMIT + 1, request.read, reading.getKey());
                });
            }
        }
    }

    @Test
    void aLongerBodyThatIsAnnouncedIsNotReadAtAll() throws Exception {
        for (Map.Entry<String, Reading> reading : readings().entrySet()) {
            Sent request = new Sent(LIMIT + 1, true);

            filter.doFilter(request, new MockHttpServletResponse(), (limited, answer) -> {
                assertThrows(RequestBodyTooLargeException.class, () -> reading.getValue().of(limited),
                    reading.getKey());
                assertEquals(0, request.read, reading.getKey());
            });

            // After the call it is dropped, so that the caller gets to read the answer.
            assertEquals(LIMIT + 1, request.read, reading.getKey());
        }
    }

    @Test
    void aBodyNobodyReadsIsNoFailure() throws Exception {
        Sent request = new Sent(Long.MAX_VALUE, true);
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, (limited, answer) -> {
            ((MockHttpServletResponse) answer).setStatus(401);
            assertEquals(0, request.read);
        });

        assertEquals(401, response.getStatus());
        // As much of it as the servlet container would read and drop, and no more.
        assertEquals(DROPPED, request.read);
    }

    @Test
    void aFilterThatReadsTheBodyIsAnsweredFor() throws Exception {
        // Spring's filter for forms sent with PUT, PATCH or DELETE reads them whole, before any controller.
        for (String method : new String[] {"PUT", "PATCH", "DELETE"}) {
            Sent request = new Sent(Long.MAX_VALUE, false);
            request.setMethod(method);
            request.setContentType(MediaType.APPLICATION_FORM_URLENCODED_VALUE);
            MockHttpServletResponse response = new MockHttpServletResponse();
            AtomicBoolean passed = new AtomicBoolean();

            filter.doFilter(request, response, (limited, answer) -> new FormContentFilter().doFilter(limited, answer,
                (read, unused) -> passed.set(true)));

            assertEquals(413, response.getStatus(), method);
            assertFalse(passed.get(), method);
            assertTrue(request.read <= LIMIT + 1, method + " " + request.read);
        }
        // Once an answer is on its way its status stands.
        MockHttpServletResponse sent = new MockHttpServletResponse();
        assertThrows(RequestBodyTooLargeException.class, () -> filter.doFilter(new Sent(LIMIT + 1, true), sent,
            (limited, answer) -> {
                answer.flushBuffer();
                limited.getInputStream().read();
            }));
        assertEquals(200, sent.getStatus());
    }

    @Test
    void aSpringControllersBodyFailsWithTheStatusToAnswer() throws Exception {
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new Login()).addFilters(filter).build();
        String longest = "{\"identifier\": \"" + "a".repeat(LIMIT - 18) + "\"}";

        assertEquals(200, mvc.perform(post("/login").contentType(MediaType.APPLICATION_JSON).content(longest))
            .andReturn().getResponse().getStatus());
        Exception failure = mvc.perform(post("/login").contentType(MediaType.APPLICATION_JSON).content(longest + " "))
            .andReturn().getResolvedException();

        // The platform's GlobalExceptionHandler answers with the status of the first cause that is an I/O failure with
        // a status.
        assertInstanceOf(HttpMessageNotReadableException.class, failure);
        Throwable cause = failure;
        while (cause != null && !(cause instanceof ErrorResponse)) {
            cause = cause.getCause();
        }
        assertInstanceOf(RequestBodyTooLargeException.class, cause);
        assertInstanceOf(IOException.class, cause);
        assertEquals(413, ((ErrorResponse) cause).getStatusCode().value());
        assertEquals(413, ((ErrorResponse) cause).getBody().getStatus());

        // A controller that reads the stream itself, in a host without that handler: Spring answers the failure with
        // its status, as it is an ErrorResponse.
        assertEquals(200, mvc.perform(post("/raw").contentType(MediaType.TEXT_PLAIN).content("a".repeat(LIMIT)))
            .andReturn().getResponse().getStatus());
        assertEquals(413, mvc.perform(post("/raw").contentType(MediaType.TEXT_PLAIN).content("a".repeat(LIMIT + 1)))
            .andReturn().getResponse().getStatus());
    }

    @Test
    void aLimitIsAtLeastOneByteAndATimeAtLeastAMillisecond() {
        for (long limit : new long[] {0, -1}) {
            IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> new RequestBodyLimitFilter(limit, Duration.ofSeconds(30), DROPPED));
            assertTrue(refused.getMessage().contains("brix.runtime-shell.max-request-body-size"),
                refused.getMessage());
        }
        for (Duration timeout : new Duration[] {null, Duration.ZERO, Duration.ofNanos(999_999),
                Duration.ofSeconds(-1)}) {
            IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> new RequestBodyLimitFilter(LIMIT, timeout, DROPPED));
            assertTrue(refused.getMessage().contains("brix.runtime-shell.request-body-timeout"),
                refused.getMessage());
        }
    }

    record Identify(String identifier) {
    }

    /** A controller as the login pages have: Spring reads its body before the method runs. */
    @RestController
    static final class Login {

        @PostMapping("/login")
        public Map<String, Object> identify(@RequestBody Identify body) {
            return Map.of("length", body.identifier().length());
        }

        @PostMapping("/raw")
        public Map<String, Object> raw(HttpServletRequest request) throws IOException {
            return Map.of("length", request.getInputStream().readAllBytes().length);
        }
    }

    /** A request whose body is as long as it says or, unannounced, as long as it is read, and counts what was read. */
    private static final class Sent extends MockHttpServletRequest {

        private final long length;
        private final boolean announced;
        private final ServletInputStream body;
        private long read;

        Sent(long length, boolean announced) {
            super("POST", "/anything");
            this.length = length;
            this.announced = announced;
            this.body = new DelegatingServletInputStream(new InputStream() {
                @Override
                public int read() {
                    return read < Sent.this.length ? next() : -1;
                }

                @Override
                public int read(byte[] target, int offset, int wanted) {
                    if (wanted == 0) {
                        return 0;
                    }
                    int given = (int) Math.min(wanted, Sent.this.length - read);
                    if (given == 0) {
                        return -1;
                    }
                    java.util.Arrays.fill(target, offset, offset + given, (byte) 'a');
                    read += given;
                    return given;
                }

                private int next() {
                    read++;
                    return 'a';
                }
            });
            setCharacterEncoding(StandardCharsets.UTF_8.name());
        }

        @Override
        public long getContentLengthLong() {
            return announced ? length : -1;
        }

        @Override
        public int getContentLength() {
            return announced && length <= Integer.MAX_VALUE ? (int) length : -1;
        }

        @Override
        public ServletInputStream getInputStream() {
            return body;
        }
    }

    @Test
    void aBodyThatComesTooSlowlyFailsOnceTheHostHasWaitedForItAsLongAsItWaits() throws Exception {
        // Standard-link plan §11.1, point 2a, D281: a byte every 20 ms would take 8 s; the host waits 200 ms in all.
        // How many bytes come in that time is the machine's affair: on a busy one a single wait can last all of it.
        RequestBodyLimitFilter waiting = new RequestBodyLimitFilter(LIMIT, Duration.ofMillis(200), DROPPED);
        for (Map.Entry<String, Reading> reading : readings().entrySet()) {
            Slow request = new Slow(400, true, 20, 1, null);
            long started = System.nanoTime();

            waiting.doFilter(request, new MockHttpServletResponse(), (limited, answer) -> {
                RequestBodyTimeoutException late = assertThrows(RequestBodyTimeoutException.class,
                    () -> reading.getValue().of(limited), reading.getKey());
                assertEquals(Duration.ofMillis(200), late.timeout());
                assertEquals(408, late.getStatusCode().value());
                assertEquals(408, late.getBody().getStatus());
                assertInstanceOf(IOException.class, late);
                int given = request.given;
                assertTrue(given >= 1 && given < 100, reading.getKey() + " " + given);
                // Whoever tries again gets no further.
                if (!"getReader".equals(reading.getKey())) {
                    assertThrows(RequestBodyTimeoutException.class, () -> limited.getInputStream().read());
                }
                assertEquals(given, request.given, reading.getKey());
            });

            // Nor is anything dropped after the call: the time is up.
            assertTrue(request.given < 100, reading.getKey() + " " + request.given);
            assertTrue(System.nanoTime() - started < Duration.ofSeconds(4).toNanos(), reading.getKey());
        }
    }

    @Test
    void aBodyThatHasAllComeEndsAfterTheTimeToo() throws Exception {
        // Only the waits count, and a body that has all come needs none to end.
        RequestBodyLimitFilter waiting = new RequestBodyLimitFilter(LIMIT, Duration.ofMillis(200), DROPPED);
        Slow request = new Slow(10, true, 300, 10, null);

        waiting.doFilter(request, new MockHttpServletResponse(), (limited, answer) ->
            assertEquals(10, limited.getInputStream().readAllBytes().length));
    }

    @Test
    void theServletContainersOwnEndOfAWaitEndsTheBodysTimeToo() throws Exception {
        // Tomcat fails a read whose wait for the next bytes ended with its own exception, around this one.
        IOException containers = new IOException("wait ended", new SocketTimeoutException("Read timed out"));
        Slow request = new Slow(400, true, 0, 1, containers);

        filter.doFilter(request, new MockHttpServletResponse(), (limited, answer) -> {
            RequestBodyTimeoutException late = assertThrows(RequestBodyTimeoutException.class,
                () -> limited.getInputStream().read());
            assertEquals(containers, late.getCause());
            assertThrows(RequestBodyTimeoutException.class, () -> limited.getInputStream().read());
        });
        assertEquals(1, request.tried);

        // A caller that went away is no timeout.
        IOException gone = new IOException("Connection reset by peer");
        Slow left = new Slow(400, true, 0, 1, gone);
        filter.doFilter(left, new MockHttpServletResponse(), (limited, answer) ->
            assertEquals(gone, assertThrows(IOException.class, () -> limited.getInputStream().read())));
    }

    @Test
    void whatACallLeftOfABodyIsDroppedAfterIt() throws Exception {
        // As the servlet container would, so that a caller that sends all of its body first gets to read the answer.
        Sent unread = new Sent(100_000, true);
        filter.doFilter(unread, new MockHttpServletResponse(), (limited, answer) -> limited.getInputStream());
        assertEquals(100_000, unread.read);

        Sent half = new Sent(10_000, true);
        filter.doFilter(half, new MockHttpServletResponse(), (limited, answer) ->
            assertEquals(5_000, limited.getInputStream().readNBytes(5_000).length));
        assertEquals(10_000, half.read);

        // Whether the call found it too long, and whether it closed the stream.
        Sent tooLong = new Sent(100_000, false);
        tooLong.addHeader("Transfer-Encoding", "chunked");
        filter.doFilter(tooLong, new MockHttpServletResponse(), (limited, answer) -> {
            try (InputStream body = limited.getInputStream()) {
                assertThrows(RequestBodyTooLargeException.class, body::readAllBytes);
            }
            assertEquals(LIMIT + 1, tooLong.read);
        });
        assertEquals(100_000, tooLong.read);

        // At most as much as it is given; none at all, and all of it.
        Sent endless = new Sent(Long.MAX_VALUE, true);
        new RequestBodyLimitFilter(LIMIT, Duration.ofSeconds(30), 10_000).doFilter(endless,
            new MockHttpServletResponse(), (limited, answer) -> { });
        assertEquals(10_000, endless.read);
        Sent kept = new Sent(100_000, true);
        new RequestBodyLimitFilter(LIMIT, Duration.ofSeconds(30), 0).doFilter(kept, new MockHttpServletResponse(),
            (limited, answer) -> { });
        assertEquals(0, kept.read);
        Sent all = new Sent(5 * DROPPED, true);
        new RequestBodyLimitFilter(LIMIT, Duration.ofSeconds(30), -1).doFilter(all, new MockHttpServletResponse(),
            (limited, answer) -> { });
        assertEquals(5 * DROPPED, all.read);

        // A request that announces no body has none; nor is the body of a call that goes on after the filter dropped.
        Sent none = new Sent(100_000, false);
        filter.doFilter(none, new MockHttpServletResponse(), (limited, answer) -> { });
        assertEquals(0, none.read);
        Sent async = new Sent(100_000, true);
        async.setAsyncStarted(true);
        filter.doFilter(async, new MockHttpServletResponse(), (limited, answer) -> { });
        assertEquals(0, async.read);
    }

    @Test
    void whatACallLeftOfASlowBodyIsDroppedOnlyWhileTheTimeLasts() throws Exception {
        RequestBodyLimitFilter waiting = new RequestBodyLimitFilter(LIMIT, Duration.ofMillis(200), DROPPED);
        Slow request = new Slow(400, true, 20, 1, null);
        long started = System.nanoTime();

        waiting.doFilter(request, new MockHttpServletResponse(), (limited, answer) ->
            ((MockHttpServletResponse) answer).setStatus(401));

        assertTrue(request.given >= 1 && request.given < 100, "" + request.given);
        assertTrue(System.nanoTime() - started < Duration.ofSeconds(4).toNanos());
        // The time counts for the call and for what it left together.
        Slow read = new Slow(400, true, 20, 1, null);
        waiting.doFilter(read, new MockHttpServletResponse(), (limited, answer) ->
            assertEquals(5, limited.getInputStream().readNBytes(5).length));
        assertTrue(read.given >= 1 && read.given < 100, "" + read.given);
    }

    @Test
    void aFilterThatReadsASlowBodyIsAnsweredFor() throws Exception {
        RequestBodyLimitFilter waiting = new RequestBodyLimitFilter(LIMIT, Duration.ofMillis(200), DROPPED);
        Slow request = new Slow(400, true, 20, 1, null);
        request.setMethod("PUT");
        request.setContentType(MediaType.APPLICATION_FORM_URLENCODED_VALUE);
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean passed = new AtomicBoolean();

        waiting.doFilter(request, response, (limited, answer) -> new FormContentFilter().doFilter(limited, answer,
            (read, unused) -> passed.set(true)));

        assertEquals(408, response.getStatus());
        assertFalse(passed.get());
    }

    @Test
    void anAnswerTheServletContainerGaveWhenItsOwnWaitEndedIsLeftToIt() throws Exception {
        // Tomcat answers 408 itself when its own wait for the next bytes ends, and the answer it holds for its error
        // page counts as committed; rethrown, the failure turned the 408 into a 500, with an ERROR line in the log.
        IOException containers = new IOException("wait ended", new SocketTimeoutException("Read timed out"));
        Slow stalled = new Slow(400, true, 0, 1, containers);
        stalled.setMethod("PUT");
        stalled.setContentType(MediaType.APPLICATION_FORM_URLENCODED_VALUE);
        MockHttpServletResponse held = new MockHttpServletResponse();
        held.setCommitted(true);

        filter.doFilter(stalled, held, (limited, answer) -> new FormContentFilter().doFilter(limited, answer,
            (read, unused) -> { }));

        assertEquals(200, held.getStatus());
        // The host's own time ends without an answer of the container's: one already begun still fails.
        RequestBodyLimitFilter waiting = new RequestBodyLimitFilter(LIMIT, Duration.ofMillis(200), DROPPED);
        Slow slow = new Slow(400, true, 20, 1, null);
        slow.setMethod("PUT");
        slow.setContentType(MediaType.APPLICATION_FORM_URLENCODED_VALUE);
        MockHttpServletResponse begun = new MockHttpServletResponse();
        begun.setCommitted(true);
        assertThrows(RequestBodyTimeoutException.class, () -> waiting.doFilter(slow, begun,
            (limited, answer) -> new FormContentFilter().doFilter(limited, answer, (read, unused) -> { })));
    }

    @Test
    void aTimeTooLongToCountIsNoLimit() throws Exception {
        // One too long for nanoseconds failed every body with an ArithmeticException, though the host had started.
        for (Duration endless : new Duration[] {Duration.ofDays(1_000_000), Duration.ofSeconds(Long.MAX_VALUE)}) {
            RequestBodyLimitFilter patient = new RequestBodyLimitFilter(LIMIT, endless, DROPPED);
            patient.doFilter(new Sent(5, true), new MockHttpServletResponse(), (limited, answer) ->
                assertEquals(5, limited.getInputStream().readAllBytes().length));
            Sent unread = new Sent(5, true);
            patient.doFilter(unread, new MockHttpServletResponse(), (limited, answer) -> { });
            assertEquals(5, unread.read);
            assertTrue(new RequestBodyTimeoutException(endless, null).getMessage().contains(" ms "),
                endless.toString());
        }
    }

    @Test
    void aReadSurvivesAReadThatGaveNoBytes() throws Exception {
        // Tomcat gives a blocking read no bytes, once, when it refuses a chunk extension, and fails at the next one;
        // its own read of a single byte fails then with a BufferUnderflowException, a 500.
        filter.doFilter(gaps(0, 1), new MockHttpServletResponse(), (limited, answer) -> {
            InputStream body = limited.getInputStream();
            assertEquals('a', body.read());
            assertEquals(-1, body.read());
        });
        filter.doFilter(gaps(0, 3), new MockHttpServletResponse(), (limited, answer) -> {
            byte[] read = new byte[8];
            InputStream body = limited.getInputStream();
            assertEquals(3, body.read(read, 0, read.length));
            assertEquals(-1, body.read(read, 0, read.length));
        });
        // Spring's filter for forms sent with PUT reads them through the JDK's InputStreamReader, which takes no bytes
        // for a failure of its own: the host answered 500, with an ERROR in its log, where Tomcat had answered 400.
        MockHttpServletRequest form = gaps(0, 3);
        form.setMethod("PUT");
        form.setContentType(MediaType.APPLICATION_FORM_URLENCODED_VALUE);
        AtomicReference<String> parameters = new AtomicReference<>();
        filter.doFilter(form, new MockHttpServletResponse(), (limited, answer) -> new FormContentFilter().doFilter(
            limited, answer, (read, unused) -> parameters.set(read.getParameterMap().keySet().toString())));
        assertEquals("[aaa]", parameters.get());
        // No bytes twice is a failure, not a wait without end; nor can a read of one byte say that none is ready.
        filter.doFilter(gaps(0, 0, 1), new MockHttpServletResponse(), (limited, answer) ->
            assertEquals("the request's body gave a read no bytes",
                assertThrows(IOException.class, () -> limited.getInputStream().read()).getMessage()));
        filter.doFilter(gaps(0, 0, 1), new MockHttpServletResponse(), (limited, answer) ->
            assertEquals("the request's body gave a read no bytes", assertThrows(IOException.class,
                () -> limited.getInputStream().read(new byte[8], 0, 8)).getMessage()));
        // A read of no bytes asks for none; a read that does not wait may find none ready.
        filter.doFilter(gaps(0, 1), new MockHttpServletResponse(), (limited, answer) -> {
            InputStream body = limited.getInputStream();
            assertEquals(0, body.read(new byte[8], 0, 0));
            assertEquals('a', body.read());
        });
        filter.doFilter(gaps(0, 1), new MockHttpServletResponse(), (limited, answer) -> {
            ServletInputStream body = limited.getInputStream();
            body.setReadListener(new ReadListener() {
                @Override
                public void onDataAvailable() {
                }

                @Override
                public void onAllDataRead() {
                }

                @Override
                public void onError(Throwable failure) {
                }
            });
            assertEquals(0, body.read(new byte[8], 0, 8));
            assertEquals(1, body.read(new byte[8], 0, 8));
        });
        filter.doFilter(gaps(0, 1), new MockHttpServletResponse(), (limited, answer) -> {
            ServletInputStream body = limited.getInputStream();
            body.setReadListener(new ReadListener() {
                @Override
                public void onDataAvailable() {
                }

                @Override
                public void onAllDataRead() {
                }

                @Override
                public void onError(Throwable failure) {
                }
            });
            assertThrows(IllegalStateException.class, body::read);
        });
    }

    @Test
    void aListenerTheServletContainerCallsAtOnceReadsWithoutWaiting() throws Exception {
        // Tomcat calls a listener set on a thread that is not the request's before it returns, when bytes have come
        // already: a read there that gave no bytes was made once more, as a blocking one, and Tomcat failed it, as a
        // read that does not wait may not be made before isReady() says so.
        List<Integer> reads = new ArrayList<>();
        filter.doFilter(listening(false, 0, 3), new MockHttpServletResponse(), (limited, answer) -> {
            // Tomcat takes a listener only for a call that goes on asynchronously, and the filter drops nothing
            // after such a call.
            limited.startAsync();
            reading(limited.getInputStream(), reads);
        });
        assertEquals(List.of(0), reads);
        // A servlet container or a wrapper that takes a listener without asynchronous processing, which Tomcat
        // refuses: the filter still leaves the body to its reader, and reads none of it after the call.
        reads.clear();
        filter.doFilter(listening(false, 0, 3), new MockHttpServletResponse(), (limited, answer) ->
            reading(limited.getInputStream(), reads));
        assertEquals(List.of(0), reads);
        // A listener the servlet container refuses leaves the reads waiting, as they were.
        filter.doFilter(listening(true, 0, 1), new MockHttpServletResponse(), (limited, answer) -> {
            ServletInputStream body = limited.getInputStream();
            assertThrows(IllegalStateException.class, () -> body.setReadListener(null));
            assertEquals('a', body.read());
        });
    }

    /** Sets a listener on the body that reads what is ready of it and notes what each read gave. */
    private static void reading(ServletInputStream body, List<Integer> reads) {
        body.setReadListener(new ReadListener() {
            @Override
            public void onDataAvailable() throws IOException {
                while (body.isReady()) {
                    int read = body.read(new byte[8], 0, 8);
                    reads.add(read);
                    if (read < 0) {
                        return;
                    }
                }
            }

            @Override
            public void onAllDataRead() {
            }

            @Override
            public void onError(Throwable failure) {
            }
        });
    }

    /**
     * A request whose body gives its reads as {@link #gaps} does, but calls a listener at once, on the caller's
     * thread, as Tomcat does when bytes have come already, or refuses it; once it has one, after a read that gave no
     * bytes it is not ready, and fails a read, as Tomcat's is and does.
     */
    private static MockHttpServletRequest listening(boolean refuses, int... reads) {
        ServletInputStream body = new ServletInputStream() {
            private int next;
            private boolean listened;
            private boolean ready = true;

            @Override
            public int read() {
                throw new java.nio.BufferUnderflowException();
            }

            @Override
            public int read(byte[] target, int offset, int length) {
                if (listened && !ready) {
                    throw new IllegalStateException("a read that does not wait was made before isReady() said so");
                }
                int given = next < reads.length ? reads[next++] : -1;
                ready = given != 0;
                if (given > 0) {
                    java.util.Arrays.fill(target, offset, offset + given, (byte) 'a');
                }
                return given;
            }

            @Override
            public boolean isFinished() {
                return next >= reads.length;
            }

            @Override
            public boolean isReady() {
                return ready;
            }

            @Override
            public void setReadListener(ReadListener listener) {
                if (refuses) {
                    throw new IllegalStateException("the request is not asynchronous");
                }
                listened = true;
                try {
                    listener.onDataAvailable();
                } catch (IOException failed) {
                    throw new java.io.UncheckedIOException(failed);
                }
            }
        };
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/anything") {
            @Override
            public ServletInputStream getInputStream() {
                return body;
            }
        };
        request.addHeader("Transfer-Encoding", "chunked");
        request.setAsyncSupported(true);
        return request;
    }

    /** A request whose body gives its reads as many bytes as {@code reads} says, one after the other, and then ends. */
    private static MockHttpServletRequest gaps(int... reads) {
        ServletInputStream body = new ServletInputStream() {
            private int next;

            @Override
            public int read() {
                throw new java.nio.BufferUnderflowException();
            }

            @Override
            public int read(byte[] target, int offset, int length) {
                int given = next < reads.length ? reads[next++] : -1;
                if (given > 0) {
                    java.util.Arrays.fill(target, offset, offset + given, (byte) 'a');
                }
                return given;
            }

            @Override
            public boolean isFinished() {
                return next >= reads.length;
            }

            @Override
            public boolean isReady() {
                return true;
            }

            @Override
            public void setReadListener(ReadListener listener) {
            }
        };
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/anything") {
            @Override
            public ServletInputStream getInputStream() {
                return body;
            }
        };
        request.addHeader("Transfer-Encoding", "chunked");
        return request;
    }

    /**
     * A request whose body comes {@code step} bytes at a time, each after a pause, as a slow caller sends it; when it
     * is announced, it knows when it has all come, as Tomcat does.
     */
    private static final class Slow extends MockHttpServletRequest {

        private final int length;
        private final boolean announced;
        private final long pause;
        private final int step;
        private final IOException failure;
        private final ServletInputStream body;
        private volatile int given;
        private volatile int tried;
        private boolean ended;

        Slow(int length, boolean announced, long pause, int step, IOException failure) {
            super("POST", "/anything");
            this.length = length;
            this.announced = announced;
            this.pause = pause;
            this.step = step;
            this.failure = failure;
            this.body = new ServletInputStream() {
                @Override
                public int read() throws IOException {
                    byte[] one = new byte[1];
                    return read(one, 0, 1) < 0 ? -1 : one[0];
                }

                @Override
                public int read(byte[] target, int offset, int wanted) throws IOException {
                    tried++;
                    if (Slow.this.failure != null) {
                        throw Slow.this.failure;
                    }
                    if (Slow.this.given == Slow.this.length) {
                        ended = true;
                        return -1;
                    }
                    try {
                        Thread.sleep(Slow.this.pause);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new java.io.InterruptedIOException();
                    }
                    int bytes = Math.min(Math.min(wanted, Slow.this.step), Slow.this.length - Slow.this.given);
                    java.util.Arrays.fill(target, offset, offset + bytes, (byte) 'a');
                    Slow.this.given += bytes;
                    return bytes;
                }

                @Override
                public boolean isFinished() {
                    return Slow.this.announced ? Slow.this.given == Slow.this.length : ended;
                }

                @Override
                public boolean isReady() {
                    return true;
                }

                @Override
                public void setReadListener(ReadListener listener) {
                    throw new UnsupportedOperationException();
                }
            };
            setCharacterEncoding(StandardCharsets.UTF_8.name());
        }

        @Override
        public long getContentLengthLong() {
            return announced ? length : -1;
        }

        @Override
        public int getContentLength() {
            return announced ? length : -1;
        }

        @Override
        public ServletInputStream getInputStream() {
            return body;
        }
    }

    @Test
    void theRequestKeepsTheRulesOfTheServletSpecification() throws Exception {
        filter.doFilter(new Sent(5, true), new MockHttpServletResponse(), (limited, answer) -> {
            InputStream body = limited.getInputStream();
            assertEquals(body, limited.getInputStream());
            assertThrows(IllegalStateException.class, limited::getReader);
        });
        filter.doFilter(new Sent(5, true), new MockHttpServletResponse(), (limited, answer) -> {
            assertEquals(limited.getReader(), limited.getReader());
            assertThrows(IllegalStateException.class, limited::getInputStream);
            assertEquals("aaaaa", limited.getReader().readLine());
            assertEquals("POST", ((HttpServletRequest) limited).getMethod());
        });
    }
}
