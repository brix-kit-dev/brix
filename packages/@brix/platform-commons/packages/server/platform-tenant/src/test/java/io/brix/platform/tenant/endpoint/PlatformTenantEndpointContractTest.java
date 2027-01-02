/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 */
package io.brix.platform.tenant.endpoint;

import static io.brix.platform.tenant.endpoint.TestEndpointCalls.NO_BODY;
import static io.brix.platform.tenant.endpoint.TestEndpointCalls.NO_TRACE;
import static io.brix.platform.tenant.endpoint.TestEndpointCalls.assertRefused;
import static io.brix.platform.tenant.endpoint.TestEndpointCalls.bodyOf;
import static io.brix.platform.tenant.endpoint.TestEndpointCalls.declared;
import static io.brix.platform.tenant.endpoint.TestEndpointCalls.headers;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.io.InputStream;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import io.brix.platform.tenant.PlatformTenantPlugin;
import io.brix.platform.tenant.enums.MemberStatus;
import io.brix.platform.tenant.enums.TenantMemberType;
import io.brix.platform.tenant.enums.TenantStatus;
import io.brix.platform.tenant.service.AcceptedInvitation;
import io.brix.platform.tenant.service.InviteeService;
import io.brix.platform.tenant.service.TenantMemberService;
import io.brix.platform.tenant.service.TenantMemberView;
import io.runtime.manifest.loader.PluginManifestLoader;
import io.runtime.manifest.model.PluginManifest;
import io.runtime.orchestrator.endpoint.DefaultPluginEndpointDispatcher;
import io.runtime.orchestrator.endpoint.EndpointAccessDeniedException;
import io.runtime.orchestrator.endpoint.EndpointAccessPolicy;
import io.runtime.orchestrator.endpoint.EndpointContract;
import io.runtime.orchestrator.endpoint.EndpointRequestInvalidException;
import io.runtime.orchestrator.endpoint.EndpointResponse;
import io.runtime.orchestrator.endpoint.EndpointRoute;
import io.runtime.orchestrator.endpoint.ReplayableAnswers;
import io.runtime.orchestrator.endpoint.TenantGrantTable;
import io.runtime.sdk.page.Page;
import io.runtime.sdk.page.PageRequest;
import io.runtime.sdk.plugin.AccessScope;

/**
 * platform-tenant's endpoints through the dispatcher's typed path: their requests and answers fit the schemas
 * the manifest names (root BRX-RS-MANIFEST-022; standard-link plan L7.9), and the acceptance replays its answer
 * (point 10b-1).
 */
class PlatformTenantEndpointContractTest {

    private static final String SCHEMAS = "brix://schemas/platform-tenant/";
    private static final String TENANT_PROFILE_READ = "tenant:profile:read";
    /**
     * What the host's token filter says about the identity token of a login transaction, which names no role
     * (convergence list point 45m-1).
     */
    private static final Map<String, String> INVITEE = Map.of("x-actor-id", "900", "x-auth-token-type", "identity",
        "x-auth-token-scope", "identity", "x-auth-allowed-action",
        AcceptFirstOwnerInvitationHandler.FIRST_OWNER_ACCEPT_ACTION);

    @Test
    void theContractNamesTheWritesWhoseResultsTheRuntimeMayKeep() throws IOException {
        // Idempotency design D79; standard-link plan points 10b-3 to 10b-6. Each is a method of the contract, and its result
        // holds no secret or credential: no token and no link. The revoke and the change of a status return nothing.
        try (InputStream manifest = getClass().getClassLoader().getResourceAsStream("META-INF/brix/plugin-manifest.yaml")) {
            List<String> writes = new PluginManifestLoader().load(manifest).getInternalContracts().getProvides().get(0)
                .getReplayableWrites();
            assertEquals(List.of("createPendingTenant", "createFirstOwnerInvitation", "resendFirstOwnerInvitation",
                "revokeFirstOwnerInvitation", "changeTenantStatus"), writes);
        }
        assertEquals(List.of("id", "code", "name", "status"), components(
            io.brix.platform.tenant.internal.TenantAdministrationTenant.class));
        assertEquals(List.of("id", "tenantId", "inviteeEmail", "status", "expiresAt"), components(
            io.brix.platform.tenant.internal.FirstOwnerInvitationView.class));
    }

