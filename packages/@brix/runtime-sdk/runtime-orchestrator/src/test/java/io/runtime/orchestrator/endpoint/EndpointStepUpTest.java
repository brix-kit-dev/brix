/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.endpoint;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.security.Principal;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import io.runtime.sdk.capability.AuthCapability;
import io.runtime.sdk.capability.AuthenticatedPrincipal;

/**
 * An endpoint may ask that its caller has proven lately who they are (root BRX-RS-SECURITY-015). Whoever did so too
 * long ago, or less strongly, is refused before the request is read and before the handler, and is told what to do
 * about it as RFC 9470 says it.
 */
class EndpointStepUpTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String PASSKEY = "brix:aal2-phr";
    private static final String TWO_FACTORS = "brix:aal2";
    private static final String DELICATE = "/api/platform/delicate";
    private static final String CLOSED = "/api/platform/closed";
    private static final String PLAIN = "/api/platform/plain";
    private static final String PERMISSION = "platform:thing:change";
    private static final String STAFF = "/api/tenant/delicate";
    private static final String STAFF_PERMISSION = "tenant:thing:change";
    private static final Duration FIVE_MINUTES = Duration.ofMinutes(5);
    private static final Duration QUARTER_OF_AN_HOUR = Duration.ofMinutes(15);

    private final AtomicInteger handled = new AtomicInteger();
    private final AtomicInteger read = new AtomicInteger();

    @Test
    void whoConfirmedTooLongAgoOrLessStronglyIsRefusedBeforeTheRequestIsRead() {
        DefaultPluginEndpointDispatcher dispatcher = dispatcher();
        Instant now = Instant.now();
        Map<String, Map<String, List<String>>> refused = new LinkedHashMap<>();
        refused.put("a second more than five minutes ago", confirmed(PASSKEY, now.minus(FIVE_MINUTES).minusSeconds(1)));
        refused.put("hours ago, in a session renewed ever since", confirmed(PASSKEY, now.minusSeconds(11 * 3600)));
        refused.put("in an hour, by a clock that was wrong", confirmed(PASSKEY, now.plusSeconds(3600)));
        refused.put("just now, with a password", confirmed("brix:aal2", now));
        refused.put("just now, by a token that does not say how", confirmed(null, now));
        refused.put("nobody knows when", confirmed(PASSKEY, null));
        Map<String, List<String>> unreadable = new LinkedHashMap<>(confirmed(PASSKEY, now));
        unreadable.put("x-auth-time", List.of("lately"));
        refused.put("a time that is none", unreadable);

        refused.forEach((when, caller) -> {
            EndpointAccessDeniedException denied =
                assertThrows(EndpointAccessDeniedException.class, () -> call(dispatcher, DELICATE, caller), when);
            assertEquals(401, denied.status(), when);
            assertEquals("auth.step_up_required", denied.errorCode(), when);
        });
        assertEquals(0, read.get(), "no part of the request is read");
        assertEquals(0, handled.get());
    }

    @Test
    void whoConfirmedLatelyIsLetThrough() {
        DefaultPluginEndpointDispatcher dispatcher = dispatcher();
        Instant now = Instant.now();

        call(dispatcher, DELICATE, confirmed(PASSKEY, now));
        call(dispatcher, DELICATE, confirmed(PASSKEY, now.minus(FIVE_MINUTES).plusSeconds(10)));

        assertEquals(2, handled.get());
    }

    /** The staff of a tenant confirm with their password and a code, and that counts for 15 minutes (identity-auth §12). */
    @Test
    void staffAreAskedForBothFactorsOfTheLastQuarterOfAnHour() {
        DefaultPluginEndpointDispatcher dispatcher = dispatcher();
        Instant now = Instant.now();
        Map<String, Map<String, List<String>>> refused = new LinkedHashMap<>();
        refused.put("a second more than 15 minutes ago",
            staff(TWO_FACTORS, now.minus(QUARTER_OF_AN_HOUR).minusSeconds(1)));
        refused.put("just now, with one factor", staff("brix:aal1", now));
        refused.put("just now, by a token that does not say how", staff(null, now));
        refused.put("nobody knows when", staff(TWO_FACTORS, null));

        refused.forEach((when, caller) -> assertEquals("auth.step_up_required",
            assertThrows(EndpointAccessDeniedException.class, () -> call(dispatcher, STAFF, caller), when)
                .errorCode(), when));
        assertEquals(0, read.get(), "no part of the request is read");

        call(dispatcher, STAFF, staff(TWO_FACTORS, now.minus(QUARTER_OF_AN_HOUR).plusSeconds(10)));
        // The level an endpoint names is the lowest that will do (root BRX-RS-SECURITY-015).
        call(dispatcher, STAFF, staff(PASSKEY, now));
        assertEquals(2, handled.get());
    }

    @Test
    void staffAreToldWhatIsAskedOfThem() {
        EndpointAccessDeniedException denied = assertThrows(EndpointAccessDeniedException.class,
            () -> call(dispatcher(), STAFF, staff(TWO_FACTORS, Instant.now().minusSeconds(3600))));

        assertEquals(401, denied.status());
        assertEquals("Bearer error=\"insufficient_user_authentication\", acr_values=\"brix:aal2\", max_age=\"900\"",
            denied.challenge());
    }

    /** The clock of another host of the platform may be a minute ahead of this one's, and no more. */
    @Test
    void aTimeToComeCountsOnlyAsFarAsClocksDiffer() {
        DefaultPluginEndpointDispatcher dispatcher = dispatcher();

        call(dispatcher, DELICATE, confirmed(PASSKEY, Instant.now().plusSeconds(58)));
        assertThrows(EndpointAccessDeniedException.class,
            () -> call(dispatcher, DELICATE, confirmed(PASSKEY, Instant.now().plusSeconds(62))));

        assertEquals(1, handled.get());
    }

    /** Somebody who has only the cookie of an administrator is refused again and again: that has to be seen. */
    @Test
    void theLogSaysWhoWasAskedToConfirmAndForWhat() {
        ListAppender<ILoggingEvent> logged = new ListAppender<>();
        logged.start();
        Logger logger = (Logger) LoggerFactory.getLogger("io.runtime.orchestrator.endpoint");
        Level before = logger.getLevel();
        logger.setLevel(Level.INFO);
        logger.addAppender(logged);
        try {
            assertThrows(EndpointAccessDeniedException.class, () -> call(dispatcher(), DELICATE,
                confirmed(PASSKEY, Instant.now().minusSeconds(600))));
        } finally {
            logger.detachAppender(logged);
            logger.setLevel(before);
        }

        assertEquals(List.of("event=endpoint.step_up_required plugin=test-module endpoint=test.delicate.v1 actor=1001"),
            logged.list.stream().map(ILoggingEvent::getFormattedMessage).toList());
    }

    @Test
    void whoMayNotCallTheEndpointIsToldSoAndNotAskedToConfirm() {
        DefaultPluginEndpointDispatcher dispatcher = dispatcher();
        Map<String, List<String>> withoutPermission =
            TestEndpointAccessPolicies.platformCaller("1001", "platform:thing:read");

        EndpointAccessDeniedException nobody =
            assertThrows(EndpointAccessDeniedException.class, () -> call(dispatcher, DELICATE, Map.of()));
        EndpointAccessDeniedException unprivileged =
            assertThrows(EndpointAccessDeniedException.class, () -> call(dispatcher, DELICATE, withoutPermission));

        assertEquals(EndpointAccessDeniedException.AUTHENTICATION_REQUIRED, nobody.errorCode());
        assertEquals(EndpointAccessDeniedException.PERMISSION_DENIED, unprivileged.errorCode());
        assertEquals(0, handled.get());
    }

    @Test
    void anEndpointThatDoesNotAskForItTakesALoginOfAnyAge() {
        DefaultPluginEndpointDispatcher dispatcher = dispatcher();

        call(dispatcher, PLAIN, confirmed(PASSKEY, Instant.now().minusSeconds(11 * 3600)));
        call(dispatcher, PLAIN, confirmed(null, null));

        assertEquals(2, handled.get());
    }

    @Test
    void overHttpTheAnswerSaysWhatIsAskedOfTheCaller() throws Exception {
        DefaultPluginEndpointDispatcher dispatcher = dispatcher();
        Instant now = Instant.now();

        MockHttpServletResponse old = send(dispatcher, DELICATE, new Verified(PASSKEY, now.minusSeconds(600)));
        MockHttpServletResponse lately = send(dispatcher, DELICATE, new Verified(PASSKEY, now));
        MockHttpServletResponse unprivileged = send(dispatcher, CLOSED, new Verified(PASSKEY, now));

        assertEquals(401, old.getStatus(), old.getContentAsString());
        assertEquals("Bearer error=\"insufficient_user_authentication\", acr_values=\"brix:aal2-phr\", max_age=\"300\"",
            old.getHeader("WWW-Authenticate"));
        JsonNode answer = JSON.readTree(old.getContentAsString());
        assertEquals(List.of("errorCode", "message", "traceId"), List.copyOf(answer.propertyNames()));
        assertEquals("auth.step_up_required", answer.get("errorCode").asString());
        assertEquals(200, lately.getStatus(), lately.getContentAsString());
        assertNull(lately.getHeader("WWW-Authenticate"));
        // Whoever lacks the permission cannot get it by confirming who they are.
        assertEquals(403, unprivileged.getStatus(), unprivileged.getContentAsString());
        assertNull(unprivileged.getHeader("WWW-Authenticate"));
        assertEquals(1, handled.get());
    }

    /** What the protocol adapter forwards for an administrator who confirmed who they are; {@code null} for unsaid. */
    private static Map<String, List<String>> confirmed(String acr, Instant at) {
        return confirmed(TestEndpointAccessPolicies.platformCaller("1001", PERMISSION), acr, at);
    }

    /** The same for the owner of a tenant. */
    private static Map<String, List<String>> staff(String acr, Instant at) {
        return confirmed(TestEndpointAccessPolicies.tenantOwner("2001", "7"), acr, at);
    }

    private static Map<String, List<String>> confirmed(Map<String, List<String>> caller, String acr, Instant at) {
        Map<String, List<String>> headers = new LinkedHashMap<>(caller);
        if (acr != null) {
            headers.put("x-auth-acr", List.of(acr));
        }
        if (at != null) {
            headers.put("x-auth-time", List.of(at.toString()));
        }
        return headers;
    }

    private void call(DefaultPluginEndpointDispatcher dispatcher, String path, Map<String, List<String>> headers) {
        dispatcher.invoke("POST", path, longest -> {
            read.incrementAndGet();
            return JSON.createObjectNode();
        }, Map.of(), headers, TestEndpointCalls.NO_TRACE);
    }

    private static MockHttpServletResponse send(DefaultPluginEndpointDispatcher dispatcher, String path,
            Verified caller) throws Exception {
        return MockMvcBuilders.standaloneSetup(TestEndpointCalls.controller(dispatcher, () -> new Auth(caller), JSON))
            .build()
            .perform(post(path).contentType(MediaType.APPLICATION_JSON).content("{}")
                // What a caller writes themselves counts for nothing.
                .header("X-Auth-Acr", PASSKEY).header("X-Auth-Time", Instant.now().toString()))
            .andReturn().getResponse();
    }

    private DefaultPluginEndpointDispatcher dispatcher() {
        DefaultPluginEndpointDispatcher dispatcher = TestEndpointCalls.dispatcher(Duration.ofSeconds(5));
        dispatcher.replaceSnapshot(List.of(
            route("test.delicate.v1", DELICATE, policy(PERMISSION, true)),
            route("test.closed.v1", CLOSED, policy("platform:thing:other", true)),
            route("test.plain.v1", PLAIN, policy(PERMISSION, false)),
            route("test.staff.v1", STAFF, staffPolicy())), TestEndpointAccessPolicies.ownerGrants(STAFF_PERMISSION));
        return dispatcher;
    }

    private EndpointRoute route(String endpointId, String path, EndpointAccessPolicy policy) {
        return new EndpointRoute("test-module", endpointId, "POST", path, policy,
            TestEndpointHandlers.typed(invocation -> {
                handled.incrementAndGet();
                return Map.of("ok", true);
            }), TestEndpointContracts.any());
    }

    private static EndpointAccessPolicy policy(String permission, boolean stepUp) {
        Map<String, Object> authentication = new LinkedHashMap<>(Map.of("mode", "required", "policyRef",
            "platform-token"));
        if (stepUp) {
            authentication.put("stepUp", Map.of("acr", PASSKEY, "maxAgePolicyRef", "platform-step-up"));
        }
        return EndpointAccessPolicy.fromDeclaration(authentication,
            Map.of("permissions", List.of(permission), "decision", "all", "resourcePolicyRef", "granted-scope"),
            Map.of("mode", "forbidden"));
    }

    private static EndpointAccessPolicy staffPolicy() {
        return EndpointAccessPolicy.fromDeclaration(
            Map.of("mode", "required", "policyRef", "tenant-actor",
                "stepUp", Map.of("acr", TWO_FACTORS, "maxAgePolicyRef", "staff-step-up")),
            Map.of("permissions", List.of(STAFF_PERMISSION), "decision", "all", "resourcePolicyRef", "granted-scope"),
            Map.of("mode", "required", "sourcePolicyRef", "authenticated-tenant"));
    }

    private record Auth(Verified caller) implements AuthCapability {

        @Override
        public Principal getCurrentPrincipal() {
            return caller;
        }
    }

    /** The host's verified administrator, as its authentication capability reports them. */
    private record Verified(String getAcr, Instant getAuthTime) implements AuthenticatedPrincipal {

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
            return Set.of(PERMISSION);
        }
    }
}
