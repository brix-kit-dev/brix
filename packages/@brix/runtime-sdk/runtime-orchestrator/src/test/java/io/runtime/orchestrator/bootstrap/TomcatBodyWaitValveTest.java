/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.bootstrap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Method;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import jakarta.servlet.ServletException;
import org.apache.catalina.connector.Connector;
import org.apache.catalina.connector.Request;
import org.apache.catalina.connector.Response;
import org.apache.catalina.valves.ValveBase;
import org.apache.coyote.ActionCode;
import org.apache.coyote.ActionHook;
import org.apache.coyote.InputBuffer;
import org.apache.tomcat.util.net.ApplicationBufferHandler;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.ErrorResponse;

import io.runtime.orchestrator.endpoint.RequestBodyLimitFilter;

/**
 * The valve that limits how long Tomcat's own reads of a body wait in all (standard-link plan §11.1, point 2b, D282),
 * on Tomcat's own request: the reads go through it as Tomcat's do when it reads a form or a multipart body.
 */
class TomcatBodyWaitValveTest {

    private static final Duration TIME = Duration.ofMillis(200);

    @Test
    void theReadsOfABodyWaitOnlyAsLongAsTheHostWaitsForItInAll() throws Exception {
        // The second read waits past the time: the next one fails at once, as when Tomcat's own wait for the next bytes
        // ends, and so does every one after it, though bytes are there; Tomcat's buffer is not read for them.
        Body body = new Body(5, 0, 250);
        Exchange exchange = new Exchange(body);

        List<Object> reads = exchange.through(new TomcatBodyWaitValve(TIME), 4);

        assertEquals(List.of(1, 1), reads.subList(0, 2));
        assertNull(ended(reads.get(2)).getCause());
        ended(reads.get(3));
        assertEquals(2, body.reads);
        assertEquals("aa", body.given.toString());
    }

    @Test
    void aBodyThatHasAllComeEndsAfterTheTimeToo() throws Exception {
        Body body = new Body(1, 250);
        Exchange exchange = new Exchange(body);

        List<Object> reads = exchange.through(new TomcatBodyWaitValve(TIME), 3);

        assertEquals(List.of(1, -1, -1), reads);
        assertEquals(3, body.reads);
    }

    @Test
    void theTimeIsTheRequestsThroughAllItsDispatches() throws Exception {
        // An asynchronous call that is dispatched again comes through the engine's valves again.
        Body body = new Body(5, 250);
        Exchange exchange = new Exchange(body);
        TomcatBodyWaitValve valve = new TomcatBodyWaitValve(TIME);

        assertEquals(List.of(1), exchange.through(valve, 1));
        List<Object> again = exchange.through(valve, 1);

        assertInstanceOf(SocketTimeoutException.class, again.get(0));
        assertEquals(1, body.reads);
    }

    @Test
    void tomcatsOwnBufferIsTheRequestsAgainAfterTheValve() throws Exception {
        // Tomcat keeps its request for the next one on the connection.
        Body body = new Body(5);
        Exchange exchange = new Exchange(body);
        TomcatBodyWaitValve valve = new TomcatBodyWaitValve(TIME);
        AtomicReference<InputBuffer> during = new AtomicReference<>();
        valve.setNext(new Next((request, response) -> during.set(request.getCoyoteRequest().getInputBuffer())));

        valve.invoke(exchange.request, null);

        assertNotSame(body, during.get());
        assertSame(body, exchange.coyote.getInputBuffer());

        valve.setNext(new Next((request, response) -> {
            throw new ServletException("the call failed");
        }));
        assertThrows(ServletException.class, () -> valve.invoke(exchange.request, null));
        assertSame(body, exchange.coyote.getInputBuffer());
    }

    @Test
    void aCallMayGoOnAsynchronouslyAndATimeTooLongToCountIsNoLimit() throws Exception {
        assertTrue(new TomcatBodyWaitValve(TIME).isAsyncSupported());

        for (Duration endless : new Duration[] {Duration.ofDays(1_000_000), Duration.ofSeconds(Long.MAX_VALUE)}) {
            Body body = new Body(1, 250);
            Exchange exchange = new Exchange(body);
            TomcatBodyWaitValve valve = new TomcatBodyWaitValve(endless);
            AtomicReference<InputBuffer> during = new AtomicReference<>();
            valve.setNext(new Next((request, response) -> during.set(request.getCoyoteRequest().getInputBuffer())));

            valve.invoke(exchange.request, null);

            assertSame(body, during.get(), endless.toString());
        }
    }

