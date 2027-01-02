/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.endpoint;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.runtime.orchestrator.endpoint.EndpointAccessPolicy.AuthenticationMode;
import io.runtime.orchestrator.endpoint.EndpointAccessPolicy.PermissionDecision;
import io.runtime.orchestrator.endpoint.EndpointAccessPolicy.ResourcePolicy;
import io.runtime.orchestrator.endpoint.EndpointAccessPolicy.TenantContextMode;
import io.runtime.orchestrator.endpoint.EndpointAccessPolicy.TokenPolicy;
import io.runtime.orchestrator.persistence.TenantAccessPolicy;

/**
 * What an endpoint's declaration may say about its callers, and that nothing stands in for what it leaves out (root
 * BRX-RS-MANIFEST-017, MANIFEST-018; standard-link plan D300).
 */
class EndpointAccessPolicyTest {

    private static final Map<String, Object> PLATFORM_TOKEN = required("platform-token");
    private static final Map<String, Object> TENANT_ACTOR = required("tenant-actor");
    private static final Map<String, Object> ANONYMOUS = Map.of("mode", "anonymous", "policyRef", "approved-anonymous");
    private static final Map<String, Object> PERMISSION =
        Map.of("permissions", List.of("example:order:read"), "decision", "all", "resourcePolicyRef", "granted-scope");
    private static final Map<String, Object> PUBLIC_DATA = Map.of("resourcePolicyRef", "public-data");
    private static final Map<String, Object> NO_TENANT = Map.of("mode", "forbidden");
    private static final Map<String, Object> TOKENS_TENANT =
        Map.of("mode", "required", "sourcePolicyRef", "authenticated-tenant");

    @Test
    void aDeclarationIsTakenAsItStands() {
        EndpointAccessPolicy policy = EndpointAccessPolicy.fromDeclaration(
            PLATFORM_TOKEN,
            Map.of("permissions", List.of("platform:tenant:create", "platform:tenant:read"), "decision", "any",
                "resourcePolicyRef", "granted-scope"),
            NO_TENANT);

        assertEquals(new EndpointAccessPolicy(AuthenticationMode.REQUIRED, TokenPolicy.PLATFORM_TOKEN,
            Optional.empty(), Set.of("platform:tenant:create", "platform:tenant:read"),
            Optional.of(PermissionDecision.ANY), ResourcePolicy.GRANTED_SCOPE, TenantContextMode.FORBIDDEN,
            Optional.empty()), policy);
        assertTrue(policy.requiresVerifiedPrincipal());
        assertTrue(policy.permits(Set.of("platform:tenant:read")));
        assertFalse(policy.permits(Set.of("platform:admin:read")));
    }

    @Test
    void anEndpointWithoutPermissionsSaysWhyItNeedsNone() {
        EndpointAccessPolicy policy = EndpointAccessPolicy.fromDeclaration(ANONYMOUS, PUBLIC_DATA, NO_TENANT);

        assertEquals(new EndpointAccessPolicy(AuthenticationMode.ANONYMOUS, TokenPolicy.APPROVED_ANONYMOUS,
            Optional.empty(), Set.of(), Optional.empty(), ResourcePolicy.PUBLIC_DATA, TenantContextMode.FORBIDDEN, Optional.empty()), policy);
        assertFalse(policy.requiresVerifiedPrincipal());
        assertTrue(policy.permits(Set.of()));
    }

