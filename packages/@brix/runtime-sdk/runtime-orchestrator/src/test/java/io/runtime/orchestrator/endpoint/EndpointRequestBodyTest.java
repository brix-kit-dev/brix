/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.endpoint;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.io.IOException;
import java.lang.reflect.Modifier;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.HttpMessageConverters;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import io.runtime.orchestrator.bootstrap.RequestBodyAutoConfiguration;
import io.runtime.sdk.capability.AuthCapability;
import io.runtime.sdk.capability.AuthenticatedPrincipal;
import io.runtime.sdk.plugin.EndpointHandler;
import io.runtime.sdk.plugin.EndpointInvocation;
import io.runtime.sdk.plugin.TraceContext;

/**
 * The controller hands the body to the dispatcher unread, which reads it only once the call has passed its access
 * checks (root BRX-RS-MANIFEST-022, 3.4.0; standard-link plan queue item 10, Q10b, D130 to D132). A JSON body is read
 * as Spring's JSON converter read it before, which a reference controller with {@code @RequestBody} shows; a body
 * that is not JSON text is an invalid request; a body of another content type is answered 415 as Spring answers it,
 * YAML now among them.
 */
class EndpointRequestBodyTest {

    /** A host's mapper, as Spring Boot and the runtime set it up. */
    private static final JsonMapper JSON = hostsMapper();
    private static final String TYPED = "/api/test/typed";
    private static final String PLAIN = "/api/test/plain";
    private static final String GUARDED = "/api/platform/guarded";
    private static final String PERMISSION = "platform:thing:create";
    private static final List<Map<String, String>> NOT_JSON = List.of(Map.of("path", "$", "rule", "json"));

    record Payment(BigDecimal amount, String name) {
    }

    private static JsonMapper hostsMapper() {
        try (var host = new AnnotationConfigApplicationContext(JacksonAutoConfiguration.class,
                RequestBodyAutoConfiguration.class)) {
            return host.getBean(JsonMapper.class);
        }
    }

    private final AtomicReference<Object> typedBody = new AtomicReference<>();
    private final AtomicReference<Object> plainBody = new AtomicReference<>();
    private final AtomicInteger handled = new AtomicInteger();
    private final List<String> spans = new CopyOnWriteArrayList<>();
    private final List<String> outcomes = new CopyOnWriteArrayList<>();

    final class Typed implements EndpointHandler<Payment, Map<String, Object>> {
        @Override
        public CompletionStage<Map<String, Object>> handle(EndpointInvocation<Payment> invocation) {
            handled.incrementAndGet();
            typedBody.set(invocation.body());
            return CompletableFuture.completedFuture(Map.of("ok", true));
        }
    }

    @Test
    void aTypedEndpointStillGetsEveryDecimalDigitTheClientWrote() throws Exception {
        String text = "{\"amount\": 12345678901234567.89, \"name\": \"café\"}";
        for (var charset : List.of(StandardCharsets.UTF_8, StandardCharsets.ISO_8859_1, StandardCharsets.UTF_16)) {
            MockHttpServletResponse answer = send(runtime(null), post(TYPED)
                .contentType("application/json;charset=" + charset.name()).content(text.getBytes(charset)));

            assertEquals(200, answer.getStatus(), answer.getContentAsString());
            assertEquals(new Payment(new BigDecimal("12345678901234567.89"), "café"), typedBody.getAndSet(null),
                charset.name());
        }
    }

    @Test
    void aBodyThatIsNotJsonTextIsAnInvalidRequestWhereSpringFailedBeforeTheDispatcher() throws Exception {
        // D131: the call's own envelope, one violation for the whole body, nothing of what it held.
        for (String text : List.of("{\"amount\": ", "{\"amount\": 1} {", "{\"amount\": 1} {}", "   ",
                "{\"amount\": tru}", "{'amount': 1}")) {
            for (String path : List.of(TYPED, PLAIN)) {
                assertEquals(400, springStatus(post(path).contentType(MediaType.APPLICATION_JSON).content(text)), text);
                MockHttpServletResponse answer = send(runtime(null),
                    post(path).contentType(MediaType.APPLICATION_JSON).content(text));

                assertInvalid(answer, path + " " + text);
                assertFalse(answer.getContentAsString().contains("amount"), answer.getContentAsString());
            }
        }
        assertEquals(0, handled.get());
    }