    @Test
    void aWaitThatEndedIsLoggedOnceForTheRequestUnlessTheFilterHasLoggedIt() throws Exception {
        String line = "event=request.body_timeout method=POST path=/forms timeout_ms=200";
        ListAppender<ILoggingEvent> logged = listen();
        try {
            // The valve's own end of the wait, which the request meets again in its next dispatch.
            Exchange refused = new Exchange(new Body(5, 250));
            TomcatBodyWaitValve valve = new TomcatBodyWaitValve(TIME);
            refused.through(valve, 2);
            refused.through(valve, 1);
            assertEquals(List.of(line), lines(logged));

            // Tomcat's own end of a wait for the next bytes, which ends the host's wait too and goes on as its cause.
            SocketTimeoutException tomcats = new SocketTimeoutException("Tomcat's own");
            Exchange ended = new Exchange(new Body(5, 0), tomcats);
            List<Object> reads = ended.through(new TomcatBodyWaitValve(TIME), 2);
            assertSame(tomcats, ended(reads.get(1)).getCause());
            assertEquals(List.of(line, line), lines(logged));

            // A request whose end the filter has logged, and one whose body came in time.
            Exchange filtered = new Exchange(new Body(5, 250));
            filtered.request.setAttribute(RequestBodyLimitFilter.TIMEOUT_LOGGED, Boolean.TRUE);
            filtered.through(new TomcatBodyWaitValve(TIME), 2);
            new Exchange(new Body(1)).through(new TomcatBodyWaitValve(TIME), 2);
            assertEquals(List.of(line, line), lines(logged));
        } finally {
            ((Logger) LoggerFactory.getLogger(TomcatBodyWaitValve.class)).detachAppender(logged);
        }
    }

    /**
     * The end of the host's wait: a {@link SocketTimeoutException}, for which Tomcat answers 408, that a host's
     * exception handler finds as an {@link ErrorResponse} of 408 among the causes of a failure.
     */
    private static SocketTimeoutException ended(Object read) {
        SocketTimeoutException ended = assertInstanceOf(SocketTimeoutException.class, read);
        assertEquals(HttpStatus.REQUEST_TIMEOUT, assertInstanceOf(ErrorResponse.class, read).getStatusCode());
        return ended;
    }

    private static ListAppender<ILoggingEvent> listen() {
        ListAppender<ILoggingEvent> logged = new ListAppender<>();
        logged.start();
        ((Logger) LoggerFactory.getLogger(TomcatBodyWaitValve.class)).addAppender(logged);
        return logged;
    }

    private static List<String> lines(ListAppender<ILoggingEvent> logged) {
        return logged.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
    }

    /**
     * Tomcat's buffer of a body of so many bytes, whose n-th read waits {@code pauses[n]} milliseconds first, and fails
     * as when Tomcat's own wait for the next bytes ends once the pauses are over, when it is given such a failure.
     */
    private static final class Body implements InputBuffer {

        private final long[] pauses;
        private final StringBuilder given = new StringBuilder();
        private SocketTimeoutException ended;
        private int left;
        private int reads;

        Body(int length, long... pauses) {
            this.left = length;
            this.pauses = pauses;
        }

        @Override
        public int doRead(ApplicationBufferHandler handler) throws IOException {
            if (ended != null && reads >= pauses.length) {
                throw ended;
            }
            long pause = reads < pauses.length ? pauses[reads] : 0;
            reads++;
            try {
                Thread.sleep(pause);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException(interrupted);
            }
            if (left == 0) {
                return -1;
            }
            left--;
            given.append('a');
            handler.setByteBuffer(ByteBuffer.wrap(new byte[] {'a'}));
            return 1;
        }

        @Override
        public int available() {
            return left;
        }
    }

    /** Tomcat's request with the body, which tells whether the body has all come, as Tomcat's processor does. */
    private static final class Exchange {

        private final org.apache.coyote.Request coyote = new org.apache.coyote.Request();
        private final Request request;

        Exchange(Body body) throws Exception {
            this(body, null);
        }

        Exchange(Body body, SocketTimeoutException ended) throws Exception {
            body.ended = ended;
            coyote.setResponse(new org.apache.coyote.Response());
            coyote.setMethod("POST");
            coyote.requestURI().setString("/forms");
            coyote.setInputBuffer(body);
            Method hook = org.apache.coyote.Request.class.getDeclaredMethod("setHook", ActionHook.class);
            hook.setAccessible(true);
            hook.invoke(coyote, (ActionHook) (code, param) -> {
                if (code == ActionCode.REQUEST_BODY_FULLY_READ) {
                    ((AtomicBoolean) param).set(body.left == 0);
                }
            });
            request = new Request(new Connector("HTTP/1.1"), coyote);
        }

        /** Invokes the valve with a next one that reads the body so many times, as Tomcat does, and what they gave. */
        List<Object> through(TomcatBodyWaitValve valve, int count) throws Exception {
            List<Object> reads = new ArrayList<>();
            valve.setNext(new Next((request, response) -> {
                Handler handler = new Handler();
                for (int read = 0; read < count; read++) {
                    try {
                        reads.add(request.getCoyoteRequest().doRead(handler));
                    } catch (IOException failed) {
                        reads.add(failed);
                    }
                }
            }));
            valve.invoke(request, null);
            return reads;
        }
    }

    /** What the valve hands the request on to. */
    private static final class Next extends ValveBase {

        private final Call call;

        Next(Call call) {
            super(true);
            this.call = call;
        }

        @Override
        public void invoke(Request request, Response response) throws IOException, ServletException {
            call.on(request, response);
        }
    }

    @FunctionalInterface
    private interface Call {

        void on(Request request, Response response) throws IOException, ServletException;
    }

    /** Where Tomcat's buffer puts the bytes of a read. */
    private static final class Handler implements ApplicationBufferHandler {

        private ByteBuffer buffer = ByteBuffer.allocate(0);

        @Override
        public void setByteBuffer(ByteBuffer buffer) {
            this.buffer = buffer;
        }

        @Override
        public ByteBuffer getByteBuffer() {
            return buffer;
        }

        @Override
        public void expand(int size) {
            // The buffer holds what one read gives.
        }
    }
}
