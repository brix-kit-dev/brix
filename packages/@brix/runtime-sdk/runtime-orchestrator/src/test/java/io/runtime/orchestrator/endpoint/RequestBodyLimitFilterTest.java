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
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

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
 * The body of a request to the host has a limit, whoever reads it, and nothing more than one byte beyond it is ever
 * read (standard-link plan §11.1, hardening item 6, D280).
 */
class RequestBodyLimitFilterTest {

    private static final int LIMIT = 20_000;

    private final RequestBodyLimitFilter filter = new RequestBodyLimitFilter(LIMIT);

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

            filter.doFilter(request, new MockHttpServletResponse(), (limited, answer) ->
                assertThrows(RequestBodyTooLargeException.class, () -> reading.getValue().of(limited),
                    reading.getKey()));

            assertEquals(0, request.read, reading.getKey());
        }
    }

    @Test
    void aBodyNobodyReadsIsNoFailure() throws Exception {
        Sent request = new Sent(Long.MAX_VALUE, true);
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, (limited, answer) -> ((MockHttpServletResponse) answer).setStatus(401));

        assertEquals(401, response.getStatus());
        assertEquals(0, request.read);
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
    void aLimitIsAtLeastOneByte() {
        for (long limit : new long[] {0, -1}) {
            IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> new RequestBodyLimitFilter(limit));
            assertTrue(refused.getMessage().contains("brix.runtime-shell.max-request-body-size"),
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
