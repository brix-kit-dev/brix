/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.Test;

import io.runtime.orchestrator.endpoint.EndpointAccessPolicy;
import io.runtime.orchestrator.endpoint.EndpointDeadlineExceededException;
import io.runtime.orchestrator.endpoint.EndpointResponse;
import io.runtime.orchestrator.endpoint.EndpointRoute;
import io.runtime.orchestrator.endpoint.TestEndpointAccessPolicies;
import io.runtime.orchestrator.endpoint.TestEndpointContracts;
import io.runtime.sdk.plugin.AccessDecision;
import io.runtime.sdk.plugin.CallerIdentity;
import io.runtime.sdk.plugin.CancellationSignal;
import io.runtime.sdk.plugin.EndpointInvocation;
import io.runtime.sdk.plugin.InvocationScope;
import io.runtime.sdk.plugin.TraceContext;

class OwnerUnitOfWorkEndpointBoundaryTest {

    private static final EndpointResponse ANSWER = new EndpointResponse(204, null);

    @Test
    void safeMethodsRunInAReadOnlyUnitOfWork() {
        RecordingPersistence persistence = new RecordingPersistence();
        OwnerUnitOfWorkEndpointBoundary boundary =
            new OwnerUnitOfWorkEndpointBoundary(owner -> Optional.of(persistence));

        assertSame(ANSWER, boundary.invoke(route("GET"), invocation(null), () -> ANSWER));
        assertSame(ANSWER, boundary.invoke(route("HEAD"), invocation(null), () -> ANSWER));
        assertEquals(List.of("readOnly", "readOnly"), persistence.modes());
    }

    @Test
    void writeMethodsRunInAReadWriteUnitOfWork() {
        RecordingPersistence persistence = new RecordingPersistence();
        OwnerUnitOfWorkEndpointBoundary boundary =
            new OwnerUnitOfWorkEndpointBoundary(owner -> Optional.of(persistence));

        for (String method : List.of("POST", "PUT", "PATCH", "DELETE")) {
            boundary.invoke(route(method), invocation(null), () -> ANSWER);
        }
        assertEquals(List.of("required", "required", "required", "required"), persistence.modes());
    }

    @Test
    void modulesWithoutOwnerPersistenceAreInvokedDirectly() {
        OwnerUnitOfWorkEndpointBoundary boundary =
            new OwnerUnitOfWorkEndpointBoundary(OwnerPersistenceProvider.none());

        assertSame(ANSWER, boundary.invoke(route("POST"), invocation(null), () -> ANSWER));
    }

    @Test
    void aPluginWithoutTablesRunsInItsCallersTenantToo() {
        // Its keys and files are the tenant's (multi-tenant T-14; standard-link plan §11.1, item 21 of the 22, D417).
        OwnerUnitOfWorkEndpointBoundary boundary =
            new OwnerUnitOfWorkEndpointBoundary(OwnerPersistenceProvider.none());
        List<TenantScope> scopes = new ArrayList<>();

        boundary.invoke(route("GET"), invocation("7"), () -> {
            scopes.add(TenantScopes.requested());
            return ANSWER;
        });

        assertEquals(List.of(TenantScope.tenant(7L)), scopes);
        assertEquals(TenantScope.none(), TenantScopes.requested(), "the scope must not outlive the call");
    }

    @Test
    void ownerIsResolvedFromTheRouteModule() {
        RecordingPersistence persistence = new RecordingPersistence();
        OwnerUnitOfWorkEndpointBoundary boundary = new OwnerUnitOfWorkEndpointBoundary(
            owner -> "owner-plugin".equals(owner) ? Optional.of(persistence) : Optional.empty());

        boundary.invoke(new EndpointRoute("other-plugin", "other.read", "GET", "/api/other",
            TestEndpointAccessPolicies.tenantActor("other:read"), invocation -> null, TestEndpointContracts.any()),
            invocation(null), () -> null);
        assertTrue(persistence.modes().isEmpty());
    }

    @Test
    void aVerifiedTenantBindsThatTenantOnly() {
        RecordingPersistence persistence = new RecordingPersistence();
        OwnerUnitOfWorkEndpointBoundary boundary =
            new OwnerUnitOfWorkEndpointBoundary(owner -> Optional.of(persistence));

        boundary.invoke(route("GET"), invocation("7"), () -> null);

        assertEquals(List.of(TenantScope.tenant(7L)), persistence.scopes());
        assertEquals(TenantScope.none(), TenantScopes.requested(), "the scope must not outlive the call");
    }

    @Test
    void entriesWithoutAVerifiedTenantReachNoTenantData() {
        RecordingPersistence persistence = new RecordingPersistence();
        OwnerUnitOfWorkEndpointBoundary boundary =
            new OwnerUnitOfWorkEndpointBoundary(owner -> Optional.of(persistence));

        boundary.invoke(route("GET"), invocation(null), () -> null);
        boundary.invoke(route("POST", TestEndpointAccessPolicies.anonymous()), invocation("7"), () -> null);

        assertEquals(List.of(TenantScope.none(), TenantScope.none()), persistence.scopes());
    }

