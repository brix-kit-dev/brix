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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.HttpMediaTypeNotSupportedException;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import io.runtime.sdk.capability.AuthenticatedPrincipal;
import io.runtime.sdk.capability.AuthCapability;
import io.runtime.sdk.capability.CommandSubmitException;
import io.runtime.sdk.capability.EventPublishException;
import io.runtime.sdk.capability.NotificationException;
import io.runtime.sdk.capability.PersistenceCapabilityException;
import io.runtime.sdk.capability.PersistenceCapabilityException.Code;
import io.runtime.sdk.error.BrixException;
import io.runtime.sdk.error.ErrorCategory;
import io.runtime.sdk.error.ErrorCode;
import io.runtime.sdk.error.PolicyAuditException;
import io.runtime.sdk.query.BrixQueryException;

class RuntimeShellEndpointControllerTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    void dispatchUsesVerifiedAuthCapabilityActorInsteadOfClientActorHeader() throws Exception {
        CapturingDispatcher dispatcher = new CapturingDispatcher();
        RuntimeShellEndpointController controller = TestEndpointCalls.controller(
            dispatcher,
            () -> new TestAuthCapability("1001", null));

        controller.dispatch(request(Map.of(
            "X-Actor-Id", List.of("spoofed"),
            "X-Tenant-Id", List.of("tenant-spoof"),
            "Authorization", List.of("Bearer signed-token"))));

