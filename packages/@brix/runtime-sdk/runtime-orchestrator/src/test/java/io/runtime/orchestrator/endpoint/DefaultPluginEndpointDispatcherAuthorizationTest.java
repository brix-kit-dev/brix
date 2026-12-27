/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.endpoint;

import static io.runtime.orchestrator.endpoint.TestEndpointCalls.NO_TRACE;
import static io.runtime.orchestrator.endpoint.TestEndpointCalls.bodyOf;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import tools.jackson.databind.JsonNode;

import io.runtime.sdk.plugin.AccessDecision;
import io.runtime.sdk.plugin.AccessScope;
import io.runtime.sdk.plugin.CallerIdentity;
import io.runtime.sdk.plugin.EndpointHandler;
import io.runtime.sdk.plugin.EndpointInvocation;

/**
 * Dispatcher authorization step: every rejection happens before the handler.
 *
 * <p>Caller header maps mirror what {@link RuntimeShellEndpointController}
 * forwards for each token class issued by the platform auth adapter.</p>
 */
class DefaultPluginEndpointDispatcherAuthorizationTest {

    private static final String TENANT_CREATE = "platform:tenant:create";
    private static final String TENANT_READ = "platform:tenant:read";
    private static final String ORDER_READ = "example:order:read";
    private static final String MY_ORDER_READ = "example:my-order:read";
    private static final String ORDER_APPROVE = "example:order:approve";
    private static final String BOOTSTRAP_CREATE = "bootstrap:create-first-admin";

    private final RecordingHandler handler = new RecordingHandler();
    private final DefaultPluginEndpointDispatcher dispatcher =
        TestEndpointCalls.dispatcher(Duration.ofSeconds(5));

    @Test
    void platformEndpointRejectsMissingPrincipalBeforeHandler() {
        publish(TestEndpointAccessPolicies.platform(TENANT_CREATE));

        assertDenied(401, EndpointAccessDeniedException.AUTHENTICATION_REQUIRED, Map.of());
    }

    @Test
    void platformEndpointAcceptsPlatformTokenHoldingTheDeclaredPermission() {
        publish(TestEndpointAccessPolicies.platform(TENANT_CREATE));

        assertEquals("handled", invoke(platformToken(TENANT_READ, TENANT_CREATE)));
        assertEquals(1, handler.invocations.size());
        assertEquals(new CallerIdentity("platform-admin", Optional.of("1001"), Optional.of("platform-admin")),
            handler.invocations.get(0).caller());
        assertEquals(Optional.empty(), handler.invocations.get(0).scope().tenantId());
    }

