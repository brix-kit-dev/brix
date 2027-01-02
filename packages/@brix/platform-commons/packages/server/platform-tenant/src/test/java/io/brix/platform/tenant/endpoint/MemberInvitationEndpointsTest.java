/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.Test;

import io.brix.platform.tenant.PlatformTenantPlugin;
import io.brix.platform.tenant.enums.TenantMemberType;
import io.brix.platform.tenant.service.MemberInvitationService;
import io.brix.platform.tenant.service.MemberInvitationView;
import io.brix.platform.tenant.service.StaffCaller;
import io.runtime.orchestrator.endpoint.DefaultPluginEndpointDispatcher;
import io.runtime.orchestrator.endpoint.EndpointAccessDeniedException;
import io.runtime.orchestrator.endpoint.EndpointRequestInvalidException;
import io.runtime.orchestrator.endpoint.EndpointResponse;
import io.runtime.sdk.page.Page;
import io.runtime.sdk.page.PageRequest;
import io.runtime.sdk.plugin.AccessDecision;
import io.runtime.sdk.plugin.AccessScope;
import io.runtime.sdk.plugin.CallerIdentity;
import io.runtime.sdk.plugin.CancellationSignal;
import io.runtime.sdk.plugin.EndpointHandler;
import io.runtime.sdk.plugin.EndpointInvocation;
import io.runtime.sdk.plugin.InvocationScope;
import io.runtime.sdk.plugin.TraceContext;

/**
 * The endpoints for the invitations of a tenant's own staff as the manifest declares them (multi-tenant §5.5, §9.8.2):
 * who gets through to the service, as whom, and what an answer holds.
 */
class MemberInvitationEndpointsTest {

    private static final String PATH = "/api/tenant/member-invitations";
    private static final OffsetDateTime SENT = OffsetDateTime.parse("2027-01-01T00:00:00Z");
    private static final MemberInvitationView INVITATION = new MemberInvitationView(9007199254740993L,
        "new@example.test", TenantMemberType.ADMIN, false, SENT, SENT.plusDays(7));
    private static final String INVITATION_JSON = """
        {"invitationId":"9007199254740993","email":"new@example.test","role":"ADMIN","status":"PENDING",\
        "createdAt":"2027-01-01T00:00:00Z","expiresAt":"2027-01-08T00:00:00Z"}""";
    private static final Map<String, Object> NEW_ADMINISTRATOR = Map.of("email", "new@example.test", "role", "ADMIN");

    private final MemberInvitationService invitations = mock(MemberInvitationService.class);
    /** When the caller has last proved who they are. */
    private Instant proved = Instant.now();

    @Test
    void anOwnerAndAnAdministratorInviteAndOnlyTheOwnerMayAppointOwners() {
        Map.of("OWNER", true, "ADMIN", false).forEach((role, mayAppointOwners) -> {
            StaffCaller caller = new StaffCaller(42, 7, TenantMemberType.valueOf(role), mayAppointOwners);
            when(invitations.invite(caller, "new@example.test", TenantMemberType.ADMIN)).thenReturn(INVITATION);
            when(invitations.resend(caller, 5)).thenReturn(INVITATION);

            for (EndpointResponse answer : List.of(invite(role, NEW_ADMINISTRATOR), resend(role, "5"))) {
                assertEquals(200, answer.status(), role);
                assertEquals(INVITATION_JSON, answer.body().toString(), "nothing of the link");
            }
            EndpointResponse revoked = revoke(role, "5");
            assertEquals(204, revoked.status());
            assertNull(revoked.body());
            verify(invitations).invite(caller, "new@example.test", TenantMemberType.ADMIN);
            verify(invitations).resend(caller, 5);
            verify(invitations).revoke(caller, 5);
        });

        for (String role : List.of("MEMBER", "CUSTOMER")) {
            assertRefused(EndpointAccessDeniedException.PERMISSION_DENIED, 403, () -> invite(role, NEW_ADMINISTRATOR));
            assertRefused(EndpointAccessDeniedException.PERMISSION_DENIED, 403, () -> resend(role, "5"));
            assertRefused(EndpointAccessDeniedException.PERMISSION_DENIED, 403, () -> revoke(role, "5"));
        }
        verifyNoMoreInteractions(invitations);
    }