    @Test
    void aTenantThatIsNoNumberNeverRunsAsACallForNoTenant() {
        // The access guard refuses it first; should it get here, the call fails (item 21 of the 22, D417).
        RecordingPersistence persistence = new RecordingPersistence();
        OwnerUnitOfWorkEndpointBoundary boundary =
            new OwnerUnitOfWorkEndpointBoundary(owner -> Optional.of(persistence));

        assertThrows(NumberFormatException.class,
            () -> boundary.invoke(route("GET"), invocation("acme"), () -> null));
        assertEquals(List.of(), persistence.scopes());
    }

    @Test
    void aSourcePolicyEntryGetsItsRegisteredPolicy() {
        RecordingPersistence persistence = new RecordingPersistence();
        OwnerUnitOfWorkEndpointBoundary boundary =
            new OwnerUnitOfWorkEndpointBoundary(owner -> Optional.of(persistence));

        boundary.invoke(route("POST", EndpointAccessPolicy.fromDeclaration(
            Map.of("mode", "required", "policyRef", "identity-token"),
            Map.of("resourcePolicyRef", "request-credential"),
            Map.of("mode", "forbidden", "sourcePolicyRef", "first-owner-invitation-resolution"))), invocation(null),
            () -> null);

        assertEquals(List.of(TenantScope.policy(TenantAccessPolicy.FIRST_OWNER_INVITATION_RESOLUTION, null)),
            persistence.scopes());
    }

    @Test
    void aCallsTransactionLastsNoLongerThanTheTimeLeftBeforeItsDeadline() {
        // Standard-link plan L7.5: statements stop, and connection waits end, at the endpoint's deadline.
        RecordingPersistence persistence = new RecordingPersistence();
        List<String> calls = new java.util.ArrayList<>();
        OwnerPersistenceProvider owners = new OwnerPersistenceProvider() {
            @Override
            public Optional<io.runtime.sdk.capability.PersistenceCapability> forOwner(String ownerModuleId) {
                return Optional.of(persistence);
            }

            @Override
            public <T> T readOnly(String ownerModuleId, Duration timeout, java.util.function.Supplier<T> work) {
                calls.add("readOnly " + within(timeout));
                return work.get();
            }

            @Override
            public <T> T readWrite(String ownerModuleId, Duration timeout, java.util.function.Supplier<T> work) {
                calls.add("readWrite " + within(timeout));
                return work.get();
            }
        };
        OwnerUnitOfWorkEndpointBoundary boundary = new OwnerUnitOfWorkEndpointBoundary(owners);

        boundary.invoke(route("GET"), invocationUntil(Instant.now().plusSeconds(5)), () -> null);
        boundary.invoke(route("POST"), invocationUntil(Instant.now().plusSeconds(5)), () -> null);

        assertEquals(List.of("readOnly true", "readWrite true"), calls);
    }

    @Test
    void aCallPastItsDeadlineOpensNoTransaction() {
        RecordingPersistence persistence = new RecordingPersistence();
        OwnerUnitOfWorkEndpointBoundary boundary =
            new OwnerUnitOfWorkEndpointBoundary(owner -> Optional.of(persistence));

        assertThrows(EndpointDeadlineExceededException.class,
            () -> boundary.invoke(route("POST"), invocationUntil(Instant.now().minusMillis(1)), () -> ANSWER));
        assertTrue(persistence.modes().isEmpty());
    }

    private static boolean within(Duration timeout) {
        return timeout.compareTo(Duration.ofSeconds(4)) > 0 && timeout.compareTo(Duration.ofSeconds(5)) <= 0;
    }

    private static EndpointInvocation<Object> invocationUntil(Instant deadline) {
        return invocation(null, deadline);
    }

    private static EndpointInvocation<Object> invocation(String tenantId, Instant deadline) {
        return new EndpointInvocation<>(null, CallerIdentity.service("owner-plugin"),
            new InvocationScope(Optional.ofNullable(tenantId)), AccessDecision.none(),
            new TraceContext("00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01", null), deadline,
            CancellationSignal.none(), Optional.empty(), Set.of(), Optional.empty());
    }

    private static EndpointRoute route(String method) {
        return route(method, TestEndpointAccessPolicies.tenantActor("owner:read"));
    }

    private static EndpointRoute route(String method, EndpointAccessPolicy policy) {
        return new EndpointRoute("owner-plugin", "owner.entry", method, "/api/owner", policy, invocation -> null,
            TestEndpointContracts.any());
    }

    private static EndpointInvocation<Object> invocation(String tenantId) {
        return invocation(tenantId, Instant.now().plusSeconds(5));
    }
}