    private static List<String> components(Class<?> result) {
        return java.util.Arrays.stream(result.getRecordComponents())
            .map(java.lang.reflect.RecordComponent::getName).toList();
    }

    @Test
    void theAcceptanceReplaysItsAnswerWhichTheRuntimeMayKeep() throws IOException {
        // BRX-TENANT-ENTRY-005; standard-link plan point 10b-1.
        ClassLoader classes = getClass().getClassLoader();
        try (InputStream manifest = classes.getResourceAsStream("META-INF/brix/plugin-manifest.yaml")) {
            PluginManifest.Route acceptance = new PluginManifestLoader().load(manifest).endpointDeclarations().stream()
                .filter(route -> "platform-tenant.first-owner.accept.v1".equals(route.getEndpointId()))
                .findFirst().orElseThrow();
            assertTrue(acceptance.replaysResults());
        }
        assertEquals(Optional.empty(), ReplayableAnswers.fieldNotKept(SCHEMAS + "first-owner-acceptance/1.0.0", classes));
    }

    /** Multi-tenant §9.8.2: what is no mere reading of the tenant, its members or its audit is a sensitive operation. */
    @Test
    void whatChangesATenantAsksItsStaffForARecentProof() throws IOException {
        Set<String> reading = Set.of(TENANT_PROFILE_READ, "tenant:member:read", "tenant:audit:read");
        Map<String, Map<?, ?>> asked = new TreeMap<>();
        try (InputStream manifest = getClass().getClassLoader().getResourceAsStream("META-INF/brix/plugin-manifest.yaml")) {
            for (PluginManifest.Route route : new PluginManifestLoader().load(manifest).endpointDeclarations()) {
                Object permissions = route.getAuthorization().get("permissions");
                if (permissions instanceof List<?> codes && !reading.containsAll(codes)) {
                    asked.put(route.getEndpointId(), (Map<?, ?>) route.getAuthentication().get("stepUp"));
                } else {
                    assertNull(route.getAuthentication().get("stepUp"), route.getEndpointId());
                }
            }
        }
        assertEquals(Set.of("platform-tenant.member-invitations.create.v1", "platform-tenant.member-invitations.resend.v1",
            "platform-tenant.member-invitations.revoke.v1", "platform-tenant.members.change-role.v1",
            "platform-tenant.members.change-status.v1"), asked.keySet());
        asked.forEach((endpoint, proof) ->
            assertEquals(Map.of("acr", "brix:aal2", "maxAgePolicyRef", "staff-step-up"), proof, endpoint));
    }

    @Test
    void theSessionTakesNoParametersAndItsAnswerFitsItsSchema() {
        DefaultPluginEndpointDispatcher dispatcher = TestEndpointCalls.dispatcher();
        dispatcher.replaceSnapshot(List.of(new EndpointRoute("platform-tenant", "platform-tenant.session.v1", "GET",
            "/api/tenant/session",
            EndpointAccessPolicy.fromDeclaration(
                Map.of("mode", "required", "policyRef", "tenant-actor"),
                Map.of("permissions", List.of(TENANT_PROFILE_READ), "decision", "all",
                    "resourcePolicyRef", "granted-scope"),
                Map.of("mode", "required", "sourcePolicyRef", "authenticated-tenant")),
            new TenantSessionHandler(),
            new EndpointContract(SCHEMAS + "tenant-session-request/1.0.0", SCHEMAS + "tenant-session/1.0.0", 200))),
            TenantGrantTable.build(List.of(new TenantGrantTable.PermissionDeclaration("platform-tenant",
                TENANT_PROFILE_READ, List.of(new TenantGrantTable.Grant("OWNER", "TENANT")))), List.of()));
        Map<String, List<String>> owner = headers(Map.of("x-actor-id", "2001", "x-tenant-id", "42",
            "x-auth-token-role", "actor", "x-auth-token-type", "access", "x-auth-token-scope", "actor",
            "x-auth-tenant-role-type", "OWNER", "x-auth-tenant-ref-id", "7"));

        EndpointResponse answer = dispatcher.invoke("GET", "/api/tenant/session", NO_BODY, Map.of(),
            owner, NO_TRACE);

        assertEquals(200, answer.status());
        JsonNode body = answer.body();
        assertEquals("42", body.get("tenantId").asString());
        assertEquals("7", body.get("memberId").asString());
        assertEquals("OWNER", body.get("memberType").asString());
        assertEquals(TENANT_PROFILE_READ, body.get("permissions").get(0).asString());
        assertEquals("TENANT", body.get("scopes").get(TENANT_PROFILE_READ).asString());
        assertThrows(EndpointRequestInvalidException.class, () -> dispatcher.invoke("GET", "/api/tenant/session",
            NO_BODY, Map.of("member", List.of("8")), owner, NO_TRACE));
    }

