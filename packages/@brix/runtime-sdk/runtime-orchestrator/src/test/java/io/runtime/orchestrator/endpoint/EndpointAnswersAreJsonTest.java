/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.endpoint;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Function;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import io.runtime.sdk.plugin.EndpointHandler;
import io.runtime.sdk.plugin.EndpointInvocation;

/**
 * Every answer of an endpoint is JSON, whatever the caller's {@code Accept} header says (convergence list point
 * 45k-2c), as every answer to what Spring refuses is (D306). The controller answers once the handler has run and its
 * writes have committed: an {@code Accept} the answer did not match turned it into a 406, and a refusal into a 406, or
 * into a 401 without a body when the header could not be read.
 */
class EndpointAnswersAreJsonTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String CREATE = "brix://schemas/test-endpoints/create-thing-request/1.0.0";
    private static final String THING = "brix://schemas/test-endpoints/thing/1.0.0";
    private static final String BY_ID = "brix://schemas/test-endpoints/thing-by-id-request/1.0.0";
    private static final String PUBLIC_THINGS = "/api/public/things";
    private static final String PLATFORM_THINGS = "/api/platform/things";
    private static final String LAMP = "{\"name\": \"lamp\", \"size\": 2}";
    private static final String THE_LAMP = "{\"id\": \"t-1\", \"name\": \"lamp\"}";
    /** A media type the host has nothing for, and a header it cannot read. */
    private static final List<String> ACCEPTS = List.of("image/png", "foo");

    record CreateThing(String name, int size, List<String> tags) {
    }

    record Thing(String id, String name) {
    }

    private final AtomicInteger handled = new AtomicInteger();

    final class CreateHandler implements EndpointHandler<CreateThing, Thing> {
        @Override
        public CompletionStage<Thing> handle(EndpointInvocation<CreateThing> invocation) {
            handled.incrementAndGet();
            return CompletableFuture.completedFuture(new Thing("t-1", invocation.body().name()));
        }
    }

    final class RemoveHandler implements EndpointHandler<JsonNode, Void> {
        @Override
        public CompletionStage<Void> handle(EndpointInvocation<JsonNode> invocation) {
            handled.incrementAndGet();
            return CompletableFuture.completedFuture(null);
        }
    }

    @Test
    void aHandlersAnswerIsJsonWhateverAcceptSays() throws Exception {
        MockMvc mvc = mvc(dispatcher());

        for (String accept : ACCEPTS) {
            assertJson(send(mvc, PUBLIC_THINGS, accept), 201, THE_LAMP, accept);
        }
        assertEquals(ACCEPTS.size(), handled.get());
    }

    @Test
    void aRefusalIsJsonWhateverAcceptSays() throws Exception {
        MockMvc mvc = mvc(dispatcher());

        for (String accept : ACCEPTS) {
            MockHttpServletResponse refused = send(mvc, PLATFORM_THINGS, accept);

            assertEquals(401, refused.getStatus(), accept);
            assertJsonType(refused, accept);
            assertEquals(EndpointAccessDeniedException.AUTHENTICATION_REQUIRED,
                JSON.readTree(refused.getContentAsString()).get("errorCode").asString(), accept);
        }
        assertEquals(0, handled.get());
    }

    @Test
    void aReplayedAnswerAndAHostDispatchersOwnAreJsonWhateverAcceptSays() throws Exception {
        // A host may provide its own PluginEndpointDispatcher: it answers as the runtime's does.
        JsonNode kept = JSON.readTree(THE_LAMP);
        MockMvc mvc = mvc(new Answering(path -> PUBLIC_THINGS.equals(path)
            ? new EndpointResponse(201, kept, true)
            : new EndpointResponse(200, JSON.valueToTree(Map.of("ok", true)))));

        for (String accept : ACCEPTS) {
            MockHttpServletResponse replayed = send(mvc, PUBLIC_THINGS, accept);
            MockHttpServletResponse own = send(mvc, "/api/public/others", accept);

            assertJson(replayed, 201, THE_LAMP, accept);
            assertEquals("true", replayed.getHeader(EndpointReplay.REPLAYED_HEADER), accept);
            assertJson(own, 200, "{\"ok\": true}", accept);
            assertNull(own.getHeader(EndpointReplay.REPLAYED_HEADER), accept);
        }
    }

    @Test
    void anAnswerWithoutABodyHasNoContentType() throws Exception {
        MockMvc mvc = mvc(dispatcher());

        for (String accept : ACCEPTS) {
            MockHttpServletResponse removed = mvc.perform(delete(PUBLIC_THINGS + "/t-9")
                    .header(HttpHeaders.ACCEPT, accept))
                .andReturn().getResponse();

            assertEquals(204, removed.getStatus(), accept);
            assertNull(removed.getContentType(), accept);
            assertEquals("", removed.getContentAsString(), accept);
        }
        assertEquals(ACCEPTS.size(), handled.get());
    }

    private static MockHttpServletResponse send(MockMvc mvc, String path, String accept) throws Exception {
        return mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(LAMP)
                .header(HttpHeaders.ACCEPT, accept))
            .andReturn().getResponse();
    }

    private static void assertJson(MockHttpServletResponse response, int status, String body, String accept)
            throws Exception {
        assertEquals(status, response.getStatus(), accept);
        assertJsonType(response, accept);
        assertEquals(JSON.readTree(body), JSON.readTree(response.getContentAsString()), accept);
    }

    private static void assertJsonType(MockHttpServletResponse response, String accept) {
        String type = response.getContentType();
        assertTrue(type != null && MediaType.APPLICATION_JSON.equalsTypeAndSubtype(MediaType.parseMediaType(type)),
            accept + ": " + type);
    }

    /** Through the controller and Spring MVC, as a host answers. */
    private static MockMvc mvc(PluginEndpointDispatcher dispatcher) {
        return MockMvcBuilders.standaloneSetup(TestEndpointCalls.controller(dispatcher, () -> null, JSON))
            .build();
    }

    private DefaultPluginEndpointDispatcher dispatcher() {
        DefaultPluginEndpointDispatcher dispatcher =
            TestEndpointCalls.dispatcher(Duration.ofSeconds(5), TestEndpointCalls.DIRECT, JSON);
        dispatcher.replaceSnapshot(List.of(
            new EndpointRoute("test-plugin", "test.public-things.create.v1", "POST", PUBLIC_THINGS,
                TestEndpointAccessPolicies.anonymous(), new CreateHandler(),
                new EndpointContract(CREATE, THING, 201)),
            new EndpointRoute("test-plugin", "test.public-things.remove.v1", "DELETE", PUBLIC_THINGS + "/{id}",
                TestEndpointAccessPolicies.anonymous(), new RemoveHandler(),
                new EndpointContract(BY_ID, TestEndpointContracts.NO_CONTENT, 204)),
            new EndpointRoute("test-plugin", "test.things.create.v1", "POST", PLATFORM_THINGS,
                TestEndpointAccessPolicies.platform("platform:thing:create"), new CreateHandler(),
                new EndpointContract(CREATE, THING, 201))), TenantGrantTable.empty());
        return dispatcher;
    }

    /** A host's own dispatcher, which answers each path as it is told. */
    private static final class Answering implements PluginEndpointDispatcher {

        private final Function<String, EndpointResponse> answers;

        private Answering(Function<String, EndpointResponse> answers) {
            this.answers = answers;
        }

        @Override
        public void replaceSnapshot(Collection<EndpointRoute> routes, TenantGrantTable grants) {
        }

        @Override
        public EndpointResponse invoke(String method, String path, EndpointRequestBody body,
                Map<String, List<String>> queryParameters, Map<String, List<String>> headers,
                Consumer<String> traceIds) {
            return answers.apply(path);
        }

        @Override
        public List<EndpointRoute> routes() {
            return List.of();
        }
    }
}