    static Stream<Arguments> declarationsThatLeaveSomethingOut() {
        return Stream.of(
            Arguments.of("authentication.mode", Map.of("policyRef", "platform-token"), PERMISSION, NO_TENANT),
            Arguments.of("authentication.mode", null, PERMISSION, NO_TENANT),
            Arguments.of("authentication.policyRef", Map.of("mode", "required"), PERMISSION, NO_TENANT),
            Arguments.of("authentication.policyRef", Map.of("mode", "anonymous"), PUBLIC_DATA, NO_TENANT),
            Arguments.of("authorization.decision", PLATFORM_TOKEN,
                Map.of("permissions", List.of("p"), "resourcePolicyRef", "granted-scope"), NO_TENANT),
            Arguments.of("authorization.permissions", PLATFORM_TOKEN,
                Map.of("decision", "all", "resourcePolicyRef", "granted-scope"), NO_TENANT),
            Arguments.of("authorization.permissions", PLATFORM_TOKEN, Map.of("resourcePolicyRef", "granted-scope"),
                NO_TENANT),
            Arguments.of("authorization.resourcePolicyRef", PLATFORM_TOKEN,
                Map.of("permissions", List.of("p"), "decision", "all"), NO_TENANT),
            Arguments.of("authorization.resourcePolicyRef", PLATFORM_TOKEN, null, NO_TENANT),
            Arguments.of("tenantContext.mode", PLATFORM_TOKEN, PERMISSION, Map.of()),
            Arguments.of("tenantContext.sourcePolicyRef", TENANT_ACTOR, PERMISSION, Map.of("mode", "required")),
            Arguments.of("tenantContext.sourcePolicyRef", TENANT_ACTOR, PERMISSION, Map.of("mode", "optional")));
    }

    @ParameterizedTest(name = "{0}: {1} {2} {3}")
    @MethodSource("declarationsThatLeaveSomethingOut")
    void nothingStandsInForWhatADeclarationLeavesOut(String field, Map<String, Object> authentication,
            Map<String, Object> authorization, Map<String, Object> tenantContext) {
        assertRefused(field, authentication, authorization, tenantContext);
    }