    @Test
    void aBodyInAnotherCharsetThanItSaysIsAnInvalidRequest() throws Exception {
        // Read as UTF-8, some of its characters would be lost, and what took their place stored.
        byte[] body = "{\"amount\": 1, \"name\": \"张三\"}".getBytes("GBK");
        for (String path : List.of(TYPED, PLAIN)) {
            assertEquals(400, springStatus(post(path).contentType(MediaType.APPLICATION_JSON).content(body)), path);
            assertInvalid(send(runtime(null), post(path).contentType(MediaType.APPLICATION_JSON).content(body)), path);
        }
        assertEquals(0, handled.get());

        assertEquals(200, send(runtime(null), post(TYPED).contentType("application/json;charset=GBK").content(body))
            .getStatus());
        assertEquals(new Payment(BigDecimal.ONE, "张三"), typedBody.get());
    }

    @Test
    void aBodyWithBytesThatAreNotOfTheCharsetItNamesIsAnInvalidRequest() throws Exception {
        // Point 4e of the 22: a system that writes GBK and says GB2312, which has no such character.
        byte[] body = "{\"amount\": 1, \"name\": \"朱镕基\"}".getBytes("GBK");
        for (String path : List.of(TYPED, PLAIN)) {
            assertInvalid(send(runtime(null), post(path).contentType("application/json;charset=GB2312").content(body)),
                path);
        }
        assertEquals(0, handled.get());

        // Jackson takes US-ASCII for the UTF-8 it is a part of, as it did for Spring's converter.
        assertEquals(200, send(runtime(null), post(TYPED).contentType("application/json;charset=US-ASCII")
            .content("{\"amount\": 1, \"name\": \"张三\"}".getBytes(StandardCharsets.UTF_8))).getStatus());
        assertEquals(new Payment(BigDecimal.ONE, "张三"), typedBody.get());
    }

    @Test
    void aBodyOfAnotherContentTypeIsAnswered415AsSpringAnswersItAndYamlNoLongerReads() throws Exception {
        // D132: answered as Spring answers a content type it does not read; D130: JSON only.
        List<MockHttpServletRequestBuilder> refused = List.of(
            post(PLAIN).contentType(MediaType.TEXT_PLAIN).content("{\"amount\": 1}"),
            post(PLAIN).contentType(MediaType.APPLICATION_XML).content("<amount>1</amount>"),
            post(PLAIN).contentType(MediaType.APPLICATION_FORM_URLENCODED).content("amount=1"),
            post(PLAIN).contentType(MediaType.ALL).content("{\"amount\": 1}"),
            post(PLAIN).content("{\"amount\": 1}"),
            post(PLAIN).contentType(MediaType.TEXT_PLAIN),
            post(TYPED).contentType(MediaType.TEXT_PLAIN).content("{\"amount\": 1}"));
        for (MockHttpServletRequestBuilder request : refused) {
            assertEquals(415, springStatus(request));
            assertEquals(415, send(runtime(null), request).getStatus());
        }
        MockHttpServletResponse invalidType = send(runtime(null), post(PLAIN).header("Content-Type", "not a type")
            .content("{\"amount\": 1}"));
        assertEquals(415, invalidType.getStatus());
        assertEquals(415, springStatus(post(PLAIN).header("Content-Type", "not a type").content("{\"amount\": 1}")));
        // Spring reads YAML when the host has the YAML module, as hosts do; the runtime does not.
        MockHttpServletRequestBuilder yaml = post(PLAIN).contentType("application/yaml").content("amount: 1\n");
        assertEquals(200, springStatus(yaml));
        assertEquals(415, send(runtime(null), yaml).getStatus());
        assertEquals(0, handled.get());
    }

