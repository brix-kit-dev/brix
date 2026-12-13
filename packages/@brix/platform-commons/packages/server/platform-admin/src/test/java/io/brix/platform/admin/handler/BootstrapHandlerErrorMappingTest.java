/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.admin.handler;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.Test;

import io.brix.platform.admin.dto.BootstrapSessionRequest;
import io.brix.platform.admin.dto.CreateFirstAdminRequest;
import io.brix.platform.identity.internal.BootstrapSessionView;
import io.brix.platform.identity.internal.PlatformAdminCreationView;
import io.brix.platform.identity.internal.PlatformBootstrapAdministration;
import io.runtime.orchestrator.operational.OperationalContext;
import io.runtime.orchestrator.operational.OperationalModuleIdentity;
import io.runtime.orchestrator.operational.RuntimeOperationalView;
import io.runtime.sdk.error.ErrorCategory;
import io.runtime.sdk.plugin.EndpointInvocation;

/**
 * The two bootstrap handlers answer the bootstrap owner's refusals by category, with platform-admin's own codes, and
 * treat what the runtime refuses before them as an invariant (standard-link queue item 39, 39d, D263).
 */
class BootstrapHandlerErrorMappingTest {

    private final PlatformBootstrapAdministration bootstrapAdministration =
            org.mockito.Mockito.mock(PlatformBootstrapAdministration.class);
    private final TestOperationalContext context = new TestOperationalContext(bootstrapAdministration);

    @Test
    void openSessionDelegatesToBootstrapOwner() {
        when(bootstrapAdministration.openSession(any()))
                .thenReturn(new BootstrapSessionView("BOOTSTRAP_SETUP", "bootstrap-token", 300));

        var response = new OpenBootstrapSessionHandler(context)
                .handle(invocation(new BootstrapSessionRequest("setup-code"), Map.of(), Optional.empty()));

        assertEquals("BOOTSTRAP_SETUP", response.tokenType());
        assertEquals("bootstrap-token", response.accessToken());
        assertEquals(300, response.expiresIn());
    }

    @Test
    void openSessionInvalidRequestIsAnInvalidRequestOfPlatformAdmin() {
        IllegalArgumentException refused = new IllegalArgumentException("bootstrap setup code is invalid");
        when(bootstrapAdministration.openSession(any())).thenThrow(refused);

        PlatformAdminEndpointException ex = assertThrows(
                PlatformAdminEndpointException.class,
                () -> new OpenBootstrapSessionHandler(context)
                        .handle(invocation(new BootstrapSessionRequest("bad-code"), Map.of(), Optional.empty())));

        assertEquals("platform-admin.bootstrap_request_invalid", ex.errorCode().wireCode());
        assertEquals(ErrorCategory.INVALID, ex.errorCode().category());
        assertSame(refused, ex.getCause());
    }

    @Test
    void openSessionTreatsATenantContextAsAnInvariant() {
        // The runtime refuses it before the handler (PlatformAdminEndpointAuthorizationTest).
        assertThrows(
                IllegalStateException.class,
                () -> new OpenBootstrapSessionHandler(context).handle(
                        invocation(new BootstrapSessionRequest("setup-code"), Map.of(), Optional.of("tenant-a"))));

        verify(bootstrapAdministration, never()).openSession(any());
    }

    @Test
    void openSessionOwnerNotReadyIsAConflictOfPlatformAdmin() {
        IllegalStateException closed = new IllegalStateException("bootstrap is closed");
        when(bootstrapAdministration.openSession(any())).thenThrow(closed);

        PlatformAdminEndpointException ex = assertThrows(
                PlatformAdminEndpointException.class,
                () -> new OpenBootstrapSessionHandler(context)
                        .handle(invocation(new BootstrapSessionRequest("setup-code"), Map.of(), Optional.empty())));

        assertEquals("platform-admin.bootstrap_not_ready", ex.errorCode().wireCode());
        assertEquals(ErrorCategory.CONFLICT, ex.errorCode().category());
        assertSame(closed, ex.getCause());
    }

    @Test
    void createFirstAdminDelegatesTheVerifiedSessionToBootstrapOwner() {
        // Standard-link plan point 10b-7a (D96, D99): the owner gets the session the runtime verified.
        when(bootstrapAdministration.createFirstAdmin(any()))
                .thenReturn(new PlatformAdminCreationView(100L, 200L, true));

        var response = new CreateFirstAdminHandler(context).handle(invocation(
                new CreateFirstAdminRequest("Owner", "owner@example.invalid", null),
                Map.of(),
                Optional.empty(),
                Optional.of("session-jti"))).toCompletableFuture().join();

        assertEquals(100L, response.id());
        assertEquals(200L, response.identityId());
        assertEquals(true, response.setupLinkSent());
        verify(bootstrapAdministration).createFirstAdmin(argThat(command ->
                "session-jti".equals(command.bootstrapSessionId())
                        && "Owner".equals(command.username())
                        && "owner@example.invalid".equals(command.email())));
    }