    static Stream<Arguments> namesTheRuntimeDoesNotKnow() {
        return Stream.of(
            Arguments.of("authentication.mode 'requried'", Map.of("mode", "requried", "policyRef", "platform-token"),
                PERMISSION, NO_TENANT),
            // The older setup of a platform administrator, which took its one-time token as a field of its request. It
            // went with identity-auth M1 slice 4: a setup is the identity protocol surface's.
            Arguments.of("authentication.mode 'setup-token'",
                Map.of("mode", "setup-token", "policyRef", "platform-setup-token"),
                Map.of("resourcePolicyRef", "request-credential"), NO_TENANT),
            Arguments.of("authentication.policyRef 'interactive-read'", required("interactive-read"), PERMISSION,
                NO_TENANT),
            Arguments.of("authentication.policyRef ' platform-token'", required(" platform-token"), PERMISSION,
                NO_TENANT),
            // One name for staff and end users alike, which no tenant's endpoint may take (multi-tenant
            // BRX-TENANT-AUTHZ-012).
            Arguments.of("authentication.policyRef 'authenticated-user'", required("authenticated-user"), PERMISSION,
                Map.of("mode", "optional", "sourcePolicyRef", "authenticated-tenant")),
            Arguments.of("authorization.decision 'most'", PLATFORM_TOKEN,
                Map.of("permissions", List.of("p"), "decision", "most", "resourcePolicyRef", "granted-scope"),
                NO_TENANT),
            Arguments.of("authorization.resourcePolicyRef 'order-owner'", PLATFORM_TOKEN,
                Map.of("permissions", List.of("p"), "decision", "all", "resourcePolicyRef", "order-owner"), NO_TENANT),
            Arguments.of("tenantContext.mode 'shared'", PLATFORM_TOKEN, PERMISSION, Map.of("mode", "shared")),
            Arguments.of("tenantContext.sourcePolicyRef 'any-tenant'", ANONYMOUS, PUBLIC_DATA,
                Map.of("mode", "forbidden", "sourcePolicyRef", "any-tenant")),
            Arguments.of("tenantContext.sourcePolicyRef 'authenticated-tenant'", ANONYMOUS, PUBLIC_DATA,
                Map.of("mode", "forbidden", "sourcePolicyRef", "authenticated-tenant")),
            Arguments.of("not 'first-owner-invitation-resolution'", TENANT_ACTOR, PERMISSION,
                Map.of("mode", "required", "sourcePolicyRef", "first-owner-invitation-resolution")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("namesTheRuntimeDoesNotKnow")
    void aNameTheRuntimeDoesNotKnowIsRefused(String named, Map<String, Object> authentication,
            Map<String, Object> authorization, Map<String, Object> tenantContext) {
        assertRefused(named, authentication, authorization, tenantContext);
    }

    @Test
    void whatAnEndpointAsksOfItsCallersProofIsNamedInFullAndKnownToTheRuntime() {
        // Root BRX-RS-SECURITY-015; super-admin BRX-SA-AUTH-007. Nothing stands in for what is left out, and an
        // endpoint whose word the runtime does not know does not start without the check.
        Map<String, Object> asked = Map.of("acr", "brix:aal2-phr", "maxAgePolicyRef", "platform-step-up");
        assertEquals(Optional.of(new EndpointAccessPolicy.StepUp("brix:aal2-phr", "platform-step-up")),
            EndpointAccessPolicy.fromDeclaration(askingFor("platform-token", asked), PERMISSION, NO_TENANT).stepUp());
        assertEquals(Optional.empty(),
            EndpointAccessPolicy.fromDeclaration(PLATFORM_TOKEN, PERMISSION, NO_TENANT).stepUp());

        Map<Object, String> refused = new LinkedHashMap<>();
        refused.put(Map.of("maxAgePolicyRef", "platform-step-up"), "authentication.stepUp.acr");
        refused.put(Map.of("acr", "brix:aal2-phr"), "endpoint step-up policy ''");
        refused.put(Map.of("acr", "brix:aal1", "maxAgePolicyRef", "platform-step-up"),
            "authentication.stepUp.acr 'brix:aal1'");
        refused.put(Map.of("acr", "brix:aal2-phr", "maxAgePolicyRef", "PT5M"), "endpoint step-up policy 'PT5M'");
        refused.put(Map.of("acr", "brix:aal2-phr", "maxAgePolicyRef", 300), "maxAgePolicyRef must be a string");
        refused.put("brix:aal2-phr", "authentication.stepUp must be a section");
        refused.put(Map.of(), "authentication.stepUp.acr");
        refused.forEach((stepUp, reason) ->
            assertRefused(reason, askingFor("platform-token", stepUp), PERMISSION, NO_TENANT));
    }

    @Test
    void administratorsAndStaffAreEachAskedInTheirOwnWay() {
        // Identity-auth §12: the platform takes a passkey of the last 5 minutes and nothing else (root S-19), a tenant's
        // staff confirm with a password and a code, which they all have, and it counts for 15 minutes.
        Map<String, Object> administrators = Map.of("acr", "brix:aal2-phr", "maxAgePolicyRef", "platform-step-up");
        Map<String, Object> staff = Map.of("acr", "brix:aal2", "maxAgePolicyRef", "staff-step-up");
        assertEquals(Optional.of(new EndpointAccessPolicy.StepUp("brix:aal2", "staff-step-up")),
            EndpointAccessPolicy.fromDeclaration(askingFor("tenant-actor", staff), PERMISSION, TOKENS_TENANT).stepUp());

        String platformTakes = "'platform-token' takes authentication.stepUp with acr 'brix:aal2-phr' and "
            + "maxAgePolicyRef 'platform-step-up'";
        String staffTakes = "'tenant-actor' takes authentication.stepUp with acr 'brix:aal2' and "
            + "maxAgePolicyRef 'staff-step-up'";
        for (Map<String, Object> other : List.of(staff,
                Map.<String, Object>of("acr", "brix:aal2", "maxAgePolicyRef", "platform-step-up"),
                Map.<String, Object>of("acr", "brix:aal2-phr", "maxAgePolicyRef", "staff-step-up"))) {
            assertRefused(platformTakes, askingFor("platform-token", other), PERMISSION, NO_TENANT);
        }
        for (Map<String, Object> other : List.of(administrators,
                Map.<String, Object>of("acr", "brix:aal2", "maxAgePolicyRef", "platform-step-up"),
                Map.<String, Object>of("acr", "brix:aal2-phr", "maxAgePolicyRef", "staff-step-up"))) {
            assertRefused(staffTakes, askingFor("tenant-actor", other), PERMISSION, TOKENS_TENANT);
        }
    }

    @Test
    void nobodyElseIsAskedToConfirmWhoTheyAre() {
        for (Map<String, Object> asked : List.of(
                Map.<String, Object>of("acr", "brix:aal2-phr", "maxAgePolicyRef", "platform-step-up"),
                Map.<String, Object>of("acr", "brix:aal2", "maxAgePolicyRef", "staff-step-up"))) {
            assertRefused("does not take authentication.stepUp", askingFor("tenant-subject", asked), PERMISSION,
                TOKENS_TENANT);
            assertRefused("does not take authentication.stepUp", askingFor("bootstrap-setup", asked), PERMISSION,
                NO_TENANT);
            assertRefused("does not take authentication.stepUp", askingFor("identity-token", asked),
                Map.of("resourcePolicyRef", "request-credential"), NO_TENANT);
            assertRefused("does not take authentication.stepUp",
                Map.of("mode", "anonymous", "policyRef", "approved-anonymous", "stepUp", asked), PUBLIC_DATA,
                NO_TENANT);
        }
    }

    private static Map<String, Object> askingFor(String tokenPolicy, Object stepUp) {
        return Map.of("mode", "required", "policyRef", tokenPolicy, "stepUp", stepUp);
    }

    @Test
    void aFieldOfAnotherTypeIsRefused() {
        assertRefused("authentication.mode must be a string", Map.of("mode", List.of("required")), PERMISSION,
            NO_TENANT);
        for (Object permissions : List.of("platform:tenant:create", List.of(" "), List.of(7))) {
            assertRefused("authorization.permissions", PLATFORM_TOKEN,
                Map.of("permissions", permissions, "decision", "all", "resourcePolicyRef", "granted-scope"), NO_TENANT);
        }
    }

    @Test
    void eachTokenPolicyBelongsToOneAuthenticationMode() {
        for (TokenPolicy token : TokenPolicy.values()) {
            for (AuthenticationMode mode : AuthenticationMode.values()) {
                if (mode != token.mode()) {
                    assertRefused("'" + token.value() + "' requires authentication.mode=" + token.mode().value(),
                        Map.of("mode", mode.value(), "policyRef", token.value()), PUBLIC_DATA, NO_TENANT);
                }
            }
        }
        assertEquals(Set.of(TokenPolicy.APPROVED_ANONYMOUS), policiesOf(AuthenticationMode.ANONYMOUS));
        assertEquals(List.of(AuthenticationMode.REQUIRED, AuthenticationMode.ANONYMOUS),
            List.of(AuthenticationMode.values()));
    }

    private static Set<TokenPolicy> policiesOf(AuthenticationMode mode) {
        return Stream.of(TokenPolicy.values()).filter(policy -> policy.mode() == mode).collect(Collectors.toSet());
    }

    @Test
    void aResourcePolicyGoesWithTheTokensItMakesSenseFor() {
        // Multi-tenant BRX-TENANT-AUTHZ-011: staff and platform administrators never read without a permission.
        Map<ResourcePolicy, Set<TokenPolicy>> accepted = new EnumMap<>(ResourcePolicy.class);
        for (ResourcePolicy resource : ResourcePolicy.values()) {
            accepted.put(resource, EnumSet.noneOf(TokenPolicy.class));
            for (TokenPolicy token : TokenPolicy.values()) {
                Map<String, Object> authorization = resource == ResourcePolicy.GRANTED_SCOPE ? PERMISSION
                    : Map.of("resourcePolicyRef", resource.value());
                try {
                    EndpointAccessPolicy.fromDeclaration(
                        Map.of("mode", token.mode().value(), "policyRef", token.value()), authorization,
                        tenantContextOf(token));
                    accepted.get(resource).add(token);
                } catch (IllegalArgumentException refused) {
                    assertTrue(refused.getMessage().contains("does not go with authentication.policyRef '"
                        + token.value() + "'"), refused.getMessage());
                }
            }
        }

        assertEquals(Map.of(
            ResourcePolicy.GRANTED_SCOPE, Set.of(TokenPolicy.PLATFORM_TOKEN, TokenPolicy.TENANT_ACTOR,
                TokenPolicy.TENANT_SUBJECT, TokenPolicy.BOOTSTRAP_SETUP),
            ResourcePolicy.PUBLIC_DATA, Set.of(TokenPolicy.APPROVED_ANONYMOUS, TokenPolicy.TENANT_SUBJECT),
            ResourcePolicy.REQUEST_CREDENTIAL, Set.of(TokenPolicy.APPROVED_ANONYMOUS, TokenPolicy.IDENTITY_TOKEN)),
            accepted);
    }

    private static Map<String, Object> tenantContextOf(TokenPolicy token) {
        return token.tenantTokenRole().isPresent() ? TOKENS_TENANT : NO_TENANT;
    }

    @Test
    void publicDataIsReadAndNeverChangedWithoutAPermission() {
        // Multi-tenant BRX-TENANT-AUTHZ-011, its last sentence.
        EndpointAccessPolicy everybody = EndpointAccessPolicy.fromDeclaration(ANONYMOUS, PUBLIC_DATA, NO_TENANT);
        EndpointAccessPolicy endUsers =
            EndpointAccessPolicy.fromDeclaration(required("tenant-subject"), PUBLIC_DATA, TOKENS_TENANT);
        EndpointAccessPolicy staff = EndpointAccessPolicy.fromDeclaration(TENANT_ACTOR, PERMISSION, TOKENS_TENANT);

        assertSame(everybody, everybody.forMethod("GET"));
        assertSame(endUsers, endUsers.forMethod("GET"));
        for (String method : List.of("POST", "PUT", "PATCH", "DELETE")) {
            for (EndpointAccessPolicy publicData : List.of(everybody, endUsers)) {
                IllegalArgumentException refused =
                    assertThrows(IllegalArgumentException.class, () -> publicData.forMethod(method));
                assertTrue(refused.getMessage().contains("'public-data' is for a GET, not for a " + method),
                    refused.getMessage());
            }
            assertSame(staff, staff.forMethod(method));
        }
    }

    @Test
    void permissionsGoWithTheGrantedScopeOnly() {
        for (ResourcePolicy resource : List.of(ResourcePolicy.PUBLIC_DATA, ResourcePolicy.REQUEST_CREDENTIAL)) {
            assertRefused("is for an endpoint without authorization.permissions", PLATFORM_TOKEN,
                Map.of("permissions", List.of("p"), "decision", "all", "resourcePolicyRef", resource.value()),
                NO_TENANT);
        }
    }

    @Test
    void aTenantContextComesWithATenantToken() {
        for (String token : List.of("tenant-actor", "tenant-subject")) {
            EndpointAccessPolicy policy =
                EndpointAccessPolicy.fromDeclaration(required(token), PERMISSION, TOKENS_TENANT);
            assertEquals(TenantContextMode.REQUIRED, policy.tenantContext());
            assertEquals(Optional.empty(), policy.tenantSourcePolicy());
        }
        for (String token : List.of("platform-token", "bootstrap-setup")) {
            assertRefused("tenantContext.mode=required", required(token), PERMISSION, TOKENS_TENANT);
        }
        assertRefused("tenantContext.mode=required", ANONYMOUS, PUBLIC_DATA, TOKENS_TENANT);
    }

    @Test
    void anEndpointThatWouldRefuseEveryCallIsRefusedItself() {
        // The access token of a tenant's user always carries the tenant, and forbidden refuses a call that brings one.
        for (String token : List.of("tenant-actor", "tenant-subject")) {
            assertRefused("tenantContext.mode=forbidden does not go with authentication.policyRef '" + token + "'",
                required(token), PERMISSION, NO_TENANT);
        }
    }

    @Test
    void aCallerWithoutATenantGetsNoneFromTheEndpoint() {
        // Super-admin BRX-SA-AUTH-001 and BRX-SA-BOOT-004, multi-tenant BRX-TENANT-ENTRY-005.
        Map<String, Object> optional = Map.of("mode", "optional", "sourcePolicyRef", "authenticated-tenant");

        for (String token : List.of("platform-token", "bootstrap-setup")) {
            assertRefused("'" + token + "' requires tenantContext.mode=forbidden", required(token), PERMISSION, optional);
        }
        assertRefused("'identity-token' requires tenantContext.mode=forbidden", required("identity-token"),
            Map.of("resourcePolicyRef", "request-credential"), optional);
    }

    @Test
    void anEndpointNamesOnlyTheCrossTenantAccessWhoseKeyComesWithTheRequest() {
        // Multi-tenant §6.4.
        Map<String, Object> credential = Map.of("resourcePolicyRef", "request-credential");

        assertEquals(Optional.of(TenantAccessPolicy.FIRST_OWNER_INVITATION_RESOLUTION),
            EndpointAccessPolicy.fromDeclaration(required("identity-token"), credential,
                crossTenant("first-owner-invitation-resolution")).tenantSourcePolicy());
        for (TenantAccessPolicy policy : TenantAccessPolicy.values()) {
            if (policy.keyBoundByRuntime()) {
                assertRefused("'" + policy.id() + "' is not for endpoints", required("identity-token"), credential,
                    crossTenant(policy.id()));
            }
        }
    }

    private static Map<String, Object> crossTenant(String policy) {
        return Map.of("mode", "forbidden", "sourcePolicyRef", policy);
    }

    @Test
    void aTokenIsAcceptedOnlyByThePoliciesMadeForIt() {
        assertEquals(Set.of(TokenPolicy.PLATFORM_TOKEN), accepting("platform-admin", "access", "PLATFORM"));
        assertEquals(Set.of(TokenPolicy.TENANT_ACTOR), accepting("actor", "access", "actor"));
        assertEquals(Set.of(TokenPolicy.TENANT_SUBJECT), accepting("subject", "access", "subject"));
        // The identity token a login issues names no role (convergence list point 45m-1).
        assertEquals(Set.of(TokenPolicy.IDENTITY_TOKEN), accepting(null, "identity", "identity"));
        // Super-admin SA-7; standard-link plan point 10b-7a (D97).
        assertEquals(Set.of(TokenPolicy.BOOTSTRAP_SETUP), accepting("bootstrap", "BOOTSTRAP_SETUP", "BOOTSTRAP"));
    }

    @Test
    void aTokenWhoseClassIsNotWholeIsAcceptedByNone() {
        for (List<String> token : List.of(
                List.of("", "", ""),
                List.of("platform-admin", "mfa_challenge", "PLATFORM"),
                List.of("platform-admin", "access", ""),
                List.of("platform-admin", "BOOTSTRAP_SETUP", "BOOTSTRAP"),
                List.of("actor", "access", "subject"),
                List.of("", "access", ""),
                List.of("actor", "identity", ""),
                List.of("actor", "", "identity"),
                List.of("bootstrap", "access", "BOOTSTRAP"),
                List.of("bootstrap", "BOOTSTRAP_SETUP", "PLATFORM"),
                List.of("bootstrap", "", ""))) {
            assertEquals(Set.of(), accepting(named(token.get(0)), named(token.get(1)), named(token.get(2))),
                token.toString());
        }
    }

    private static String named(String value) {
        return value.isEmpty() ? null : value;
    }

    private static Set<TokenPolicy> accepting(String role, String type, String scope) {
        return Stream.of(TokenPolicy.values()).filter(policy -> policy.accepts(role, type, scope))
            .collect(Collectors.toSet());
    }

    @Test
    void theTenantPoliciesSeparateManagementAndEndUserEndpoints() {
        assertEquals(Optional.of("actor"), TokenPolicy.TENANT_ACTOR.tenantTokenRole());
        assertEquals(Optional.of("subject"), TokenPolicy.TENANT_SUBJECT.tenantTokenRole());
        for (TokenPolicy other : EnumSet.complementOf(
                EnumSet.of(TokenPolicy.TENANT_ACTOR, TokenPolicy.TENANT_SUBJECT))) {
            assertTrue(other.tenantTokenRole().isEmpty(), other.value());
        }
    }

    private static Map<String, Object> required(String tokenPolicy) {
        return Map.of("mode", "required", "policyRef", tokenPolicy);
    }

    private static void assertRefused(String reason, Map<String, Object> authentication,
            Map<String, Object> authorization, Map<String, Object> tenantContext) {
        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
            () -> EndpointAccessPolicy.fromDeclaration(authentication, authorization, tenantContext));
        assertTrue(refused.getMessage().contains(reason), refused.getMessage());
    }
}