    /** Multi-tenant §9.8.2: whoever has sat down at the computer of somebody who is signed in changes nothing. */
    @Test
    void whoHasNotConfirmedWhoTheyAreLatelyOnlyReads() {
        proved = Instant.now().minus(Duration.ofMinutes(16));
        PageRequest first = new PageRequest(1, 20, List.of());
        when(invitations.open(42, AccessScope.TENANT, first)).thenReturn(Page.of(first, List.of(), 0));

        assertRefused(EndpointAccessDeniedException.STEP_UP_REQUIRED, 401, () -> invite("OWNER", NEW_ADMINISTRATOR));
        assertRefused(EndpointAccessDeniedException.STEP_UP_REQUIRED, 401, () -> resend("OWNER", "5"));
        assertRefused(EndpointAccessDeniedException.STEP_UP_REQUIRED, 401, () -> revoke("OWNER", "5"));
        assertEquals(200, list("OWNER", Map.of()).status());

        verify(invitations).open(42, AccessScope.TENANT, first);
        verifyNoMoreInteractions(invitations);
    }

    /** The runtime lets in whoever holds either of the two permissions; no role of today holds the second alone. */
    @Test
    void theRightToAppointOwnersAloneIsNoRightToInvite() {
        for (Map<String, AccessScope> held : List.of(Map.of("tenant:owner:transfer", AccessScope.TENANT),
                Map.of("tenant:owner:transfer", AccessScope.TENANT, "tenant:member:invite", AccessScope.SELF))) {
            assertNoRightToInvite(new InviteMemberHandler(invitations),
                new InviteMemberRequest("new@example.test", TenantMemberType.MEMBER), held);
            assertNoRightToInvite(new ResendMemberInvitationHandler(invitations), new MemberInvitationRequest(5), held);
            assertNoRightToInvite(new RevokeMemberInvitationHandler(invitations), new MemberInvitationRequest(5), held);
        }
        verifyNoInteractions(invitations);

        new RevokeMemberInvitationHandler(invitations).handle(call(new MemberInvitationRequest(5),
            Map.of("tenant:member:invite", AccessScope.TENANT, "tenant:owner:transfer", AccessScope.SELF)));
        verify(invitations).revoke(new StaffCaller(42, 7, TenantMemberType.OWNER, false), 5);
    }

    private static <I> void assertNoRightToInvite(
            EndpointHandler<I, ?> handler, I body, Map<String, AccessScope> held) {
        PlatformTenantEndpointException refused =
            assertThrows(PlatformTenantEndpointException.class, () -> handler.handle(call(body, held)));

        assertEquals(PlatformTenantEndpointException.Code.MEMBER_INVITE_PERMISSION_REQUIRED, refused.errorCode());
    }

    private static <I> EndpointInvocation<I> call(I body, Map<String, AccessScope> held) {
        return new EndpointInvocation<>(body,
            new CallerIdentity("platform-tenant", Optional.of("2001"), Optional.of("actor")),
            new InvocationScope(Optional.of("42")),
            new AccessDecision(held.keySet(), held, Optional.of("OWNER"), Optional.of("7"), held),
            new TraceContext("00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01", null),
            Instant.now().plusSeconds(30), CancellationSignal.none(), Optional.empty(), Set.of(), Optional.empty());
    }

    @Test
    void anInvitationTakesAPlainAddressAndARoleOfTheStaff() {
        for (String email : List.of("", "new", "@example.test", "new@", "a,b@example.test",
                "new@example.test,x@example.test", "New <new@example.test>", "new@exa mple.test", " new@example.test",
                "a@b@example.test", "n".repeat(116) + "@example.test")) {
            assertInvalid(() -> invite("OWNER", Map.of("email", email, "role", "MEMBER")), email);
        }
        for (String role : List.of("CUSTOMER", "GUEST", "owner", "")) {
            assertInvalid(() -> invite("OWNER", Map.of("email", "new@example.test", "role", role)), role);
        }
        for (Map<String, Object> body : List.<Map<String, Object>>of(Map.of(), Map.of("email", "new@example.test"),
                Map.of("role", "MEMBER"), Map.of("email", "new@example.test", "role", "MEMBER", "tenantId", "43"))) {
            assertInvalid(() -> invite("OWNER", body), body.toString());
        }
        for (String id : List.of("0", "-1", "latest")) {
            assertInvalid(() -> resend("OWNER", id), id);
            assertInvalid(() -> revoke("OWNER", id), id);
        }
        verifyNoInteractions(invitations);
    }