    @Test
    void platformEndpointRejectsPlatformTokenWithoutTheDeclaredPermission() {
        publish(TestEndpointAccessPolicies.platform(TENANT_CREATE));

        assertDenied(403, EndpointAccessDeniedException.PERMISSION_DENIED, platformToken(TENANT_READ));
        assertDenied(403, EndpointAccessDeniedException.PERMISSION_DENIED, platformToken());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("tokensOfOtherClassesHoldingThePermission")
    void platformEndpointRejectsTokensOfOtherClassesBeforeHandler(
            String tokenClass,
            Map<String, List<String>> caller) {
        publish(TestEndpointAccessPolicies.platform(TENANT_CREATE));

        assertDenied(403, EndpointAccessDeniedException.TOKEN_NOT_ACCEPTED, caller);
    }

    static Stream<Arguments> tokensOfOtherClassesHoldingThePermission() {
        return Stream.of(
            Arguments.of("platform MFA challenge token",
                caller("1001", null, "platform-admin", "mfa_challenge", "PLATFORM", TENANT_CREATE)),
            Arguments.of("bootstrap setup token",
                caller("1001", null, "bootstrap", "BOOTSTRAP_SETUP", "BOOTSTRAP", TENANT_CREATE)),
            Arguments.of("identity token",
                caller("1001", null, null, "identity", "identity", TENANT_CREATE)),
            Arguments.of("actor access token of a tenant context",
                caller("1001", "42", "actor", "access", "actor", TENANT_CREATE)),
            Arguments.of("subject access token of a tenant context",
                caller("1001", "42", "subject", "access", "subject", TENANT_CREATE)),
            Arguments.of("platform role without platform scope",
                caller("1001", null, "platform-admin", "access", null, TENANT_CREATE)),
            Arguments.of("principal without token attributes",
                caller("1001", null, null, null, null, TENANT_CREATE)));
    }

    @Test
    void platformEndpointRejectsPlatformTokenCarryingTenantContext() {
        publish(TestEndpointAccessPolicies.platform(TENANT_CREATE));

        assertDenied(403, EndpointAccessDeniedException.TENANT_CONTEXT_FORBIDDEN,
            caller("1001", "42", "platform-admin", "access", "PLATFORM", TENANT_CREATE));
    }

    @Test
    void permissionHeaderWithoutVerifiedPrincipalGrantsNothing() {
        publish(TestEndpointAccessPolicies.platform(TENANT_CREATE));

        assertDenied(401, EndpointAccessDeniedException.AUTHENTICATION_REQUIRED, Map.of(
            "x-auth-token-role", List.of("platform-admin"),
            "x-auth-token-type", List.of("access"),
            "x-auth-token-scope", List.of("PLATFORM"),
            "x-auth-permission", List.of(TENANT_CREATE)));
    }

    @Test
    void decisionAllRequiresEveryPermissionAndDecisionAnyRequiresOne() {
        publish(EndpointAccessPolicy.fromDeclaration(
            Map.of("mode", "required", "policyRef", "platform-token"),
            Map.of("permissions", List.of(TENANT_CREATE, TENANT_READ), "decision", "all", "resourcePolicyRef",
                "granted-scope"),
            Map.of("mode", "forbidden")));
        assertDenied(403, EndpointAccessDeniedException.PERMISSION_DENIED, platformToken(TENANT_READ));
        assertEquals("handled", invoke(platformToken(TENANT_READ, TENANT_CREATE)));

        publish(EndpointAccessPolicy.fromDeclaration(
            Map.of("mode", "required", "policyRef", "platform-token"),
            Map.of("permissions", List.of(TENANT_CREATE, TENANT_READ), "decision", "any", "resourcePolicyRef",
                "granted-scope"),
            Map.of("mode", "forbidden")));
        assertEquals("handled", invoke(platformToken(TENANT_READ)));
        assertDenied(403, EndpointAccessDeniedException.PERMISSION_DENIED, platformToken("platform:admin:read"));
    }

    @Test
    void aTenantsEndpointTakesNeitherAPlatformTokenNorAnIdentityToken() {
        publish(tenantEndpoint("tenant-actor", ORDER_READ), grants());

        assertDenied(403, EndpointAccessDeniedException.TOKEN_NOT_ACCEPTED,
            caller("1001", null, "platform-admin", "access", "PLATFORM"));
        assertDenied(403, EndpointAccessDeniedException.TOKEN_NOT_ACCEPTED,
            caller("2001", null, null, "identity", "identity"));
    }

    @Test
    void requiredTenantContextRejectsCallerWithoutTenant() {
        publish(tenantEndpoint("tenant-actor", ORDER_READ), grants());

        assertDenied(403, EndpointAccessDeniedException.TENANT_CONTEXT_REQUIRED,
            tenantCaller(null, "actor", "MEMBER", "77"));
        assertEquals("handled", invoke(tenantCaller("42", "actor", "MEMBER", "77")));
    }

    @Test
    void aCallerWhoseTenantIsNoNumberIsRefused() {
        // A host with an AuthCapability of its own may name tenants by text. Such a call cannot be held to its tenant:
        // it would share the keys and files of calls for no tenant (multi-tenant T-14, D417).
        List<EndpointAccessPolicy> policies = List.of(
            tenantEndpoint("tenant-actor", ORDER_READ),
            EndpointAccessPolicy.fromDeclaration(
                Map.of("mode", "anonymous", "policyRef", "approved-anonymous"),
                Map.of("resourcePolicyRef", "public-data"),
                Map.of("mode", "optional", "sourcePolicyRef", "authenticated-tenant")));
        for (EndpointAccessPolicy policy : policies) {
            publish(policy, grants());
            for (String tenant : List.of("acme", "42x", "99999999999999999999")) {
                assertDenied(403, EndpointAccessDeniedException.TOKEN_NOT_ACCEPTED,
                    tenantCaller(tenant, "actor", "MEMBER", "77"));
            }
        }
    }

    @Test
    void invocationBoundaryReceivesTheVerifiedInvocation() {
        List<Optional<String>> boundaryTenants = new ArrayList<>();
        DefaultPluginEndpointDispatcher bounded = TestEndpointCalls.dispatcher(Duration.ofSeconds(5),
            new TestEndpointCalls.Direct() {
                @Override
                public EndpointResponse invoke(EndpointRoute route, EndpointInvocation<?> invocation,
                        Supplier<EndpointResponse> handlerCall) {
                    boundaryTenants.add(invocation.scope().tenantId());
                    return handlerCall.get();
                }
            });
        bounded.replaceSnapshot(List.of(new EndpointRoute("platform-admin", "platform.tenants.create.v1", "POST",
            "/api/platform/tenants", tenantEndpoint("tenant-actor", ORDER_READ), handler,
            TestEndpointContracts.any())), grants());

        assertEquals("handled", TestEndpointHandlers.body(bounded.invoke("POST", "/api/platform/tenants",
            bodyOf(Map.of("code", "acme")), Map.of(),
            tenantCaller("42", "actor", "MEMBER", "77"), NO_TRACE)));
        assertEquals(List.of(Optional.of("42")), boundaryTenants);
    }

    @Test
    void tenantActorEndpointExpandsVerifiedRoleThroughGrantTable() {
        publish(tenantEndpoint("tenant-actor", ORDER_READ), grants());

        assertEquals("handled", invoke(tenantCaller("42", "actor", "MEMBER", "77")));
        AccessDecision member = handler.invocations.get(0).access();
        assertEquals(Set.of(ORDER_READ), member.permissions());
        assertEquals(Optional.of(AccessScope.SELF), member.scope());
        assertEquals(Optional.of("MEMBER"), member.tenantRoleType());
        assertEquals(Optional.of("77"), member.tenantRefId());

        assertEquals("handled", invoke(tenantCaller("42", "actor", "ADMIN", "5")));
        assertEquals(Optional.of(AccessScope.TENANT), handler.invocations.get(1).access().scope());
    }

    @Test
    void decisionAlsoDescribesTheCallersWholeContextFromTheGrantTable() {
        publish(tenantEndpoint("tenant-actor", ORDER_READ), grantsWithApproval());

        assertEquals("handled", invoke(tenantCaller("42", "actor", "MEMBER", "77")));
        assertEquals("handled", invoke(tenantCaller("42", "actor", "ADMIN", "5")));

        assertEquals(Map.of(ORDER_READ, AccessScope.SELF), handler.invocations.get(0).access().effectivePermissions());
        AccessDecision admin = handler.invocations.get(1).access();
        assertEquals(Map.of(ORDER_READ, AccessScope.TENANT, ORDER_APPROVE, AccessScope.TENANT),
            admin.effectivePermissions());
        assertEquals(Set.of(ORDER_READ), admin.permissions(),
            "the endpoint decision stays limited to the declared permissions");
    }

    @Test
    void tenantCallerPermissionHeaderIsNeverTrusted() {
        publish(tenantEndpoint("tenant-actor", ORDER_READ), grants());

        assertDenied(403, EndpointAccessDeniedException.PERMISSION_DENIED,
            caller("2001", "42", "actor", "access", "actor", ORDER_READ));
        assertDenied(403, EndpointAccessDeniedException.PERMISSION_DENIED,
            tenantCaller("42", "actor", "CUSTOMER", "77", ORDER_READ));
    }

    @Test
    void tenantActorEndpointRejectsSubjectTokens() {
        publish(tenantEndpoint("tenant-actor", ORDER_READ), grants());

        assertDenied(403, EndpointAccessDeniedException.TOKEN_NOT_ACCEPTED,
            tenantCaller("42", "subject", "CUSTOMER", "9"));
    }

    @Test
    void tenantSubjectEndpointGrantsOnlyDeclaredSubjectRoles() {
        publish(tenantEndpoint("tenant-subject", MY_ORDER_READ), grants());

        assertEquals("handled", invoke(tenantCaller("42", "subject", "CUSTOMER", "9")));
        assertEquals(Optional.of(AccessScope.SELF), handler.invocations.get(0).access().scope());
        assertEquals(Optional.of("9"), handler.invocations.get(0).access().tenantRefId());
        assertDenied(403, EndpointAccessDeniedException.PERMISSION_DENIED,
            tenantCaller("42", "subject", "GUEST", "10"));
        assertDenied(403, EndpointAccessDeniedException.TOKEN_NOT_ACCEPTED,
            tenantCaller("42", "actor", "OWNER", "1"));
    }

    @Test
    void platformDecisionCarriesHeldPermissionsWithoutTenantScope() {
        publish(TestEndpointAccessPolicies.platform(TENANT_CREATE));

        assertEquals("handled", invoke(platformToken(TENANT_READ, TENANT_CREATE)));
        AccessDecision decision = handler.invocations.get(0).access();
        assertEquals(Set.of(TENANT_CREATE), decision.permissions());
        assertTrue(decision.scopes().isEmpty());
        assertTrue(decision.tenantRoleType().isEmpty());
        assertTrue(decision.effectivePermissions().isEmpty());
    }

    @Test
    void anonymousEndpointRunsWithoutPrincipalButStillForbidsTenantContext() {
        publish(TestEndpointAccessPolicies.anonymous());

        assertEquals("handled", invoke(Map.of()));
        assertEquals(CallerIdentity.service("platform-admin"), handler.invocations.get(0).caller());
        assertEquals(Optional.empty(), handler.invocations.get(0).scope().tenantId());
        assertDenied(403, EndpointAccessDeniedException.TENANT_CONTEXT_FORBIDDEN,
            caller("2001", "42", "actor", "access", "actor"));
    }

    @Test
    void theHandlerGetsTheCallersAddress() {
        // Root BRX-RS-SECURITY-001; standard-link plan §11.1, point 45c-5, D290.
        publish(TestEndpointAccessPolicies.anonymous());

        assertEquals("handled", invoke(Map.of("x-caller-address", List.of("203.0.113.9"))));
        assertEquals("handled", invoke(Map.of()));

        assertEquals(Optional.of("203.0.113.9"), handler.invocations.get(0).callerAddress());
        assertEquals(Optional.empty(), handler.invocations.get(1).callerAddress());
    }

    @Test
    void aBootstrapEntryAcceptsOnlyTheBootstrapSessionHoldingItsPermission() {
        // super-admin 4.0.1 §6, SA-7; standard-link plan point 10b-7a (D96, D97, D98).
        publish(EndpointAccessPolicy.fromDeclaration(
            Map.of("mode", "required", "policyRef", "bootstrap-setup"),
            Map.of("permissions", List.of(BOOTSTRAP_CREATE), "decision", "all", "resourcePolicyRef", "granted-scope"),
            Map.of("mode", "forbidden")));

        assertDenied(401, EndpointAccessDeniedException.AUTHENTICATION_REQUIRED, Map.of());
        assertDenied(403, EndpointAccessDeniedException.TOKEN_NOT_ACCEPTED, platformToken(BOOTSTRAP_CREATE));
        assertDenied(403, EndpointAccessDeniedException.TOKEN_NOT_ACCEPTED,
            caller("1001", null, null, "identity", "identity", BOOTSTRAP_CREATE));
        assertDenied(403, EndpointAccessDeniedException.TOKEN_NOT_ACCEPTED,
            caller("1001", "42", "actor", "access", "actor", BOOTSTRAP_CREATE));
        assertDenied(403, EndpointAccessDeniedException.PERMISSION_DENIED,
            caller("session-jti", null, "bootstrap", "BOOTSTRAP_SETUP", "BOOTSTRAP", "bootstrap:status"));
        assertDenied(403, EndpointAccessDeniedException.TENANT_CONTEXT_FORBIDDEN,
            caller("session-jti", "42", "bootstrap", "BOOTSTRAP_SETUP", "BOOTSTRAP", BOOTSTRAP_CREATE));

        assertEquals("handled", invoke(bootstrapSession()));
        assertEquals(Optional.of("session-jti"), handler.invocations.get(0).caller().principalId());
    }

    @Test
    void anEntryForAnIdentityTakesNothingButTheIdentityToken() {
        // Multi-tenant BRX-TENANT-ENTRY-005, the FIRST_OWNER acceptance; standard-link plan D300.
        publish(EndpointAccessPolicy.fromDeclaration(
            Map.of("mode", "required", "policyRef", "identity-token"),
            Map.of("resourcePolicyRef", "request-credential"),
            Map.of("mode", "forbidden")));

        assertDenied(401, EndpointAccessDeniedException.AUTHENTICATION_REQUIRED, Map.of());
        assertDenied(403, EndpointAccessDeniedException.TOKEN_NOT_ACCEPTED, bootstrapSession());
        assertDenied(403, EndpointAccessDeniedException.TOKEN_NOT_ACCEPTED, platformToken());
        assertDenied(403, EndpointAccessDeniedException.TOKEN_NOT_ACCEPTED, tenantCaller("42", "actor", "OWNER", "1"));
        assertDenied(403, EndpointAccessDeniedException.TOKEN_NOT_ACCEPTED,
            tenantCaller("42", "subject", "CUSTOMER", "9"));

        assertEquals("handled", invoke(caller("1001", null, null, "identity", "identity")));
        assertEquals(Optional.of("1001"), handler.invocations.get(0).caller().principalId());
    }

    private static Map<String, List<String>> bootstrapSession() {
        return caller("session-jti", null, "bootstrap", "BOOTSTRAP_SETUP", "BOOTSTRAP",
            "bootstrap:status", "bootstrap:session", BOOTSTRAP_CREATE);
    }

    private void publish(EndpointAccessPolicy policy) {
        publish(policy, TenantGrantTable.empty());
    }

    private void publish(EndpointAccessPolicy policy, TenantGrantTable grants) {
        dispatcher.replaceSnapshot(List.of(new EndpointRoute(
            "platform-admin",
            "platform.tenants.create.v1",
            "POST",
            "/api/platform/tenants",
            policy,
            handler,
            TestEndpointContracts.any())), grants);
        handler.invocations.clear();
    }

    private static EndpointAccessPolicy tenantEndpoint(String tokenPolicy, String permission) {
        return EndpointAccessPolicy.fromDeclaration(
            Map.of("mode", "required", "policyRef", tokenPolicy),
            Map.of("permissions", List.of(permission), "decision", "all", "resourcePolicyRef", "granted-scope"),
            Map.of("mode", "required", "sourcePolicyRef", "authenticated-tenant"));
    }

    private static TenantGrantTable grantsWithApproval() {
        return TenantGrantTable.build(List.of(
            new TenantGrantTable.PermissionDeclaration("plugin-a", ORDER_READ, List.of(
                new TenantGrantTable.Grant("OWNER", "TENANT"),
                new TenantGrantTable.Grant("ADMIN", "TENANT"),
                new TenantGrantTable.Grant("MEMBER", "SELF"))),
            new TenantGrantTable.PermissionDeclaration("plugin-a", ORDER_APPROVE, List.of(
                new TenantGrantTable.Grant("OWNER", "TENANT"),
                new TenantGrantTable.Grant("ADMIN", "TENANT"))),
            new TenantGrantTable.PermissionDeclaration("plugin-a", MY_ORDER_READ, List.of(
                new TenantGrantTable.Grant("CUSTOMER", "SELF")))), List.of());
    }

    private static TenantGrantTable grants() {
        return TenantGrantTable.build(List.of(
            new TenantGrantTable.PermissionDeclaration("plugin-a", ORDER_READ, List.of(
                new TenantGrantTable.Grant("OWNER", "TENANT"),
                new TenantGrantTable.Grant("ADMIN", "TENANT"),
                new TenantGrantTable.Grant("MEMBER", "SELF"))),
            new TenantGrantTable.PermissionDeclaration("plugin-a", MY_ORDER_READ, List.of(
                new TenantGrantTable.Grant("CUSTOMER", "SELF")))), List.of());
    }

    private static Map<String, List<String>> tenantCaller(
            String tenantId,
            String tokenRole,
            String tenantRoleType,
            String tenantRefId,
            String... permissions) {
        Map<String, List<String>> headers = new LinkedHashMap<>(
            caller("2001", tenantId, tokenRole, "access", tokenRole, permissions));
        headers.put("x-auth-tenant-role-type", List.of(tenantRoleType));
        headers.put("x-auth-tenant-ref-id", List.of(tenantRefId));
        return Map.copyOf(headers);
    }

    private Object invoke(Map<String, List<String>> headers) {
        return TestEndpointHandlers.body(dispatcher.invoke("POST", "/api/platform/tenants",
            bodyOf(Map.of("code", "acme")), Map.of(), headers, NO_TRACE));
    }

    private void assertDenied(int status, String errorCode, Map<String, List<String>> headers) {
        int before = handler.invocations.size();
        EndpointAccessDeniedException denied = assertThrows(
            EndpointAccessDeniedException.class,
            () -> invoke(headers));
        assertEquals(status, denied.status());
        assertEquals(errorCode, denied.errorCode());
        assertEquals("platform.tenants.create.v1", denied.endpointId());
        assertEquals(before, handler.invocations.size(), "handler must not run for a denied invocation");
    }

    private static Map<String, List<String>> platformToken(String... permissions) {
        return caller("1001", null, "platform-admin", "access", "PLATFORM", permissions);
    }

    private static Map<String, List<String>> caller(
            String actorId,
            String tenantId,
            String tokenRole,
            String tokenType,
            String tokenScope,
            String... permissions) {
        Map<String, List<String>> headers = new LinkedHashMap<>();
        put(headers, "x-actor-id", actorId);
        put(headers, "x-tenant-id", tenantId);
        put(headers, "x-auth-token-role", tokenRole);
        put(headers, "x-auth-token-type", tokenType);
        put(headers, "x-auth-token-scope", tokenScope);
        if (permissions.length > 0) {
            headers.put("x-auth-permission", List.of(permissions));
        }
        return Map.copyOf(headers);
    }

    private static void put(Map<String, List<String>> headers, String name, String value) {
        if (value != null) {
            headers.put(name, List.of(value));
        }
    }

    private static final class RecordingHandler implements EndpointHandler<JsonNode, Object> {

        private final List<EndpointInvocation<JsonNode>> invocations = new ArrayList<>();

        @Override
        public CompletionStage<Object> handle(EndpointInvocation<JsonNode> invocation) {
            invocations.add(invocation);
            return CompletableFuture.completedFuture("handled");
        }
    }
}