    @Test
    void whatSpringIgnoredIsStillIgnored() throws Exception {
        // No body and no content type is no body; a GET's request is its query, whatever body it brought.
        JsonNode nothing = JSON.createObjectNode();
        assertEquals(200, send(runtime(null), post(PLAIN)).getStatus());
        assertEquals(nothing, plainBody.getAndSet(null));
        assertEquals(200,
            send(runtime(null), post(PLAIN).contentType(MediaType.APPLICATION_JSON).content("")).getStatus());
        assertEquals(nothing, plainBody.getAndSet(null));
        assertEquals(200, send(runtime(null), get(PLAIN).contentType(MediaType.TEXT_PLAIN).content("x")).getStatus());
        assertEquals(nothing, plainBody.getAndSet(null));
        assertEquals(200, send(runtime(null), get(PLAIN).content("x")).getStatus());
        assertEquals(nothing, plainBody.getAndSet(null));
        assertEquals(200, send(runtime(null), get(PLAIN).contentType(MediaType.APPLICATION_JSON)
            .content("{\"a\": 1}")).getStatus());
        assertEquals(nothing, plainBody.getAndSet(null));
        assertInvalid(send(runtime(null), get(PLAIN).contentType(MediaType.APPLICATION_JSON).content("{\"a\": ")),
            "a GET's JSON body that is not JSON text");
    }

    @Test
    void theJsonTextNullIsABodyThatIsNotAnObjectNotARequestWithoutABody() throws Exception {
        // Convergence list point 45k-2b-2: a body is read once, into the tree that keeps every decimal digit, and null
        // is not an object, as a list or a number is not. The host's mapper read it as no body before.
        for (String path : List.of(TYPED, PLAIN)) {
            for (String text : List.of("null", " null ", "[]", "1")) {
                MockHttpServletResponse answer = send(runtime(null),
                    post(path).contentType(MediaType.APPLICATION_JSON).content(text));

                assertEquals(400, answer.getStatus(), path + " " + text);
                JsonNode body = JSON.readTree(answer.getContentAsString());
                assertEquals(EndpointRequestInvalidException.CODE, body.get("errorCode").asString(), path + " " + text);
                assertEquals(List.of(Map.of("path", "$", "rule", "type")),
                    JSON.convertValue(body.get("violations"), List.class), path + " " + text);
            }
        }
        assertEquals(0, handled.get());
    }

    @Test
    void aDispatcherIsCalledOneWayWithTheBodyNotReadYet() {
        // Convergence list point 45k-2b-2: no way in takes a body read already, and a body has one reading, the tree
        // that keeps every decimal digit.
        List<String> ways = Arrays.stream(PluginEndpointDispatcher.class.getMethods())
            .filter(method -> method.getName().equals("invoke"))
            .map(method -> Arrays.stream(method.getParameterTypes()).map(Class::getSimpleName).toList().toString())
            .toList();
        assertEquals(List.of("[String, String, EndpointRequestBody, Map, Map, Consumer]"), ways);
        List<String> readings = Arrays.stream(EndpointRequestBody.class.getMethods())
            .filter(method -> !Modifier.isStatic(method.getModifiers()))
            .map(method -> method.getName() + ": " + method.getReturnType().getSimpleName())
            .toList();
        assertEquals(Set.of("receive: int", "read: JsonNode"), Set.copyOf(readings));
    }

    @Test
    void aBodyTellsHowManyBytesItHasBeforeItsTreeIsBuilt() {
        // Standard-link plan point 4g of the 22: the dispatcher builds the trees of few large bodies at once.
        String text = "{\"name\": \"café\"}";
        MockHttpServletRequest json = new MockHttpServletRequest("POST", TYPED);
        json.setContentType(MediaType.APPLICATION_JSON_VALUE);
        json.setContent(text.getBytes(StandardCharsets.UTF_8));
        EndpointRequestBody body = new ServletRequestBody(json, JSON);

        assertEquals(text.length() + 1, body.receive(1024));
        assertEquals("café", body.read(1024).get("name").asString());

        MockHttpServletRequest none = new MockHttpServletRequest("GET", PLAIN);
        assertEquals(0, new ServletRequestBody(none, JSON).receive(1024));
    }

