/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.tenant.endpoint;

import static io.brix.platform.tenant.endpoint.TestEndpointCalls.NO_TRACE;
import static io.brix.platform.tenant.endpoint.TestEndpointCalls.assertRefused;
import static io.brix.platform.tenant.endpoint.TestEndpointCalls.bodyOf;
import static io.brix.platform.tenant.endpoint.TestEndpointCalls.declared;
import static io.brix.platform.tenant.endpoint.TestEndpointCalls.headers;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.brix.platform.tenant.PlatformTenantPlugin;
import io.brix.platform.tenant.enums.TenantMemberType;
import io.brix.platform.tenant.service.StaffCaller;
import io.brix.platform.tenant.service.TenantMemberService;
import io.runtime.orchestrator.endpoint.EndpointAccessDeniedException;
import io.runtime.orchestrator.endpoint.EndpointRequestInvalidException;
import io.runtime.orchestrator.endpoint.EndpointResponse;

/** What a tenant's staff changes of its members, as the manifest has it: who may, what it takes, what it answers. */
class MemberChangeEndpointsTest {

    private final TenantMemberService members = mock(TenantMemberService.class);
    /** When the caller has last proved who they are. */
    private Instant proved = Instant.now();

    /** The endpoint asks for one permission alone, so that not even an owner appoints one here. */
    @Test
    void anOwnerAndAnAdministratorGiveAMemberAnotherRole() {
        for (String role : List.of("OWNER", "ADMIN")) {
            EndpointResponse answer = changeRole(role, "9007199254740993", Map.of("role", "ADMIN"));
            assertEquals(204, answer.status(), role);
            assertNull(answer.body());
        }
        verify(members, times(2)).changeRole(new StaffCaller(42, 7, false), 9007199254740993L, TenantMemberType.ADMIN);

        for (String role : List.of("MEMBER", "CUSTOMER")) {
            assertRefused(EndpointAccessDeniedException.PERMISSION_DENIED, 403,
                () -> changeRole(role, "8", Map.of("role", "ADMIN")));
        }
        proved = Instant.now().minus(Duration.ofMinutes(16));
        assertRefused(EndpointAccessDeniedException.STEP_UP_REQUIRED, 401,
            () -> changeRole("OWNER", "8", Map.of("role", "ADMIN")));
        verifyNoMoreInteractions(members);
    }

    @Test
    void aRoleIsThatOfAnAdministratorOrAMember() {
        for (String role : List.of("OWNER", "CUSTOMER", "GUEST", "admin", "")) {
            assertInvalid("8", Map.of("role", role));
        }
        assertInvalid("8", Map.of());
        assertInvalid("8", Map.of("role", "MEMBER", "tenantId", "43"));
        for (String member : List.of("0", "-1", "me")) {
            assertInvalid(member, Map.of("role", "MEMBER"));
        }
        verifyNoInteractions(members);
    }

    private void assertInvalid(String member, Map<String, Object> body) {
        assertThrows(EndpointRequestInvalidException.class, () -> changeRole("OWNER", member, body),
            member + " " + body);
    }

    private EndpointResponse changeRole(String role, String member, Map<String, Object> body) {
        return declared(PlatformTenantPlugin.ENDPOINT_TENANT_MEMBER_ROLE, new ChangeMemberRoleHandler(members))
            .invoke("PUT", "/api/tenant/members/" + member + "/role", bodyOf(body), Map.of(), staff(role), NO_TRACE);
    }

    private Map<String, List<String>> staff(String role) {
        return headers(Map.of("x-actor-id", "2001", "x-tenant-id", "42", "x-auth-token-role", "actor",
            "x-auth-token-type", "access", "x-auth-token-scope", "actor", "x-auth-tenant-role-type", role,
            "x-auth-tenant-ref-id", "7", "x-auth-acr", "brix:aal2", "x-auth-time", proved.toString()));
    }
}
