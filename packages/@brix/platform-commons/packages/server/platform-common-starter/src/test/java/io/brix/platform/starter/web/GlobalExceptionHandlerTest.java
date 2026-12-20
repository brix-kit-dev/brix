/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.starter.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.ByteArrayInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.net.SocketException;
import java.nio.charset.MalformedInputException;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.catalina.connector.ClientAbortException;
import org.apache.tomcat.util.http.InvalidParameterException;
import org.apache.tomcat.util.http.fileupload.FileUploadException;
import org.apache.tomcat.util.http.fileupload.impl.IOFileUploadException;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.mock.http.MockHttpInputMessage;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.server.ResponseStatusException;

class GlobalExceptionHandlerTest {

    /** What the host's limit on request bodies fails a read with: an I/O failure that knows its status. */
    private static final class TooLarge extends IOException implements ErrorResponse {

        private static final long serialVersionUID = 1L;

        @Override
        public HttpStatusCode getStatusCode() {
            return HttpStatus.CONTENT_TOO_LARGE;
        }

        @Override
        public ProblemDetail getBody() {
            return ProblemDetail.forStatus(HttpStatus.CONTENT_TOO_LARGE);
        }
    }

    /** What the host's time limit on request bodies fails a read with: an I/O failure that knows its status. */
    private static final class Late extends IOException implements ErrorResponse {

        private static final long serialVersionUID = 1L;

        @Override
        public HttpStatusCode getStatusCode() {
            return HttpStatus.REQUEST_TIMEOUT;
        }

        @Override
        public ProblemDetail getBody() {
            return ProblemDetail.forStatus(HttpStatus.REQUEST_TIMEOUT);
        }
    }

    @Test
    void aBodyThatIsTooLongIsAnsweredWithTheStatusOfItsCauseAndAnyOtherUnreadableOneWith400() {
        // Standard-link plan §11.1, hardening item 6, D280: such a body used to be answered 500, with its stack trace
        // in the log, as one that is not JSON was.
        assertEquals("413 PLATFORM-V-002", unreadable(new TooLarge()));
        assertEquals("413 PLATFORM-V-002", unreadable(new RuntimeException("as the JSON mapper wraps it", new TooLarge())));
        assertEquals("400 PLATFORM-V-001", unreadable(new IOException("the connection is gone")));
        assertEquals("400 PLATFORM-V-001", unreadable(new RuntimeException("Unexpected end-of-input")));
        assertEquals("400 PLATFORM-V-001", unreadable(null));
        // Only a failure to read the body counts, not any other status in the causes.
        assertEquals("400 PLATFORM-V-001", unreadable(new ResponseStatusException(HttpStatus.CONFLICT)));
        RuntimeException first = new RuntimeException("first");
        RuntimeException second = new RuntimeException("second", first);
        first.initCause(second);
        assertEquals("400 PLATFORM-V-001", assertTimeoutPreemptively(Duration.ofSeconds(5), () -> unreadable(first)));
    }

    private static String unreadable(Throwable cause) {
        var response = new GlobalExceptionHandler().handleHttpMessageNotReadableException(
            new HttpMessageNotReadableException("not readable", cause, new MockHttpInputMessage(new byte[0])),
            new MockHttpServletRequest("POST", "/auth/api/identify"));
        return response.getStatusCode().value() + " " + response.getBody().getCode();
    }

    @Test
    void aBodyThatDidNotArriveInTimeIsAnswered408WithTheCodeForIt() throws Exception {
        // Standard-link plan §11.1, point 2a, D281: it would have been 500, as any other failure of a controller.
        assertEquals("408 PLATFORM-V-003", unreadable(new Late()));
        assertEquals("408 PLATFORM-V-003", unreadable(new RuntimeException("as the JSON mapper wraps it", new Late())));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new Login())
            .setControllerAdvice(new GlobalExceptionHandler())
            .addFilters(new Waiting())
            .build();