    @Test
    void aCallTheAccessChecksRefuseIsNeverToldAboutItsBody() throws Exception {
        List<MockHttpServletRequestBuilder> bodies = List.of(
            post(GUARDED).contentType(MediaType.APPLICATION_JSON).content("{\"amount\": "),
            post(GUARDED).contentType(MediaType.TEXT_PLAIN).content("{\"amount\": 1}"),
            post(GUARDED).contentType("application/yaml").content("amount: 1\n"),
            post(GUARDED).contentType(MediaType.APPLICATION_FORM_URLENCODED).content("amount=1"),
            post(GUARDED).header("Content-Type", "not a type").content("{\"amount\": 1}"),
            post(GUARDED).content("{\"amount\": 1}"));
        for (MockHttpServletRequestBuilder request : bodies) {
            assertDenied(send(runtime(null), request), 401, EndpointAccessDeniedException.AUTHENTICATION_REQUIRED);
            assertDenied(send(runtime(platformAdmin(Set.of("platform:thing:read"))), request), 403,
                EndpointAccessDeniedException.PERMISSION_DENIED);
        }
        assertEquals(0, handled.get());

        // A call that passes them has its body read.
        assertInvalid(send(runtime(platformAdmin(Set.of(PERMISSION))), bodies.get(0)), "bad JSON");
        assertEquals(415, send(runtime(platformAdmin(Set.of(PERMISSION))), bodies.get(1)).getStatus());
        assertEquals(415, send(runtime(platformAdmin(Set.of(PERMISSION))), bodies.get(2)).getStatus());
        assertEquals(200, send(runtime(platformAdmin(Set.of(PERMISSION))),
            post(GUARDED).contentType(MediaType.APPLICATION_JSON).content("{\"amount\": 1}")).getStatus());
        assertEquals(1, handled.get());
    }

    @Test
    void theControllerReadsNoPartOfARefusedCallsBody() throws Exception {
        for (String type : List.of("application/json", "application/x-www-form-urlencoded", "multipart/form-data",
                "text/plain")) {
            HttpServletRequest request = servletPost(GUARDED, type);

            ResponseEntity<Object> answer = controller(null).dispatch(request);

            assertEquals(401, answer.getStatusCode().value(), type);
            verify(request, never()).getInputStream();
            verify(request, never()).getReader();
            verify(request, never()).getParts();
            // Asking for the parameters would have the servlet container parse a form or an upload.
            verify(request, never()).getParameterMap();
            verify(request, never()).getParameter(any());
        }
        // Nor a form's, once the call has passed its checks: its call ends in 415.
        HttpServletRequest form = servletPost(GUARDED, "application/x-www-form-urlencoded");
        assertThrows(HttpMediaTypeNotSupportedException.class,
            () -> controller(platformAdmin(Set.of(PERMISSION))).dispatch(form));
        verify(form, never()).getParameterMap();
        verify(form, never()).getInputStream();
    }

    @Test
    void aBodyLongerThanTheHostTakesIsTooLargeOnceTheCallPassedItsChecks() throws Exception {
        // Standard-link plan §11.1, hardening item 6, D280.
        String longest = "{\"amount\": 1}";
        RequestBodyLimitFilter limit = new RequestBodyLimitFilter(longest.length(), Duration.ofSeconds(30), 2 << 20);
        MockMvc granted = MockMvcBuilders.standaloneSetup(controller(platformAdmin(Set.of(PERMISSION))))
            .addFilters(limit).build();
        MockMvc nobody = MockMvcBuilders.standaloneSetup(controller(null)).addFilters(limit).build();

        assertEquals(200, send(granted, post(GUARDED).contentType(MediaType.APPLICATION_JSON).content(longest))
            .getStatus());
        for (MockHttpServletRequestBuilder request : List.of(post(GUARDED), post(TYPED), post(PLAIN), get(PLAIN))) {
            MockHttpServletResponse answer = send(granted, request.contentType(MediaType.APPLICATION_JSON)
                .content(longest + " "));

            assertDenied(answer, 413, EndpointRequestTooLargeException.CODE);
            assertEquals(List.of("errorCode", "message", "traceId"),
                List.copyOf(JSON.readTree(answer.getContentAsString()).propertyNames()));
        }
        assertEquals(1, handled.get());
        assertDenied(send(nobody, post(GUARDED).contentType(MediaType.APPLICATION_JSON).content(longest + " ")), 401,
            EndpointAccessDeniedException.AUTHENTICATION_REQUIRED);
        // A body of another content type, or of none, is not read: it is refused for that, whatever its length.
        assertEquals(415, send(granted, post(PLAIN).contentType(MediaType.TEXT_PLAIN).content(longest + " "))
            .getStatus());
        assertEquals(415, send(granted, post(PLAIN).content(longest + " ")).getStatus());

        String tooLarge = "413 " + EndpointRequestTooLargeException.CODE;
        String unsupported = "415 " + EndpointMediaTypeUnsupportedException.ERROR_TYPE;
        assertEquals(List.of("200 null", tooLarge, tooLarge, tooLarge, tooLarge,
            "401 " + EndpointAccessDeniedException.AUTHENTICATION_REQUIRED, unsupported, unsupported), spans);
        assertEquals(List.of("ok", "invalid", "invalid", "invalid", "invalid", "denied", "invalid", "invalid"),
            outcomes);
    }