    @Test
    void createFirstAdminNamesTheSessionEvenWhenATokenReachesIt() {
        when(bootstrapAdministration.createFirstAdmin(any()))
                .thenReturn(new PlatformAdminCreationView(100L, 200L, true));

        new CreateFirstAdminHandler(context).handle(invocation(
                new CreateFirstAdminRequest("Owner", "owner@example.invalid", null),
                Map.of("authorization", List.of("Bearer bootstrap-token")),
                Optional.empty(),
                Optional.of("session-jti")));

        verify(bootstrapAdministration).createFirstAdmin(argThat(command ->
                "session-jti".equals(command.bootstrapSessionId())));
    }

    @Test
    void createFirstAdminTreatsAMissingSessionAsAnInvariant() {
        // The runtime answers 401 endpoint.authentication_required before the handler
        // (PlatformAdminEndpointAuthorizationTest).
        assertThrows(
                IllegalStateException.class,
                () -> new CreateFirstAdminHandler(context).handle(invocation(
                        new CreateFirstAdminRequest("Owner", "owner@example.invalid", null),
                        Map.of("authorization", List.of("Bearer bootstrap-token")),
                        Optional.empty())));

        verify(bootstrapAdministration, never()).createFirstAdmin(any());
    }

    @Test
    void createFirstAdminInvalidRequestIsAnInvalidRequestOfPlatformAdmin() {
        IllegalArgumentException refused = new IllegalArgumentException("bootstrap session is invalid");
        when(bootstrapAdministration.createFirstAdmin(any())).thenThrow(refused);

        PlatformAdminEndpointException ex = assertThrows(
                PlatformAdminEndpointException.class,
                () -> new CreateFirstAdminHandler(context).handle(invocation(
                        new CreateFirstAdminRequest("Owner", "owner@example.invalid", null),
                        Map.of(),
                        Optional.empty(),
                        Optional.of("session-jti"))));

        assertEquals("platform-admin.bootstrap_request_invalid", ex.errorCode().wireCode());
        assertEquals(ErrorCategory.INVALID, ex.errorCode().category());
        assertSame(refused, ex.getCause());
    }

    @Test
    void createFirstAdminTreatsATenantContextAsAnInvariant() {
        // The runtime answers 403 endpoint.tenant_context_forbidden before the handler.
        assertThrows(
                IllegalStateException.class,
                () -> new CreateFirstAdminHandler(context).handle(invocation(
                        new CreateFirstAdminRequest("Owner", "owner@example.invalid", null),
                        Map.of(),
                        Optional.of("tenant-a"),
                        Optional.of("session-jti"))));

        verify(bootstrapAdministration, never()).createFirstAdmin(any());
    }

    @Test
    void createFirstAdminOwnerNotReadyIsAConflictOfPlatformAdmin() {
        IllegalStateException closed = new IllegalStateException("bootstrap is closed");
        when(bootstrapAdministration.createFirstAdmin(any())).thenThrow(closed);

        PlatformAdminEndpointException ex = assertThrows(
                PlatformAdminEndpointException.class,
                () -> new CreateFirstAdminHandler(context).handle(invocation(
                        new CreateFirstAdminRequest("Owner", "owner@example.invalid", null),
                        Map.of(),
                        Optional.empty(),
                        Optional.of("session-jti"))));

        assertEquals("platform-admin.bootstrap_not_ready", ex.errorCode().wireCode());
        assertEquals(ErrorCategory.CONFLICT, ex.errorCode().category());
        assertSame(closed, ex.getCause());
    }

    private static <T> EndpointInvocation<T> invocation(
            T body,
            Map<String, List<String>> headers,
            Optional<String> tenantId) {
        return invocation(body, headers, tenantId, Optional.empty());
    }

    private static <T> EndpointInvocation<T> invocation(
            T body,
            Map<String, List<String>> headers,
            Optional<String> tenantId,
            Optional<String> actorId) {
        return new EndpointInvocation<>(
                body,
                Map.of(),
                Map.of(),
                headers,
                tenantId,
                actorId,
                Optional.of("trace-1"),
                Instant.now().plusSeconds(30));
    }

    private record TestOperationalContext(
            PlatformBootstrapAdministration bootstrapAdministration) implements OperationalContext {

        @Override
        public OperationalModuleIdentity moduleIdentity() {
            return new OperationalModuleIdentity("platform-admin", "3.2.0", "platform-commons");
        }

        @Override
        public RuntimeOperationalView runtimeView() {
            return new RuntimeOperationalView() {
                @Override
                public long entryGeneration() {
                    return 1L;
                }

                @Override
                public boolean ready() {
                    return true;
                }

                @Override
                public Set<String> requiredModuleIds() {
                    return Set.of("platform-admin");
                }
            };
        }

        @Override
        public <C> C requireInternalContract(Class<C> contractType) {
            if (!contractType.equals(PlatformBootstrapAdministration.class)) {
                throw new IllegalArgumentException("Unexpected contract type " + contractType.getName());
            }
            return contractType.cast(bootstrapAdministration);
        }
    }
}