    @Test
    void theAcceptanceTakesOnlyTheInvitationTokenAndItsAnswerFitsItsSchema() {
        InviteeService invitees = mock(InviteeService.class);
        when(invitees.accept("raw-invite-token", 900L)).thenReturn(
            new AcceptedInvitation(42L, 500L, 600L, TenantStatus.ACTIVE));
        DefaultPluginEndpointDispatcher dispatcher = TestEndpointCalls.dispatcher();
        dispatcher.replaceSnapshot(List.of(new EndpointRoute("platform-tenant", "platform-tenant.first-owner.accept.v1",
            "POST", "/api/tenant/first-owner-invitations/accept",
            EndpointAccessPolicy.fromDeclaration(
                Map.of("mode", "required", "policyRef", "identity-token"),
                Map.of("resourcePolicyRef", "request-credential"),
                Map.of("mode", "forbidden", "sourcePolicyRef", "first-owner-invitation-resolution")),
            new AcceptFirstOwnerInvitationHandler(invitees),
            new EndpointContract(SCHEMAS + "accept-first-owner-invitation-request/1.0.0",
                SCHEMAS + "first-owner-acceptance/1.0.0", 200))), TenantGrantTable.empty());
        Map<String, List<String>> invitee = headers(INVITEE);

        EndpointResponse answer = dispatcher.invoke("POST",
            "/api/tenant/first-owner-invitations/accept", bodyOf(Map.of("invitationToken", "raw-invite-token")),
            Map.of(), invitee, NO_TRACE);

        assertEquals(200, answer.status());
        JsonNode body = answer.body();
        assertEquals("42", body.get("tenantId").asString(), "ids are strings, as the BFF reads them");
        assertEquals("600", body.get("profileId").asString());
        assertEquals("ACTIVE", body.get("tenantStatus").asString());
        for (Map<String, Object> broken : List.<Map<String, Object>>of(Map.of("invitationToken", ""),
                Map.of("token", "raw-invite-token"), Map.of())) {
            assertThrows(EndpointRequestInvalidException.class, () -> dispatcher.invoke("POST",
                "/api/tenant/first-owner-invitations/accept", bodyOf(broken), Map.of(), invitee, NO_TRACE),
                broken.toString());
        }
    }