    @Test
    void anEndpointThatAnyoneMayCallTakesAShortBodyOnly() throws Exception {
        // Standard-link plan §11.1, point 4a of the 22, D400.
        String longest = "{\"amount\": 1}" + " ".repeat(16 * 1024 - 13);
        MockMvc granted = runtime(platformAdmin(Set.of(PERMISSION)));

        for (String path : List.of(TYPED, PLAIN)) {
            assertEquals(200, send(granted, post(path).contentType(MediaType.APPLICATION_JSON).content(longest))
                .getStatus(), path);
            assertDenied(send(granted, post(path).contentType(MediaType.APPLICATION_JSON).content(longest + " ")), 413,
                EndpointRequestTooLargeException.CODE);
        }
        assertEquals(200, send(granted, post(GUARDED).contentType(MediaType.APPLICATION_JSON).content(longest + " "))
            .getStatus());

        // Nothing is read of one that is announced longer.
        HttpServletRequest announced = servletPost(TYPED, "application/json");
        when(announced.getContentLengthLong()).thenReturn(16L * 1024 + 1);
        assertEquals(413, controller(null).dispatch(announced).getStatusCode().value());
        verify(announced, never()).getInputStream();

        // One that announces no length, as a body sent in chunks does not, is read one byte further than it may go.
        MockHttpServletRequest inChunks = new MockHttpServletRequest("POST", TYPED) {
            @Override
            public long getContentLengthLong() {
                return -1;
            }
        };
        inChunks.setContentType(MediaType.APPLICATION_JSON_VALUE);
        inChunks.setContent((longest + "  ").getBytes(StandardCharsets.UTF_8));
        assertEquals(413, controller(null).dispatch(inChunks).getStatusCode().value());
        assertEquals(1, inChunks.getInputStream().available());
    }

    @Test
    void aBodyOfMoreJsonThanTheRuntimeTakesIsTooLargeHoweverShortItsTextIs() throws Exception {
        // Standard-link plan §11.1, point 4a of the 22, D400: 100,000 tokens in 150 KB of text.
        String most = "{\"a\":[" + "{},".repeat(49_997) + "1";
        MockMvc granted = runtime(platformAdmin(Set.of(PERMISSION)));

        assertEquals(200, send(granted, post(GUARDED).contentType(MediaType.APPLICATION_JSON).content(most + "]}"))
            .getStatus());
        assertDenied(send(granted, post(GUARDED).contentType(MediaType.APPLICATION_JSON).content(most + ",1]}")), 413,
            EndpointRequestTooLargeException.CODE);
        assertEquals(1, handled.get());
    }

    @Test
    void whatTheHostsMapperIgnoresAfterTheBodyIsStillIgnored() {
        // A host's mapper that reads as Jackson 2 did, as the platform's starter sets it up, ends with the body's value.
        JsonMapper asJackson2 = JsonMapper.builder().configureForJackson2().build();
        for (String text : List.of("{\"amount\": 1}}", "{\"amount\": 1}\0", "{\"amount\": 1} {\"amount\": 2}")) {
            MockHttpServletRequest request = new MockHttpServletRequest("POST", PLAIN);
            request.setContentType(MediaType.APPLICATION_JSON_VALUE);
            request.setContent(text.getBytes(StandardCharsets.UTF_8));

            assertEquals(1, new ServletRequestBody(request, asJackson2).read(1024).get("amount").intValue(), text);
        }
    }