        mvc.perform(post("/identify").contentType(MediaType.APPLICATION_JSON).content("{\"identifier\":\"a\"}"))
            .andExpect(status().is(408)).andExpect(jsonPath("$.code").value("PLATFORM-V-003"));
        mvc.perform(post("/raw").contentType(MediaType.TEXT_PLAIN).content("a"))
            .andExpect(status().is(408)).andExpect(jsonPath("$.code").value("PLATFORM-V-003"));
    }

    @Test
    void theStatusThatAControllerThrowsIsKeptAndItsReasonStaysInTheHost() throws Exception {
        Map<HttpStatus, String> answers = Map.of(
            // An unpublished path, as the HTTP Dispatcher refuses it.
            HttpStatus.NOT_FOUND, "404 PLATFORM-B-001 WARN",
            // Standard-link plan §11.1, hardening item 6, D280, and point 2a, D281: each has a code of its own.
            HttpStatus.CONTENT_TOO_LARGE, "413 PLATFORM-V-002 WARN",
            HttpStatus.REQUEST_TIMEOUT, "408 PLATFORM-V-003 WARN",
            // Point 45j-4: the line in the log of a failure of the host's has its trace.
            HttpStatus.SERVICE_UNAVAILABLE, "503 CAPABILITY-S-001 ERROR with its trace");
        for (Map.Entry<HttpStatus, String> answer : answers.entrySet()) {
            assertEquals(answer.getValue(), answer(
                host(new Failing(new ResponseStatusException(answer.getKey(), "a reason"))), post("/failing")));
        }

        host(new Failing(new ResponseStatusException(HttpStatus.NOT_FOUND, "a reason"))).perform(post("/failing"))
            .andExpect(jsonPath("$.message").value("Target resource not found"));
    }

    @Test
    void aRequestThatSpringRefusesKeepsItsStatusAndCostsTheLogOneLine() throws Exception {
        // Standard-link plan §11.1, point 45j-4: an Accept header that no answer fits was a failure of the host's. On
        // the enterprise host each such request of anybody's left up to 133 lines in the log and had no body.
        MockMvc mvc = host(new Login());
        Map<String, String> answers = new LinkedHashMap<>();
        answers.put("a page", answer(mvc, get("/page?number=1")));
        answers.put("a page as a picture", answer(mvc, get("/page?number=1").accept(MediaType.IMAGE_PNG)));
        answers.put("an Accept header that is none", answer(mvc, get("/page?number=1").header("Accept", "foo")));
        answers.put("no number", answer(mvc, get("/page")));
        answers.put("a number that is none", answer(mvc, get("/page?number=one")));
        answers.put("another method", answer(mvc, put("/identify")));
        answers.put("another content type", answer(mvc, post("/raw-json").contentType("text/plain").content("a")));

        Map<String, String> expected = new LinkedHashMap<>();
        expected.put("a page", "200 no code, no line");
        expected.put("a page as a picture", "406 PLATFORM-V-001 WARN");
        expected.put("an Accept header that is none", "406 PLATFORM-V-001 WARN");
        expected.put("no number", "400 PLATFORM-V-001 WARN");
        expected.put("a number that is none", "400 PLATFORM-V-001 WARN");
        expected.put("another method", "405 PLATFORM-V-001 WARN");
        expected.put("another content type", "415 PLATFORM-V-001 WARN");
        assertEquals(expected, answers);
        // The caller learns what would be taken.
        mvc.perform(get("/page")).andExpect(jsonPath("$.message").value("Required parameter 'number' is not present."));
        mvc.perform(put("/identify")).andExpect(header().string(HttpHeaders.ALLOW, "POST"));
        mvc.perform(post("/raw-json").contentType("text/plain").content("a"))
            .andExpect(header().string(HttpHeaders.ACCEPT, "application/json"));
    }

    @Test
    void aControllerIsAnswered413WhenTheHostRefusesItsBodyWhetherItTakesItWithRequestBodyOrReadsItItself()
            throws Exception {
        // Standard-link plan §11.1, hardening item 6, D280: Spring wraps the refusal when it reads a @RequestBody, and a
        // controller that reads the stream itself throws it as it is; either way the caller is told why.
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new Login())
            .setControllerAdvice(new GlobalExceptionHandler())
            .addFilters(new Limit())
            .build();
        String longest = "{\"identifier\":\"" + "a".repeat(Limit.BYTES - 17) + "\"}";

        mvc.perform(post("/identify").contentType(MediaType.APPLICATION_JSON).content(longest))
            .andExpect(status().isOk());
        mvc.perform(post("/identify").contentType(MediaType.APPLICATION_JSON).content(longest + " "))
            .andExpect(status().is(413)).andExpect(jsonPath("$.code").value("PLATFORM-V-002"));
        mvc.perform(post("/raw").contentType(MediaType.TEXT_PLAIN).content("a".repeat(Limit.BYTES)))
            .andExpect(status().isOk());
        mvc.perform(post("/raw").contentType(MediaType.TEXT_PLAIN).content("a".repeat(Limit.BYTES + 1)))
            .andExpect(status().is(413)).andExpect(jsonPath("$.code").value("PLATFORM-V-002"));
        mvc.perform(post("/identify").contentType(MediaType.APPLICATION_JSON).content("not json"))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("PLATFORM-V-001"));
        // Any other failure of a controller is still an internal one.
        mvc.perform(post("/broken").contentType(MediaType.TEXT_PLAIN).content("a"))
            .andExpect(status().isInternalServerError()).andExpect(jsonPath("$.code").value("PLATFORM-S-001"));
    }

    @Test
    void aRequestThatSpringOrTomcatCannotReadIsNoFailureOfTheHosts() throws Exception {
        // Standard-link plan §11.1, point 45i: Tomcat answered such a request itself as long as a filter of the host's
        // asked for a parameter before Spring did. Without that filter it was answered 500, with a stack trace.
        String broken = "400 PLATFORM-V-001 WARN";
        String tooLong = "413 PLATFORM-V-002 WARN";
        String late = "408 PLATFORM-V-003 WARN";
        String hosts = "500 PLATFORM-S-001 ERROR with its trace";
        Map<Exception, String> answers = Map.ofEntries(
            Map.entry(new MultipartException("parts", new FileUploadException("no boundary")), broken),
            Map.entry(new MultipartException("parts", new ClientAbortException(new SocketException("reset"))), broken),
            Map.entry(new MultipartException("the head of a part", new IllegalArgumentException("name=x;y")), broken),
            Map.entry(new MultipartException("a controller that takes a file got no parts"), broken),
            Map.entry(new MissingServletRequestPartException("file"), broken),
            Map.entry(new MultipartException("parts", new Late()), late),
            Map.entry(new MaxUploadSizeExceededException(1), tooLong),
            Map.entry(new InvalidParameterException("=x"), broken),
            Map.entry(new InvalidParameterException("a=%ff", new MalformedInputException(1)), broken),
            Map.entry(new InvalidParameterException(new Late()), late),
            Map.entry(new InvalidParameterException("a form that is too long", 413), tooLong),
            // What broke is the host: its directory for uploads is gone, its disk is full, or its code.
            Map.entry(new MultipartException("parts", new IOException("no upload location")), hosts),
            Map.entry(new MultipartException("parts", new IOFileUploadException("", new IOException("full"))), hosts),
            Map.entry(new MultipartException("parts", new FileNotFoundException("no permission")), hosts),
            Map.entry(new InvalidParameterException(new IOException("no upload location")), hosts),
            Map.entry(new MultipartException("parts", new NullPointerException()), hosts),
            Map.entry(new IllegalStateException("a failure of the controller's own"), hosts));
        for (Map.Entry<Exception, String> answer : answers.entrySet()) {
            assertEquals(answer.getValue(), answer(host(new Failing(answer.getKey())), post("/failing")),
                answer.getKey().toString());
        }
        // Spring takes a failure whose text has "request" and "big" in it for a body that is too long, so the line
        // names what failed: an operator then sees the directory for uploads that cannot be written.
        ListAppender<ILoggingEvent> lines = linesOf(() -> new GlobalExceptionHandler().handleUnreadableRequest(
            new MaxUploadSizeExceededException(-1, new FileNotFoundException("/mnt/big/1.tmp (Permission denied)")),
            new MockHttpServletRequest("POST", "/files")));
        assertEquals("[GlobalExceptionHandler] Request not readable: status=413, code=PLATFORM-V-002, "
            + "cause=java.io.FileNotFoundException, path=/files", lines.list.get(0).getFormattedMessage());
    }

    private static MockMvc host(Object controller) {
        return MockMvcBuilders.standaloneSetup(controller).setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    /** The status and the code that a request is answered with, and every warning and error it leaves in the log. */
    private static String answer(MockMvc mvc, RequestBuilder request) throws Exception {
        AtomicReference<MockHttpServletResponse> response = new AtomicReference<>();
        ListAppender<ILoggingEvent> lines = linesOf(() -> response.set(mvc.perform(request).andReturn().getResponse()));

        String body = response.get().getContentAsString();
        String code = body.contains("\"code\"") ? JsonPath.read(body, "$.code") + " " : "no code, ";
        String logged = lines.list.stream().filter(line -> line.getLevel().isGreaterOrEqual(Level.WARN))
            .map(line -> line.getLevel() + (line.getThrowableProxy() == null ? "" : " with its trace"))
            .collect(Collectors.joining(", "));
        return response.get().getStatus() + " " + code + (logged.isEmpty() ? "no line" : logged);
    }

    /** What anything writes to the log meanwhile, Spring too. */
    private static ListAppender<ILoggingEvent> linesOf(Work work) throws Exception {
        Logger log = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        ListAppender<ILoggingEvent> lines = new ListAppender<>();
        lines.start();
        log.addAppender(lines);
        try {
            work.run();
        } finally {
            log.detachAppender(lines);
        }
        return lines;
    }

    private interface Work {

        void run() throws Exception;
    }

    /** A controller whose request fails. */
    @RestController
    private record Failing(Exception failure) {

        @PostMapping("/failing")
        Map<String, Object> read() throws Exception {
            throw failure;
        }
    }

    record Identify(String identifier) {
    }

    /** Controllers of a host with the platform's starter, as those of the login pages. */
    @RestController
    static final class Login {

        @PostMapping("/identify")
        public Map<String, Object> identify(@RequestBody Identify body) {
            return Map.of("length", body.identifier().length());
        }

        @GetMapping("/page")
        public Map<String, Object> page(@RequestParam("number") int number) {
            return Map.of("number", number);
        }

        @PostMapping(path = "/raw-json", consumes = MediaType.APPLICATION_JSON_VALUE)
        public Map<String, Object> rawJson() {
            return Map.of();
        }

        @PostMapping("/raw")
        public Map<String, Object> raw(HttpServletRequest request) throws IOException {
            return Map.of("length", request.getInputStream().readAllBytes().length);
        }

        @PostMapping("/broken")
        public Map<String, Object> broken() throws IOException {
            throw new IOException("the disk is full");
        }
    }

    /** The host's limit as the runtime sets it: a body longer than {@link #BYTES} fails at its first read. */
    private static final class Limit extends OncePerRequestFilter {

        static final int BYTES = 64;

        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                throws ServletException, IOException {
            byte[] body = request.getInputStream().readAllBytes();
            chain.doFilter(new HttpServletRequestWrapper(request) {
                @Override
                public ServletInputStream getInputStream() {
                    return new Refusing(new ByteArrayInputStream(body), body.length > BYTES ? new TooLarge() : null);
                }
            }, response);
        }
    }

    /** The host's time limit as the runtime sets it, for a body that does not come: its first read fails. */
    private static final class Waiting extends OncePerRequestFilter {

        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                throws ServletException, IOException {
            chain.doFilter(new HttpServletRequestWrapper(request) {
                @Override
                public ServletInputStream getInputStream() {
                    return new Refusing(InputStream.nullInputStream(), new Late());
                }
            }, response);
        }
    }

    private static final class Refusing extends ServletInputStream {

        private final InputStream body;
        private final IOException refusal;

        Refusing(InputStream body, IOException refusal) {
            this.body = body;
            this.refusal = refusal;
        }

        @Override
        public int read() throws IOException {
            if (refusal != null) {
                throw refusal;
            }
            return body.read();
        }

        @Override
        public boolean isFinished() {
            return refusal == null;
        }

        @Override
        public boolean isReady() {
            return true;
        }

        @Override
        public void setReadListener(ReadListener listener) {
            throw new UnsupportedOperationException();
        }
    }
}