    @Test
    void theRuntimeRefusesBeforeTheAcceptanceWhatItsHandlerOnlyChecksAsInvariants() {
        // Standard-link queue item 39, 39c, D263: with the access policy and the request schema the manifest declares,
        // a call without a verified actor, one with a tenant context and a request without a token, a blank one
        // included, never reach the handler, which gets the typed request.
        InviteeService invitees = mock(InviteeService.class);
        DefaultPluginEndpointDispatcher dispatcher = declared(PlatformTenantPlugin.ENDPOINT_FIRST_OWNER_ACCEPT,
            new AcceptFirstOwnerInvitationHandler(invitees));
        Map<String, String> invitee = INVITEE;
        Map<String, Object> token = Map.of("invitationToken", "raw-invite-token");

        // Standard-link plan D300: a signed-in actor, an administrator and a subject bring another token, even one that
        // names the action, and an identity token is told by its type and its scope.
        for (List<String> other : List.of(List.of("actor", "access", "actor"),
                List.of("platform-admin", "access", "PLATFORM"), List.of("subject", "access", "subject"),
                List.of("actor", "identity", "actor"), List.of("actor", "access", "identity"),
                List.of("", "", ""))) {
            Map<String, String> another = new LinkedHashMap<>(invitee);
            another.put("x-auth-token-role", other.get(0));
            another.put("x-auth-token-type", other.get(1));
            another.put("x-auth-token-scope", other.get(2));
            assertRefused(EndpointAccessDeniedException.TOKEN_NOT_ACCEPTED, 403,
                () -> accept(dispatcher, token, another));
        }
        Map<String, String> anonymous = new LinkedHashMap<>(invitee);
        anonymous.remove("x-actor-id");
        assertRefused(EndpointAccessDeniedException.AUTHENTICATION_REQUIRED, 401,
            () -> accept(dispatcher, token, anonymous));
        Map<String, String> inATenant = new LinkedHashMap<>(invitee);
        inATenant.put("x-tenant-id", "42");
        assertRefused(EndpointAccessDeniedException.TENANT_CONTEXT_FORBIDDEN, 403,
            () -> accept(dispatcher, token, inATenant));
        List<Object> broken = new java.util.ArrayList<>(List.of(Map.of(), Map.of("invitationToken", ""),
            Map.of("invitationToken", "   "), Map.of("invitationToken", 7), List.of("raw-invite-token"),
            "raw-invite-token"));
        broken.add(null);
        for (Object body : broken) {
            assertThrows(EndpointRequestInvalidException.class, () -> accept(dispatcher, body, invitee),
                String.valueOf(body));
        }
        verifyNoInteractions(invitees);

        when(invitees.accept("raw-invite-token", 900L)).thenReturn(
            new AcceptedInvitation(42L, 500L, 600L, TenantStatus.ACTIVE));
        assertEquals(200, accept(dispatcher, token, invitee).status());
    }

    @Test
    void theRuntimeRefusesBeforeTheSessionWhatItsHandlerOnlyChecksAsInvariants() {
        // Standard-link queue item 39, 39c, D263: a staff call without a tenant context, or whose role the grant table
        // does not know, so that the declared permission is not granted, never reaches the handler.
        DefaultPluginEndpointDispatcher dispatcher = declared(PlatformTenantPlugin.ENDPOINT_TENANT_SESSION,
            new TenantSessionHandler());
        Map<String, String> owner = Map.of("x-actor-id", "2001", "x-tenant-id", "42", "x-auth-token-role", "actor",
            "x-auth-token-type", "access", "x-auth-token-scope", "actor", "x-auth-tenant-role-type", "OWNER",
            "x-auth-tenant-ref-id", "7");

        Map<String, String> noTenant = new LinkedHashMap<>(owner);
        noTenant.remove("x-tenant-id");
        assertRefused(EndpointAccessDeniedException.TENANT_CONTEXT_REQUIRED, 403,
            () -> session(dispatcher, noTenant));
        Map<String, String> noRole = new LinkedHashMap<>(owner);
        noRole.remove("x-auth-tenant-role-type");
        assertRefused(EndpointAccessDeniedException.PERMISSION_DENIED, 403, () -> session(dispatcher, noRole));
        Map<String, String> unknownRole = new LinkedHashMap<>(owner);
        unknownRole.put("x-auth-tenant-role-type", "GUEST");
        assertRefused(EndpointAccessDeniedException.PERMISSION_DENIED, 403, () -> session(dispatcher, unknownRole));

        assertEquals(200, session(dispatcher, owner).status());
    }