    @Test
    void aBodyThatDoesNotComeInTimeIsLateOnceTheCallPassedItsChecks() throws Exception {
        // Standard-link plan §11.1, point 2a, D281: a byte every 20 ms would take 2 s; the host waits 100 ms in all.
        RequestBodyLimitFilter waiting = new RequestBodyLimitFilter(1024, Duration.ofMillis(100), 2 << 20);
        for (String path : List.of(GUARDED, TYPED, PLAIN)) {
            AtomicReference<ResponseEntity<Object>> answer = new AtomicReference<>();
            waiting.doFilter(slowly(path), new MockHttpServletResponse(), (limited, unused) -> answer.set(
                controller(platformAdmin(Set.of(PERMISSION))).dispatch((HttpServletRequest) limited)));
            assertEquals(408, answer.get().getStatusCode().value(), path);
        }
        // Root BRX-RS-MANIFEST-022: the caller is checked before anything of the request, how it comes included.
        AtomicReference<ResponseEntity<Object>> refused = new AtomicReference<>();
        waiting.doFilter(slowly(GUARDED), new MockHttpServletResponse(), (limited, unused) -> refused.set(
            controller(null).dispatch((HttpServletRequest) limited)));
        assertEquals(401, refused.get().getStatusCode().value());

        assertEquals(0, handled.get());
        String late = "408 " + EndpointRequestTimeoutException.CODE;
        assertEquals(List.of(late, late, late, "401 " + EndpointAccessDeniedException.AUTHENTICATION_REQUIRED), spans);
        assertEquals(List.of("invalid", "invalid", "invalid", "denied"), outcomes);
    }

    @Test
    void aBodyThatCannotBeReadIsAnInvalidRequestAndNoHandlerRuns() throws Exception {
        // Standard-link plan §11.1, point 2a, D281: Tomcat fails a read of a body in chunks it refuses, and has
        // answered 400 itself. A call without a Content-Type went on as one without a body: its handler ran, and what
        // it did stood, while the caller was told 400.
        for (String type : new String[] {null, MediaType.APPLICATION_JSON_VALUE}) {
            for (String path : List.of(GUARDED, TYPED, PLAIN)) {
                MockHttpServletRequest request = unreadable(path);
                request.setContentType(type);

                ResponseEntity<Object> answer = controller(platformAdmin(Set.of(PERMISSION))).dispatch(request);

                assertEquals(400, answer.getStatusCode().value(), path + " " + type);
            }
        }
        assertEquals(0, handled.get());
        String invalid = "400 " + EndpointRequestInvalidException.CODE;
        assertEquals(List.of(invalid, invalid, invalid, invalid, invalid, invalid), spans);
    }

    @Test
    void aQueryThatCannotBeReadIsAnInvalidRequestOnceTheCallPassedItsChecks() throws Exception {
        // Standard-link plan §11.1, point 45i: a caller who may not call learns nothing of it.
        MockHttpServletRequest request = new MockHttpServletRequest("POST", GUARDED);
        request.setQueryString("a=%zz");

        ResponseEntity<Object> refused = controller(null).dispatch(request);
        ResponseEntity<Object> invalid = controller(platformAdmin(Set.of(PERMISSION))).dispatch(request);
        // A percent code that is one, of bytes that are no UTF-8.
        request.setQueryString("a=%FF");
        request.setRequestURI(TYPED);
        ResponseEntity<Object> typed = controller(null).dispatch(request);

        assertEquals(401, refused.getStatusCode().value());
        for (ResponseEntity<Object> answer : List.of(invalid, typed)) {
            assertEquals(400, answer.getStatusCode().value());
            Map<?, ?> body = (Map<?, ?>) answer.getBody();
            assertEquals(EndpointRequestInvalidException.CODE, body.get("errorCode"));
            assertEquals(List.of(Map.of("path", "$", "rule", "query")), body.get("violations"));
        }
        request.setRequestURI("/api/test/nothing");
        assertEquals(404, assertThrows(ResponseStatusException.class, () -> controller(null).dispatch(request))
            .getStatusCode().value());
        assertEquals(0, handled.get());
        assertEquals(List.of("denied", "invalid", "invalid"), outcomes);
    }