    @Test
    void theListHandsOnWhatTheRoleMaySee() {
        MemberInvitationView late = new MemberInvitationView(8, "late@example.test", TenantMemberType.OWNER, true, SENT,
            SENT.plusDays(7));
        PageRequest asked = new PageRequest(3, 2, List.of());
        when(invitations.open(42, AccessScope.TENANT, asked)).thenReturn(Page.of(asked, List.of(INVITATION, late), 8));
        when(invitations.open(42, AccessScope.SELF, asked)).thenReturn(Page.of(asked, List.of(), 0));
        String everything = """
            {"items":[%s,{"invitationId":"8","email":"late@example.test","role":"OWNER","status":"EXPIRED",\
            "createdAt":"2027-01-01T00:00:00Z","expiresAt":"2027-01-08T00:00:00Z"}],\
            "page":3,"size":2,"total":8}""".formatted(INVITATION_JSON);

        Map.of("OWNER", everything, "ADMIN", everything,
            "MEMBER", "{\"items\":[],\"page\":3,\"size\":2,\"total\":0}").forEach((role, expected) -> {
                EndpointResponse answer = list(role, Map.of("page", List.of("3"), "size", List.of("2")));
                assertEquals(200, answer.status(), role);
                assertEquals(expected, answer.body().toString(), role);
            });
    }

    @Test
    void theListStartsWithTheNewestTwentyAndRefusesAPageItCannotHave() {
        PageRequest first = new PageRequest(1, 20, List.of());
        when(invitations.open(42, AccessScope.TENANT, first)).thenReturn(Page.of(first, List.of(), 0));

        assertEquals(20, list("OWNER", Map.of()).body().get("size").asInt());

        for (Map<String, List<String>> query : List.of(Map.of("page", List.of("0")), Map.of("page", List.of("100001")),
                Map.of("size", List.of("0")), Map.of("size", List.of("101")), Map.of("tenantId", List.of("43")))) {
            assertInvalid(() -> list("OWNER", query), query.toString());
        }
        assertRefused(EndpointAccessDeniedException.PERMISSION_DENIED, 403, () -> list("CUSTOMER", Map.of()));
        verify(invitations).open(42, AccessScope.TENANT, first);
        verifyNoMoreInteractions(invitations);
    }

    private static void assertInvalid(org.junit.jupiter.api.function.Executable call, String what) {
        assertThrows(EndpointRequestInvalidException.class, call, what);
    }

    private EndpointResponse list(String role, Map<String, List<String>> query) {
        return declared(PlatformTenantPlugin.ENDPOINT_MEMBER_INVITATIONS, new ListMemberInvitationsHandler(invitations))
            .invoke("GET", PATH, NO_BODY, query, staff(role), NO_TRACE);
    }

    private EndpointResponse invite(String role, Map<String, Object> body) {
        return declared(PlatformTenantPlugin.ENDPOINT_MEMBER_INVITATION_CREATE, new InviteMemberHandler(invitations))
            .invoke("POST", PATH, bodyOf(body), Map.of(), staff(role), NO_TRACE);
    }

    private EndpointResponse resend(String role, String invitation) {
        DefaultPluginEndpointDispatcher dispatcher = declared(PlatformTenantPlugin.ENDPOINT_MEMBER_INVITATION_RESEND,
            new ResendMemberInvitationHandler(invitations));
        return dispatcher.invoke("POST", PATH + "/" + invitation + "/resend", NO_BODY, Map.of(), staff(role), NO_TRACE);
    }

    private EndpointResponse revoke(String role, String invitation) {
        DefaultPluginEndpointDispatcher dispatcher = declared(PlatformTenantPlugin.ENDPOINT_MEMBER_INVITATION_REVOKE,
            new RevokeMemberInvitationHandler(invitations));
        return dispatcher.invoke("DELETE", PATH + "/" + invitation, NO_BODY, Map.of(), staff(role), NO_TRACE);
    }

    private Map<String, List<String>> staff(String role) {
        return headers(Map.of("x-actor-id", "2001", "x-tenant-id", "42", "x-auth-token-role", "actor",
            "x-auth-token-type", "access", "x-auth-token-scope", "actor", "x-auth-tenant-role-type", role,
            "x-auth-tenant-ref-id", "7", "x-auth-acr", "brix:aal2", "x-auth-time", proved.toString()));
    }
}