        assertEquals(List.of("1001"), dispatcher.headers.get("x-actor-id"));
        assertFalse(dispatcher.headers.containsKey("x-tenant-id"));
        assertEquals(List.of("Bearer signed-token"), dispatcher.headers.get("authorization"));
    }

    @Test
    void theCallersAddressIsTheHostsWordAndNotTheCallers() throws Exception {
        // Standard-link plan §11.1, point 45c-5, D290.
        CapturingDispatcher dispatcher = new CapturingDispatcher();
        RuntimeShellEndpointController controller = TestEndpointCalls.controller(
            dispatcher,
            () -> new TestAuthCapability(null, null));
        HttpServletRequest request = request(Map.of("X-Caller-Address", List.of("192.0.2.1")));
        when(request.getRemoteAddr()).thenReturn("203.0.113.9");

        controller.dispatch(request);
        assertEquals(List.of("203.0.113.9"), dispatcher.headers.get("x-caller-address"));

        when(request.getRemoteAddr()).thenReturn(null);
        controller.dispatch(request);
        assertFalse(dispatcher.headers.containsKey("x-caller-address"));
    }

    @Test
    void dispatchNeverPassesBrowserCookiesToHandlers() throws Exception {
        CapturingDispatcher dispatcher = new CapturingDispatcher();
        RuntimeShellEndpointController controller = TestEndpointCalls.controller(
            dispatcher,
            () -> new TestAuthCapability("1001", null));

        controller.dispatch(request(Map.of(
            "Cookie", List.of("__Host-brix-session=opaque-session-id"),
            "Accept", List.of("application/json"))));

        assertFalse(dispatcher.headers.containsKey("cookie"));
        assertEquals(List.of("application/json"), dispatcher.headers.get("accept"));
    }

    @Test
    void theQueryIsWhatTheCallersAddressSaysAndNothingOfABody() throws Exception {
        // Standard-link plan §11.1, item 4 of the 22, D400: the servlet container gives the fields of a form or an
        // upload with the query's, and parses the body for that before the access checks.
        CapturingDispatcher dispatcher = new CapturingDispatcher();
        MockHttpServletRequest request = new MockHttpServletRequest("DELETE", "/api/platform/admins");
        request.setContentType("multipart/form-data; boundary=part");
        request.setParameter("field", "of the body");
        request.setQueryString("page=2&name=%E5%BC%A0+%2B1&page=3&empty=&alone&a%20b=c%3Dd");

        TestEndpointCalls.controller(dispatcher, () -> null, JSON).dispatch(request);

        assertEquals(Map.of("page", List.of("2", "3"), "name", List.of("张 +1"), "empty", List.of(""),
            "alone", List.of(""), "a b", List.of("c=d")), dispatcher.query);
    }

    @Test
    void aReplayedAnswerGoesOutWithItsStatusAndTheMarker() throws Exception {
        // Standard-link plan point 10a.
        CapturingDispatcher dispatcher = new CapturingDispatcher();
        dispatcher.answer = new EndpointResponse(201, JSON.valueToTree(Map.of("id", "t-1")), true);
        RuntimeShellEndpointController controller = TestEndpointCalls.controller(
            dispatcher,
            () -> new TestAuthCapability("1001", null));

        ResponseEntity<Object> response = controller.dispatch(request(Map.of()));

        assertEquals(201, response.getStatusCode().value());
        assertEquals("true", response.getHeaders().getFirst("Idempotent-Replayed"));
        assertEquals("{\"id\":\"t-1\"}", new String((byte[]) response.getBody(), StandardCharsets.UTF_8));
    }

    @Test
    void noAnswerIsKeptByABrowserOrByAnythingOnItsWay() throws Exception {
        // Super-admin BRX-SA-OWNER-006: what a page of messages answered must not come out of a cache the next time.
        CapturingDispatcher dispatcher = new CapturingDispatcher();
        RuntimeShellEndpointController controller = TestEndpointCalls.controller(
            dispatcher, () -> new TestAuthCapability("1001", null));
        ResponseEntity<Object> found = controller.dispatch(request(Map.of()));
        dispatcher.answer = new EndpointResponse(204, null);
        ResponseEntity<Object> empty = controller.dispatch(request(Map.of()));

        for (ResponseEntity<Object> answer : List.of(found, empty,
                dispatchThrowing(new EndpointAccessDeniedException(403, EndpointAccessDeniedException.PERMISSION_DENIED, "e", "denied")),
                dispatchThrowing(new IllegalStateException("anything")))) {
            assertEquals("no-store", answer.getHeaders().getCacheControl(), answer.toString());
        }
    }

    @Test
    void dispatchRemovesClientActorHeaderWhenNoVerifiedPrincipalExists() throws Exception {
        CapturingDispatcher dispatcher = new CapturingDispatcher();
        RuntimeShellEndpointController controller = TestEndpointCalls.controller(
            dispatcher,
            () -> new TestAuthCapability(null, null));

        controller.dispatch(request(Map.of(
            "X-Actor-Id", List.of("spoofed"),
            "X-Tenant-Id", List.of("tenant-spoof"))));

        assertFalse(dispatcher.headers.containsKey("x-actor-id"));
        assertFalse(dispatcher.headers.containsKey("x-tenant-id"));
    }

    @Test
    void dispatchInjectsOnlyVerifiedExtendedAuthContext() throws Exception {
        CapturingDispatcher dispatcher = new CapturingDispatcher();
        RuntimeShellEndpointController controller = TestEndpointCalls.controller(
            dispatcher,
            () -> new TestAuthCapability(
                "1001",
                null,
                "owner@example.test",
                null,
                "identity",
                Set.of("first_owner_accept")));

        controller.dispatch(request(Map.of(
            "X-Auth-Token-Role", List.of("platform-admin"),
            "X-Auth-Token-Type", List.of("access"),
            "X-Auth-Allowed-Action", List.of("spoof"))));

        // An identity token names no role (convergence list point 45m-1), and the one the caller wrote is dropped.
        assertFalse(dispatcher.headers.containsKey("x-auth-token-role"));
        assertEquals(List.of("identity"), dispatcher.headers.get("x-auth-token-type"));
        assertEquals(List.of("first_owner_accept"), dispatcher.headers.get("x-auth-allowed-action"));
    }

    @Test
    void dispatchForwardsOnlyVerifiedTokenScopeAndPermissions() throws Exception {
        CapturingDispatcher dispatcher = new CapturingDispatcher();
        RuntimeShellEndpointController controller = TestEndpointCalls.controller(
            dispatcher,
            () -> platformAdmin(Set.of("platform:tenant:read")));

        controller.dispatch(request(Map.of(
            "X-Auth-Token-Scope", List.of("spoofed"),
            "X-Auth-Permission", List.of("platform:tenant:create"))));

        assertEquals(List.of("PLATFORM"), dispatcher.headers.get("x-auth-token-scope"));
        assertEquals(List.of("platform:tenant:read"), dispatcher.headers.get("x-auth-permission"));
    }

    @Test
    void dispatchForwardsOnlyVerifiedTenantRoleTypeAndReference() throws Exception {
        CapturingDispatcher dispatcher = new CapturingDispatcher();
        RuntimeShellEndpointController controller = TestEndpointCalls.controller(
            dispatcher,
            () -> new TenantAuthCapability("2001", "42", "actor", "MEMBER", "77"));

        controller.dispatch(request(Map.of(
            "X-Auth-Tenant-Role-Type", List.of("OWNER"),
            "X-Auth-Tenant-Ref-Id", List.of("1"))));

        assertEquals(List.of("MEMBER"), dispatcher.headers.get("x-auth-tenant-role-type"));
        assertEquals(List.of("77"), dispatcher.headers.get("x-auth-tenant-ref-id"));
    }

    @Test
    void dispatchDropsClientTenantRoleHeadersWhenNoVerifiedPrincipalExists() throws Exception {
        CapturingDispatcher dispatcher = new CapturingDispatcher();
        RuntimeShellEndpointController controller = TestEndpointCalls.controller(
            dispatcher,
            () -> new TestAuthCapability(null, null));

        controller.dispatch(request(Map.of(
            "X-Auth-Tenant-Role-Type", List.of("OWNER"),
            "X-Auth-Tenant-Ref-Id", List.of("1"))));

        assertFalse(dispatcher.headers.containsKey("x-auth-tenant-role-type"));
        assertFalse(dispatcher.headers.containsKey("x-auth-tenant-ref-id"));
    }

    @Test
    void dispatchDropsClientPermissionHeadersWhenNoVerifiedPrincipalExists() throws Exception {
        CapturingDispatcher dispatcher = new CapturingDispatcher();
        RuntimeShellEndpointController controller = TestEndpointCalls.controller(
            dispatcher,
            () -> new TestAuthCapability(null, null));

        controller.dispatch(request(Map.of(
            "X-Auth-Token-Role", List.of("platform-admin"),
            "X-Auth-Token-Type", List.of("access"),
            "X-Auth-Token-Scope", List.of("PLATFORM"),
            "X-Auth-Permission", List.of("platform:tenant:create"),
            "X-Auth-Acr", List.of("brix:aal2-phr"),
            "X-Auth-Time", List.of(Instant.now().toString()))));

        assertFalse(dispatcher.headers.containsKey("x-auth-token-role"));
        assertFalse(dispatcher.headers.containsKey("x-auth-token-type"));
        assertFalse(dispatcher.headers.containsKey("x-auth-token-scope"));
        assertFalse(dispatcher.headers.containsKey("x-auth-permission"));
        assertFalse(dispatcher.headers.containsKey("x-auth-acr"));
        assertFalse(dispatcher.headers.containsKey("x-auth-time"));
    }

    @Test
    void dispatcherDenialBecomesProtocolErrorBeforeHandlerRuns() throws Exception {
        AtomicInteger handled = new AtomicInteger();
        DefaultPluginEndpointDispatcher dispatcher = TestEndpointCalls.dispatcher(Duration.ofSeconds(5));
        dispatcher.replaceSnapshot(List.of(new EndpointRoute(
            "platform-admin",
            "platform.admins.list.v1",
            "GET",
            "/api/platform/admins",
            TestEndpointAccessPolicies.platform("platform:admin:read"),
            TestEndpointHandlers.typed(invocation -> {
                handled.incrementAndGet();
                return Map.of("ok", true);
            }), TestEndpointContracts.any())), TenantGrantTable.empty());

        ResponseEntity<Object> anonymous = TestEndpointCalls.controller(
            dispatcher, () -> new TestAuthCapability(null, null))
            .dispatch(request(Map.of()));
        ResponseEntity<Object> actor = TestEndpointCalls.controller(
            dispatcher, () -> new TestAuthCapability(
                "2001", "42", null, "actor", "access", Set.of(), "actor", Set.of("platform:admin:read")))
            .dispatch(request(Map.of("X-Auth-Permission", List.of("platform:admin:read"))));
        ResponseEntity<Object> unprivileged = TestEndpointCalls.controller(
            dispatcher, () -> platformAdmin(Set.of("platform:tenant:read")))
            .dispatch(request(Map.of()));

        assertEquals(401, anonymous.getStatusCode().value());
        assertEquals(EndpointAccessDeniedException.AUTHENTICATION_REQUIRED, errorCode(anonymous));
        assertEquals("Authentication is required", ((Map<?, ?>) anonymous.getBody()).get("message"));
        assertTrue(String.valueOf(((Map<?, ?>) anonymous.getBody()).get("traceId")).matches("[0-9a-f]{32}"));
        assertEquals(403, actor.getStatusCode().value());
        assertEquals(EndpointAccessDeniedException.TOKEN_NOT_ACCEPTED, errorCode(actor));
        assertEquals(403, unprivileged.getStatusCode().value());
        assertEquals(EndpointAccessDeniedException.PERMISSION_DENIED, errorCode(unprivileged));
        assertEquals(0, handled.get());

        ResponseEntity<Object> granted = TestEndpointCalls.controller(
            dispatcher, () -> platformAdmin(Set.of("platform:admin:read")))
            .dispatch(request(Map.of()));

        assertEquals(200, granted.getStatusCode().value());
        assertEquals(1, handled.get());
    }

    @Test
    void aQueryFailureTheHandlerDidNotHandleBecomesItsStableCodeAndAStatus() throws Exception {
        // Query design §5.4, from the categories since standard-link plan queue item 38 (D225): unavailable 503, late
        // 504, denied 403, the calling plugin's defect 500, failing provider platform.unknown; never the cause.
        Map<BrixQueryException.Code, List<Object>> expected = Map.of(
            BrixQueryException.Code.PROVIDER_MISSING, List.of(503, "query.provider_missing"),
            BrixQueryException.Code.CIRCUIT_OPEN, List.of(503, "query.circuit_open"),
            BrixQueryException.Code.REJECTED, List.of(503, "query.rejected"),
            BrixQueryException.Code.DEADLINE_EXCEEDED, List.of(504, "query.deadline_exceeded"),
            BrixQueryException.Code.ACCESS_DENIED, List.of(403, "query.access_denied"),
            BrixQueryException.Code.INVALID_REQUEST, List.of(500, "query.invalid_request"),
            BrixQueryException.Code.SERIALIZATION_FAILED, List.of(500, "query.serialization_failed"),
            BrixQueryException.Code.PROVIDER_FAILED, List.of(500, "platform.unknown"));
        assertEquals(EnumSet.allOf(BrixQueryException.Code.class), EnumSet.copyOf(expected.keySet()));
        expected.forEach((code, response) -> {
            DefaultPluginEndpointDispatcher dispatcher = TestEndpointCalls.dispatcher(Duration.ofSeconds(5));
            dispatcher.replaceSnapshot(List.of(new EndpointRoute(
                "platform-admin",
                "platform.admins.list.v1",
                "GET",
                "/api/platform/admins",
                TestEndpointAccessPolicies.platform("platform:admin:read"),
                TestEndpointHandlers.typed(invocation -> {
                    throw new BrixQueryException(code, Map.of("query", "platform-tenant.tenant-reference"),
                        new IllegalStateException("connection refused by db-7.internal"));
                }), TestEndpointContracts.any())), TenantGrantTable.empty());

            ResponseEntity<Object> failed = send(TestEndpointCalls.controller(
                dispatcher, () -> platformAdmin(Set.of("platform:admin:read"))), request(Map.of()));

            assertEquals(response.get(0), failed.getStatusCode().value(), code.name());
            Map<?, ?> body = (Map<?, ?>) failed.getBody();
            assertEquals(response.get(1), body.get("errorCode"));
            assertEquals(response.get(1), body.get("message"));
            // Root BRX-RS-ERROR-013: the envelope names the trace the runtime gave the call.
            assertTrue(String.valueOf(body.get("traceId")).matches("[0-9a-f]{32}"), String.valueOf(body));
            assertEquals(3, body.size(), String.valueOf(body));
        });
    }

    @Test
    void anExpectedFailureAnswersWithItsCodeAtTheStatusOfItsCategory() throws Exception {
        // Root BRX-RS-MANIFEST-022; standard-link plan L7.3: the handler names the code, the runtime the status.
        Map<ErrorCategory, Integer> expected = Map.of(ErrorCategory.INVALID, 400, ErrorCategory.DENIED, 403,
            ErrorCategory.NOT_FOUND, 404, ErrorCategory.CONFLICT, 409, ErrorCategory.ABORTED, 409,
            ErrorCategory.UNAVAILABLE, 503, ErrorCategory.DEADLINE_EXCEEDED, 504, ErrorCategory.INTERNAL, 500);
        // Every category is here, so a new one cannot go without its status (standard-link plan queue item 35).
        assertEquals(EnumSet.allOf(ErrorCategory.class), EnumSet.copyOf(expected.keySet()));
        expected.forEach((category, status) -> {
            ResponseEntity<Object> failed = dispatchThrowing(new SampleFailure(category));

            assertEquals(status, failed.getStatusCode().value(), category.name());
            assertEquals(Map.of("errorCode", "sample.failure", "message", "sample.failure"), failed.getBody());
        });
    }

    @Test
    void aPersistenceFailureAnswersAtTheStatusOfItsCode() throws Exception {
        // Standard-link plan queue item 35, D220-D222: a caller tells a duplicate (409), a concurrent change it may try
        // again (409), a missing entity (404), a database out of reach (503) and a timeout (504) from a defect (500).
        Map<Code, Integer> expected = new EnumMap<>(Code.class);
        expected.put(Code.UNIQUE_CONSTRAINT_VIOLATION, 409);
        expected.put(Code.OPTIMISTIC_LOCK_CONFLICT, 409);
        expected.put(Code.LOCK_TIMEOUT, 409);
        expected.put(Code.ENTITY_NOT_FOUND, 404);
        expected.put(Code.UNAVAILABLE, 503);
        expected.put(Code.TIMEOUT, 504);
        for (Code defect : EnumSet.of(Code.DATA_INTEGRITY_VIOLATION, Code.UNIT_OF_WORK_MISSING, Code.READ_ONLY_VIOLATION,
                Code.TENANT_SCOPE_REQUIRED, Code.TENANT_SCOPE_VIOLATION, Code.REPOSITORY_REJECTED, Code.FAILURE)) {
            expected.put(defect, 500);
        }
        assertEquals(EnumSet.allOf(Code.class), EnumSet.copyOf(expected.keySet()));
        expected.forEach((code, status) -> {
            ResponseEntity<Object> failed = dispatchThrowing(
                new PersistenceCapabilityException(code, Map.of("owner", "app-orders", "constraint", "uk_order_sku")));

            assertEquals(status, failed.getStatusCode().value(), code.name());
            assertEquals(Map.of("errorCode", code.wireCode(), "message", code.wireCode()), failed.getBody(),
                "the code, never the safe parameters");
        });
    }

    @Test
    void aCommandNotificationOrPolicyAuditFailureAnswersAtTheStatusOfItsCode() throws Exception {
        // Standard-link plan queue item 38, D225-D228: a user without the owner's permission is denied (403), an owner
        // that is not on this host and a message the channel did not take are unavailable (503), and a refusal of the
        // plugin's own request and a failure of the platform's own audit are defects (500), a payload over the limit
        // among them (queue item 37, D242).
        Map<CommandSubmitException.Code, Integer> commands = new EnumMap<>(CommandSubmitException.Code.class);
        commands.put(CommandSubmitException.Code.ACCESS_DENIED, 403);
        commands.put(CommandSubmitException.Code.PROVIDER_MISSING, 503);
        for (CommandSubmitException.Code defect : EnumSet.of(CommandSubmitException.Code.INVALID_COMMAND,
                CommandSubmitException.Code.PAYLOAD_TOO_LARGE, CommandSubmitException.Code.NO_ACTIVE_TRANSACTION,
                CommandSubmitException.Code.TRANSACTION_ROLLED_BACK, CommandSubmitException.Code.OUTBOX_APPEND_FAILED,
                CommandSubmitException.Code.UNDECLARED_COMMAND, CommandSubmitException.Code.TENANT_UNREACHED)) {
            commands.put(defect, 500);
        }
        assertEquals(EnumSet.allOf(CommandSubmitException.Code.class), EnumSet.copyOf(commands.keySet()));
        Map<NotificationException.Code, Integer> notifications = new EnumMap<>(NotificationException.Code.class);
        notifications.put(NotificationException.Code.DELIVERY_FAILED, 503);
        notifications.put(NotificationException.Code.DELIVERY_UNAVAILABLE, 503);
        notifications.put(NotificationException.Code.REQUEST_INVALID, 500);
        notifications.put(NotificationException.Code.TEMPLATE_NOT_FOUND, 500);
        notifications.put(NotificationException.Code.TEMPLATE_INVALID, 500);
        assertEquals(EnumSet.allOf(NotificationException.Code.class), EnumSet.copyOf(notifications.keySet()));
        Map<BrixException, Integer> expected = new LinkedHashMap<>();
        commands.forEach((code, status) -> expected.put(new CommandSubmitException(code, Map.of(
            "commandType", "sample-stock.reserve-stock", "sender", "sample-orders", "reason", "permission"), null),
            status));
        notifications.forEach((code, status) -> expected.put(
            new NotificationException(code, Map.of("templateKey", "tenant.owner.setup.initial")), status));
        expected.put(new PolicyAuditException(Map.of("policy", "tenant-reference", "reason", "integrity")), 500);
        expected.forEach((failure, status) -> {
            String code = failure.errorCode().wireCode();
            ResponseEntity<Object> failed = dispatchThrowing(failure);

            assertEquals(status, failed.getStatusCode().value(), code);
            assertEquals(Map.of("errorCode", code, "message", code), failed.getBody(),
                "the code, never the safe parameters");
        });
    }

    @Test
    void aRefusedEventAnswersWithItsCodeAtTheStatusOfItsCategory() throws Exception {
        // Standard-link plan queue item 37, D241: a refused publish is the plugin's own defect and answers 500 with the
        // event's code, where it answered 500 platform.unknown before, a payload over the limit too (D242). One the call
        // publishes when its time is up is not (waits and connections design D390).
        for (EventPublishException.Code code : EventPublishException.Code.values()) {
            ResponseEntity<Object> failed = dispatchThrowing(new EventPublishException(code,
                Map.of("eventType", "SampleOrderPlaced"), new IllegalStateException("internal detail")));

            assertEquals(code == EventPublishException.Code.DEADLINE_EXCEEDED ? 504 : 500,
                failed.getStatusCode().value(), code.name());
            assertEquals(Map.of("errorCode", code.wireCode(), "message", code.wireCode()), failed.getBody(),
                "the code, never the safe parameters or the cause");
        }
    }

    @Test
    void aWriteOfThePlatformOrAProviderThatSaysWhyItFailedAnswersAtTheStatusOfItsReason() throws Exception {
        // Standard-link plan queue item 38, D229: a policy audit record or a command's outbox row the database was out
        // of reach for answers 503, one out of time 504; a provider whose database was out of reach, or whose lock was
        // not free in time, answers 503 with the gateway's code. Any other reason, and the same reason on another
        // code, keeps the status of the category; the code never changes, and the reason never goes out.
        Map<BrixException, List<Object>> expected = new LinkedHashMap<>();
        for (String reason : List.of("unavailable", "timeout", "integrity", "failure", "not_registered")) {
            expected.put(new PolicyAuditException(Map.of("policy", "tenant-reference", "reason", reason)),
                List.of(reason.equals("unavailable") ? 503 : reason.equals("timeout") ? 504 : 500,
                    "audit.policy_use_write_failed"));
        }
        for (String reason : List.of("unavailable", "timeout", "integrity", "failure")) {
            expected.put(new CommandSubmitException(CommandSubmitException.Code.OUTBOX_APPEND_FAILED,
                Map.of("commandType", "sample-stock.reserve-stock", "reason", reason), null),
                List.of(reason.equals("unavailable") ? 503 : reason.equals("timeout") ? 504 : 500,
                    "command.outbox_append_failed"));
        }
        // A manifest without data.outbox names no reason.
        expected.put(new CommandSubmitException(CommandSubmitException.Code.OUTBOX_APPEND_FAILED,
            Map.of("owner", "sample-orders", "commandType", "sample-stock.reserve-stock"), null),
            List.of(500, "command.outbox_append_failed"));
        expected.put(new BrixQueryException(BrixQueryException.Code.PROVIDER_FAILED,
            Map.of("queryType", "platform-tenant.tenant-reference", "reason", "transient"), null),
            List.of(503, "query.provider_failed"));
        expected.put(new BrixQueryException(BrixQueryException.Code.PROVIDER_FAILED,
            Map.of("queryType", "platform-tenant.tenant-reference", "reason", "provider"), null),
            List.of(500, "platform.unknown"));
        expected.put(new CommandSubmitException(CommandSubmitException.Code.INVALID_COMMAND,
            Map.of("commandType", "sample-stock.reserve-stock", "reason", "unavailable"), null),
            List.of(500, "command.invalid"));
        expected.put(new BrixQueryException(BrixQueryException.Code.SERIALIZATION_FAILED,
            Map.of("queryType", "platform-tenant.tenant-reference", "reason", "transient"), null),
            List.of(500, "query.serialization_failed"));
        expected.put(new PersistenceCapabilityException(Code.FAILURE, Map.of("owner", "app-orders", "reason", "timeout")),
            List.of(500, "persistence.failure"));
        expected.forEach((failure, response) -> {
            String label = failure.errorCode().wireCode() + " " + failure.safeParameters().get("reason");
            ResponseEntity<Object> failed = dispatchThrowing(failure);

            assertEquals(response.get(0), failed.getStatusCode().value(), label);
            assertEquals(Map.of("errorCode", response.get(1), "message", response.get(1)), failed.getBody(), label);
        });
    }

    @Test
    void anInvalidRequestAnswers400WithThePathsAndRulesItBreaks() throws Exception {
        ResponseEntity<Object> failed = dispatchThrowing(new EndpointRequestInvalidException(
            List.of(Map.of("path", "$.size", "rule", "maximum"))));

        assertEquals(400, failed.getStatusCode().value());
        assertEquals(Map.of("errorCode", "endpoint.invalid_request", "message", "endpoint.invalid_request",
            "violations", List.of(Map.of("path", "$.size", "rule", "maximum"))), failed.getBody());
    }

    @Test
    void anUnexpectedFailureIsPlatformUnknownWithoutItsCause() throws Exception {
        ResponseEntity<Object> failed = dispatchThrowing(new IllegalStateException("connection refused by db-7.internal"));

        assertEquals(500, failed.getStatusCode().value());
        assertEquals(Map.of("errorCode", "platform.unknown", "message", "platform.unknown"), failed.getBody());
        assertEquals(504, dispatchThrowing(new EndpointDeadlineExceededException("e")).getStatusCode().value());
        assertEquals(Map.of("errorCode", "platform.unknown", "message", "platform.unknown"),
            dispatchThrowing(new EndpointResponseInvalidException("e")).getBody());
    }

    @Test
    void anErrorOfAHandlerIsAnsweredLikeAnyOtherFailureAndRunningOutOfMemoryIsNot() {
        // Point 2b of the 22: Spring MVC collected the causes of an Error to find who answers it, and those of causes in
        // a loop until the host had no memory left.
        ResponseEntity<Object> failed = dispatchThrowing(new AssertionError("an invariant the handler checks"));

        assertEquals(500, failed.getStatusCode().value());
        assertEquals(Map.of("errorCode", "platform.unknown", "message", "platform.unknown"), failed.getBody());
        assertThrows(OutOfMemoryError.class, () -> dispatchThrowing(new OutOfMemoryError("Java heap space")));
    }

    @Test
    void aFullEndpointAnswers503Rejected() throws Exception {
        // Standard-link plan L7.5, D60.
        ResponseEntity<Object> rejected = dispatchThrowing(new EndpointRejectedException("e"));

        assertEquals(503, rejected.getStatusCode().value());
        assertEquals(Map.of("errorCode", "endpoint.rejected", "message", "endpoint.rejected"), rejected.getBody());
    }

    @Test
    void aDispatcherOfAHostsOwnGetsTheBodyUnreadAndItReadsAsTheRuntimeReadsIt() throws Exception {
        // A host may provide its own PluginEndpointDispatcher: the controller calls it the one way, with the body not
        // read yet (convergence list point 45k-2b-2). Its reading keeps every decimal digit and fails as the runtime's.
        AtomicReference<JsonNode> received = new AtomicReference<>();
        PluginEndpointDispatcher own = new PluginEndpointDispatcher() {
            @Override
            public void replaceSnapshot(Collection<EndpointRoute> routes, TenantGrantTable grants) {
            }

            @Override
            public EndpointResponse invoke(String method, String path, EndpointRequestBody body,
                    Map<String, List<String>> queryParameters, Map<String, List<String>> headers,
                    Consumer<String> traceIds) {
                received.set(body.read(1024));
                return new EndpointResponse(200, JSON.valueToTree(Map.of("ok", true)));
            }

            @Override
            public List<EndpointRoute> routes() {
                return List.of();
            }
        };
        RuntimeShellEndpointController controller = TestEndpointCalls.controller(own, () -> null,
            JsonMapper.builder().build());

        assertEquals(200, controller.dispatch(post("application/json", "{\"amount\": 2.5}")).getStatusCode().value());
        assertTrue(received.get().get("amount").isBigDecimal(), received.get().toString());
        assertEquals(new BigDecimal("2.5"), received.get().get("amount").decimalValue());
        assertEquals(400, controller.dispatch(post("application/json", "{")).getStatusCode().value());
        assertThrows(HttpMediaTypeNotSupportedException.class, () -> controller.dispatch(post("text/plain", "x")));
    }

    /** A {@code POST} with a body, as a servlet container hands it over. */
    private static MockHttpServletRequest post(String contentType, String content) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/test/plain");
        request.setContentType(contentType);
        request.setContent(content.getBytes(StandardCharsets.UTF_8));
        return request;
    }

    private static ResponseEntity<Object> dispatchThrowing(Throwable failure) {
        PluginEndpointDispatcher dispatcher = new PluginEndpointDispatcher() {
            @Override
            public void replaceSnapshot(Collection<EndpointRoute> routes, TenantGrantTable grants) {
            }

            @Override
            public EndpointResponse invoke(String method, String path, EndpointRequestBody body,
                    Map<String, List<String>> queryParameters, Map<String, List<String>> headers,
                    Consumer<String> traceIds) {
                if (failure instanceof Error error) {
                    throw error;
                }
                throw (RuntimeException) failure;
            }

            @Override
            public List<EndpointRoute> routes() {
                return List.of();
            }
        };
        return send(TestEndpointCalls.controller(dispatcher, () -> platformAdmin(Set.of())), request(Map.of()));
    }

    /** Dispatches a request that has no body, whose content type the controller therefore never refuses. */
    private static ResponseEntity<Object> send(RuntimeShellEndpointController controller, HttpServletRequest request) {
        try {
            return controller.dispatch(request);
        } catch (org.springframework.web.HttpMediaTypeNotSupportedException unexpected) {
            throw new AssertionError(unexpected);
        }
    }

    private static final class SampleFailure extends BrixException {

        private static final long serialVersionUID = 1L;

        SampleFailure(ErrorCategory category) {
            super(new ErrorCode() {
                @Override
                public String wireCode() {
                    return "sample.failure";
                }

                @Override
                public ErrorCategory category() {
                    return category;
                }
            }, Map.of(), null);
        }
    }

    private static TestAuthCapability platformAdmin(Set<String> permissions) {
        return new TestAuthCapability(
            "1001", null, "admin@example.test", "platform-admin", "access", Set.of(), "PLATFORM", permissions);
    }

    private static Object errorCode(ResponseEntity<Object> response) {
        return ((Map<?, ?>) response.getBody()).get("errorCode");
    }

    private static HttpServletRequest request(Map<String, List<String>> headers) {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getMethod()).thenReturn("GET");
        when(request.getRequestURI()).thenReturn("/api/platform/admins");
        when(request.getContextPath()).thenReturn("");
        when(request.getHeaderNames()).thenReturn(Collections.enumeration(headers.keySet()));
        headers.forEach((name, values) ->
            when(request.getHeaders(name)).thenReturn(Collections.enumeration(values)));
        return request;
    }

    private static final class CapturingDispatcher implements PluginEndpointDispatcher {

        private Map<String, List<String>> headers = Map.of();
        private Map<String, List<String>> query = Map.of();
        private EndpointResponse answer = new EndpointResponse(200, JSON.valueToTree(Map.of("ok", true)));

        @Override
        public void replaceSnapshot(Collection<EndpointRoute> routes, TenantGrantTable grants) {
        }

        @Override
        public EndpointResponse invoke(
                String method,
                String path,
                EndpointRequestBody body,
                Map<String, List<String>> queryParameters,
                Map<String, List<String>> headers,
                Consumer<String> traceIds) {
            this.headers = headers;
            this.query = queryParameters;
            return answer;
        }

        @Override
        public List<EndpointRoute> routes() {
            return List.of();
        }
    }

    private record TestAuthCapability(
            String actorId,
            String tenantId,
            String email,
            String tokenRole,
            String tokenType,
            Set<String> allowedActions,
            String tokenScope,
            Set<String> permissions) implements AuthCapability {

        private TestAuthCapability(String actorId, String tenantId) {
            this(actorId, tenantId, null, null, null, Set.of());
        }

        private TestAuthCapability(
                String actorId,
                String tenantId,
                String email,
                String tokenRole,
                String tokenType,
                Set<String> allowedActions) {
            this(actorId, tenantId, email, tokenRole, tokenType, allowedActions, null, Set.of());
        }

        @Override
        public Principal getCurrentPrincipal() {
            return actorId == null
                ? null
                : new TestPrincipal(
                    actorId, tenantId, email, tokenRole, tokenType, allowedActions, tokenScope, permissions);
        }

        @Override
        public String getTenantId() {
            return tenantId;
        }
    }

    private record TenantAuthCapability(
            String actorId,
            String tenantId,
            String tokenRole,
            String tenantRoleType,
            String tenantRefId) implements AuthCapability {

        @Override
        public Principal getCurrentPrincipal() {
            return new TenantPrincipal(actorId, tenantId, tokenRole, tenantRoleType, tenantRefId);
        }

        @Override
        public String getTenantId() {
            return tenantId;
        }
    }

    private record TenantPrincipal(
            String userId,
            String tenantId,
            String tokenRole,
            String tenantRoleType,
            String tenantRefId) implements AuthenticatedPrincipal {

        @Override
        public String getName() {
            return userId;
        }

        @Override
        public String getUserId() {
            return userId;
        }

        @Override
        public String getTenantId() {
            return tenantId;
        }

        @Override
        public String getEmail() {
            return null;
        }

        @Override
        public String getTokenRole() {
            return tokenRole;
        }

        @Override
        public String getTokenType() {
            return "access";
        }

        @Override
        public String getTokenScope() {
            return tokenRole;
        }

        @Override
        public String getTenantRoleType() {
            return tenantRoleType;
        }

        @Override
        public String getTenantRefId() {
            return tenantRefId;
        }
    }

    private record TestPrincipal(
            String userId,
            String tenantId,
            String email,
            String tokenRole,
            String tokenType,
            Set<String> allowedActions,
            String tokenScope,
            Set<String> permissions) implements AuthenticatedPrincipal {

        @Override
        public String getName() {
            return userId;
        }

        @Override
        public String getUserId() {
            return userId;
        }

        @Override
        public String getTenantId() {
            return tenantId;
        }

        @Override
        public String getEmail() {
            return email;
        }

        @Override
        public String getTokenRole() {
            return tokenRole;
        }

        @Override
        public String getTokenType() {
            return tokenType;
        }

        @Override
        public Set<String> getAllowedActions() {
            return allowedActions;
        }

        @Override
        public String getTokenScope() {
            return tokenScope;
        }

        @Override
        public Set<String> getPermissions() {
            return permissions;
        }
    }
}