    /** Multi-tenant §9.8.2: the roles see what the manifest grants them, which the handler hands on to the query. */
    @Test
    void theMemberListGivesEachRoleWhatItMaySee() {
        TenantMemberService members = mock(TenantMemberService.class);
        DefaultPluginEndpointDispatcher dispatcher = declared(PlatformTenantPlugin.ENDPOINT_TENANT_MEMBERS,
            new ListTenantMembersHandler(members));
        OffsetDateTime joined = OffsetDateTime.parse("2027-01-01T00:00:00Z");
        TenantMemberView caller =
            new TenantMemberView(7, "me@example.test", TenantMemberType.ADMIN, MemberStatus.ACTIVE, joined);
        TenantMemberView other = new TenantMemberView(8, null, TenantMemberType.MEMBER, MemberStatus.DISABLED, joined);
        PageRequest asked = new PageRequest(3, 2, List.of());
        when(members.list(42, AccessScope.TENANT, 7, asked)).thenReturn(Page.of(asked, List.of(caller, other), 8));
        when(members.list(42, AccessScope.SELF, 7, asked)).thenReturn(Page.of(asked, List.of(caller), 1));
        String everybody = """
            {"scope":"TENANT","items":[\
            {"memberId":"7","email":"me@example.test","memberType":"ADMIN","status":"ACTIVE",\
            "joinedAt":"2027-01-01T00:00:00Z","self":true},\
            {"memberId":"8","memberType":"MEMBER","status":"DISABLED",\
            "joinedAt":"2027-01-01T00:00:00Z","self":false}],"page":3,"size":2,"total":8}""";
        String themselves = """
            {"scope":"SELF","items":[\
            {"memberId":"7","email":"me@example.test","memberType":"ADMIN","status":"ACTIVE",\
            "joinedAt":"2027-01-01T00:00:00Z","self":true}],"page":3,"size":2,"total":1}""";

        Map.of("OWNER", everybody, "ADMIN", everybody, "MEMBER", themselves).forEach((role, expected) -> {
            EndpointResponse answer = members(dispatcher, role, Map.of("page", List.of("3"), "size", List.of("2")));
            assertEquals(200, answer.status(), role);
            assertEquals(expected, answer.body().toString(), role);
        });
    }

    @Test
    void theMemberListStartsWithItsFirstTwentyAndRefusesAPageItCannotHave() {
        TenantMemberService members = mock(TenantMemberService.class);
        PageRequest first = new PageRequest(1, 20, List.of());
        when(members.list(42, AccessScope.TENANT, 7, first)).thenReturn(Page.of(first, List.of(), 0));
        DefaultPluginEndpointDispatcher dispatcher = declared(PlatformTenantPlugin.ENDPOINT_TENANT_MEMBERS,
            new ListTenantMembersHandler(members));

        assertEquals(20, members(dispatcher, "OWNER", Map.of()).body().get("size").asInt());

        for (Map<String, List<String>> query : List.of(Map.of("page", List.of("0")), Map.of("page", List.of("first")),
                Map.of("page", List.of("100001")), Map.of("size", List.of("0")), Map.of("size", List.of("101")),
                Map.of("tenantId", List.of("43")), Map.of("memberId", List.of("8")))) {
            assertThrows(EndpointRequestInvalidException.class, () -> members(dispatcher, "OWNER", query),
                query.toString());
        }
        assertRefused(EndpointAccessDeniedException.PERMISSION_DENIED, 403,
            () -> members(dispatcher, "CUSTOMER", Map.of()));
        verify(members).list(42, AccessScope.TENANT, 7, first);
        verifyNoMoreInteractions(members);
    }

    private static EndpointResponse members(DefaultPluginEndpointDispatcher dispatcher, String role,
            Map<String, List<String>> query) {
        return dispatcher.invoke("GET", "/api/tenant/members", NO_BODY, query, headers(Map.of("x-actor-id", "2001",
            "x-tenant-id", "42", "x-auth-token-role", "actor", "x-auth-token-type", "access", "x-auth-token-scope",
            "actor", "x-auth-tenant-role-type", role, "x-auth-tenant-ref-id", "7")), NO_TRACE);
    }

    private static EndpointResponse accept(DefaultPluginEndpointDispatcher dispatcher, Object body,
            Map<String, String> caller) {
        return dispatcher.invoke("POST", "/api/tenant/first-owner-invitations/accept", bodyOf(body), Map.of(),
            headers(caller), NO_TRACE);
    }

    private static EndpointResponse session(DefaultPluginEndpointDispatcher dispatcher, Map<String, String> caller) {
        return dispatcher.invoke("GET", "/api/tenant/session", NO_BODY, Map.of(), headers(caller), NO_TRACE);
    }
}