    /** A request to {@code path} whose body fails every read, as Tomcat fails a body in chunks it refuses. */
    private static MockHttpServletRequest unreadable(String path) {
        ServletInputStream body = new ServletInputStream() {
            @Override
            public int read() throws IOException {
                throw new IOException("the chunk is refused");
            }

            @Override
            public boolean isFinished() {
                return false;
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
        MockHttpServletRequest request = new MockHttpServletRequest("POST", path) {
            @Override
            public ServletInputStream getInputStream() {
                return body;
            }
        };
        request.addHeader("Transfer-Encoding", "chunked");
        return request;
    }

    /**
     * A request with a JSON body, of announced length, that comes a byte every 20 ms, as a slow caller sends it: a read
     * returns what has come, as the servlet container's does.
     */
    private static MockHttpServletRequest slowly(String path) {
        byte[] content = ("{\"amount\": 1}" + " ".repeat(87)).getBytes(StandardCharsets.UTF_8);
        MockHttpServletRequest request = new MockHttpServletRequest("POST", path) {
            private final ServletInputStream body = new ServletInputStream() {
                private int next;

                @Override
                public int read() throws IOException {
                    byte[] one = new byte[1];
                    return read(one, 0, 1) < 0 ? -1 : one[0];
                }

                @Override
                public int read(byte[] target, int offset, int length) throws IOException {
                    if (length == 0) {
                        return 0;
                    }
                    if (next == content.length) {
                        return -1;
                    }
                    try {
                        Thread.sleep(20);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new java.io.InterruptedIOException();
                    }
                    target[offset] = content[next++];
                    return 1;
                }

                @Override
                public boolean isFinished() {
                    return next == content.length;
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

            @Override
            public ServletInputStream getInputStream() {
                return body;
            }
        };
        request.setContentType(MediaType.APPLICATION_JSON_VALUE);
        request.setContent(content);
        return request;
    }

    @Test
    void theSpanAndTheMetersRecordTheAnswer() throws Exception {
        MockMvc granted = runtime(platformAdmin(Set.of(PERMISSION)));

        send(granted, post(GUARDED).contentType(MediaType.TEXT_PLAIN).content("x"));
        send(granted, post(GUARDED).contentType(MediaType.APPLICATION_JSON).content("{"));
        send(runtime(null), post(GUARDED).contentType(MediaType.APPLICATION_JSON).content("{"));

        assertEquals(List.of("415 " + EndpointMediaTypeUnsupportedException.ERROR_TYPE,
            "400 " + EndpointRequestInvalidException.CODE,
            "401 " + EndpointAccessDeniedException.AUTHENTICATION_REQUIRED), spans);
        assertEquals(List.of("invalid", "invalid", "denied"), outcomes);
    }

    private void assertInvalid(MockHttpServletResponse answer, String what) throws Exception {
        assertEquals(400, answer.getStatus(), what);
        JsonNode body = JSON.readTree(answer.getContentAsString());
        assertEquals(List.of("errorCode", "message", "violations", "traceId"), List.copyOf(body.propertyNames()), what);
        assertEquals(EndpointRequestInvalidException.CODE, body.get("errorCode").asString(), what);
        assertEquals(NOT_JSON, JSON.convertValue(body.get("violations"), List.class), what);
    }

    private static void assertDenied(MockHttpServletResponse answer, int status, String code) throws Exception {
        assertEquals(status, answer.getStatus(), answer.getContentAsString());
        JsonNode body = JSON.readTree(answer.getContentAsString());
        assertEquals(code, body.get("errorCode").asString());
        assertFalse(body.has("violations"), answer.getContentAsString());
    }

    private static int springStatus(MockHttpServletRequestBuilder request) throws Exception {
        List<HttpMessageConverter<?>> converters = new ArrayList<>();
        HttpMessageConverters.forServer().registerDefaults()
            .withJsonConverter(new JacksonJsonHttpMessageConverter(JSON)).build().forEach(converters::add);
        return MockMvcBuilders.standaloneSetup(new SpringReading())
            .setMessageConverters(converters.toArray(HttpMessageConverter<?>[]::new)).build()
            .perform(request).andReturn().getResponse().getStatus();
    }

    /** The old controller's way: Spring reads the body before the method runs. */
    @RestController
    static final class SpringReading {

        private final AtomicReference<Object> body = new AtomicReference<>();

        @RequestMapping(path = "/**", method = {RequestMethod.GET, RequestMethod.POST})
        public ResponseEntity<Object> read(@RequestBody(required = false) Object read) {
            body.set(read);
            return ResponseEntity.ok(Map.of("ok", true));
        }
    }

    private static MockHttpServletResponse send(MockMvc mvc, MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request).andReturn().getResponse();
    }

    private MockMvc runtime(AuthCapability auth) {
        return MockMvcBuilders.standaloneSetup(controller(auth)).build();
    }

    private RuntimeShellEndpointController controller(AuthCapability auth) {
        EndpointTracing tracing = (route, caller) -> new EndpointTracing.EndpointSpan() {
            private final TraceContext trace = EndpointTracing.Traceparents.random();

            @Override
            public TraceContext trace() {
                return trace;
            }

            @Override
            public void finished(int status, String errorCode) {
                spans.add(status + " " + errorCode);
            }
        };
        EndpointMetrics metrics = new EndpointMetrics() {
            @Override
            public void finished(String pluginId, String endpointId, String outcome, Duration took) {
                outcomes.add(outcome);
            }
        };
        DefaultPluginEndpointDispatcher dispatcher = new DefaultPluginEndpointDispatcher(
            EndpointPolicies.Limits.defaults(Duration.ofSeconds(5)), TestEndpointCalls.DIRECT, JSON, tracing,
            metrics, () -> null);
        EndpointHandler<ObjectNode, Object> plain = TestEndpointHandlers.typed(invocation -> {
            handled.incrementAndGet();
            plainBody.set(invocation.body());
            return Map.of("ok", true);
        });
        EndpointAccessPolicy anyone = TestEndpointAccessPolicies.anonymous();
        dispatcher.replaceSnapshot(List.of(
            new EndpointRoute("test-plugin", "test.typed.v1", "POST", TYPED, anyone, new Typed(),
                TestEndpointContracts.any()),
            new EndpointRoute("test-plugin", "test.plain.v1", "POST", PLAIN, anyone, plain,
                TestEndpointContracts.any()),
            new EndpointRoute("test-plugin", "test.plain-read.v1", "GET", PLAIN, anyone, plain,
                TestEndpointContracts.any()),
            new EndpointRoute("test-plugin", "test.guarded.v1", "POST", GUARDED,
                TestEndpointAccessPolicies.platform(PERMISSION), plain, TestEndpointContracts.any())),
                TenantGrantTable.empty());
        return TestEndpointCalls.controller(dispatcher, () -> auth, JSON);
    }

    /** A servlet request whose body and parameters fail the test when anything reads them. */
    private static HttpServletRequest servletPost(String path, String contentType) throws Exception {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getMethod()).thenReturn("POST");
        when(request.getRequestURI()).thenReturn(path);
        when(request.getContextPath()).thenReturn("");
        when(request.getContentType()).thenReturn(contentType);
        when(request.getHeaderNames()).thenReturn(Collections.enumeration(List.of("content-type")));
        when(request.getHeaders("content-type")).thenReturn(Collections.enumeration(List.of(contentType)));
        when(request.getInputStream()).thenThrow(new AssertionError("the body was read"));
        when(request.getReader()).thenThrow(new AssertionError("the body was read"));
        return request;
    }

    private static AuthCapability platformAdmin(Set<String> permissions) {
        return new AuthCapability() {
            @Override
            public Principal getCurrentPrincipal() {
                return new Admin(permissions);
            }

            @Override
            public boolean hasPermission(String permission) {
                return false;
            }

            @Override
            public String getTenantId() {
                return null;
            }
        };
    }

    private record Admin(Set<String> permissions) implements AuthenticatedPrincipal {

        @Override
        public String getName() {
            return "1001";
        }

        @Override
        public String getUserId() {
            return "1001";
        }

        @Override
        public String getTenantId() {
            return null;
        }

        @Override
        public String getEmail() {
            return null;
        }

        @Override
        public String getTokenRole() {
            return "platform-admin";
        }

        @Override
        public String getTokenType() {
            return "access";
        }

        @Override
        public String getTokenScope() {
            return "PLATFORM";
        }

        @Override
        public Set<String> getPermissions() {
            return permissions;
        }
    }
}
