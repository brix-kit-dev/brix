/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.admin.handler;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

import io.brix.platform.admin.dto.BootstrapSessionRequest;
import io.brix.platform.admin.dto.CreateFirstAdminRequest;
import io.brix.platform.identity.internal.BootstrapSessionView;
import io.brix.platform.identity.internal.PlatformAdminCreationView;
import io.brix.platform.identity.internal.PlatformBootstrapAdministration;
import io.brix.platform.identity.internal.PlatformBootstrapAdministrationException;
import io.runtime.orchestrator.operational.OperationalContext;
import io.runtime.orchestrator.operational.OperationalModuleIdentity;
import io.runtime.orchestrator.operational.RuntimeOperationalView;
import io.runtime.sdk.error.ErrorCategory;
import io.runtime.sdk.plugin.EndpointInvocation;

/**
 * The two bootstrap handlers pass the bootstrap owner's refusals on as it raised them, so the runtime answers each
 * code with its category's status, and no longer guess a status from an exception's type: an
 * {@code IllegalArgumentException} or {@code IllegalStateException} is no refusal but a fault, 500 (contract 3.0.0;
 * standard-link queue item 39, 39g, D269). The session handler's one refusal of its own is a body that is no JSON
 * object; what the runtime refuses before them is an invariant (39d, D263).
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
    void openSessionReadsTheSetupCodeOfAnUntypedBody() {
        // The runtime hands this untyped handler the JSON object as it read it.
        when(bootstrapAdministration.openSession(any()))
                .thenReturn(new BootstrapSessionView("BOOTSTRAP_SETUP", "bootstrap-token", 300));

        new OpenBootstrapSessionHandler(context).handle(untyped(Map.of("setupCode", "setup-code")));

        verify(bootstrapAdministration).openSession(argThat(command -> "setup-code".equals(command.setupCode())));
    }

    @ParameterizedTest
    @MethodSource("objectsWithoutASetupCode")
    void openSessionLeavesAMissingSetupCodeToTheOwner(Map<String, Object> body) {
        // A missing or blank code is the owner's refusal of a wrong one, never a failure of the handler (39g, D269).
        when(bootstrapAdministration.openSession(any())).thenThrow(new PlatformBootstrapAdministrationException(
                PlatformBootstrapAdministrationException.Code.BOOTSTRAP_SETUP_CODE_INVALID));

        PlatformBootstrapAdministrationException ex = assertThrows(PlatformBootstrapAdministrationException.class,
                () -> new OpenBootstrapSessionHandler(context).handle(untyped(body)));

        assertEquals("platform-identity.bootstrap_setup_code_invalid", ex.getMessage());
        Object presented = body.get("setupCode");
        verify(bootstrapAdministration).openSession(argThat(command -> presented == null
                ? command.setupCode() == null
                : presented.equals(command.setupCode())));
    }

    static Stream<Map<String, Object>> objectsWithoutASetupCode() {
        Map<String, Object> nullCode = new HashMap<>();
        nullCode.put("setupCode", null);
        return Stream.of(Map.of(), nullCode, Map.of("setupCode", ""), Map.of("setupCode", "   "));
    }

    @ParameterizedTest
    @EnumSource(PlatformBootstrapAdministrationException.Code.class)
    void openSessionPassesTheOwnersRefusalOn(PlatformBootstrapAdministrationException.Code code) {
        PlatformBootstrapAdministrationException refused = new PlatformBootstrapAdministrationException(code);
        when(bootstrapAdministration.openSession(any())).thenThrow(refused);

        PlatformBootstrapAdministrationException ex = assertThrows(
                PlatformBootstrapAdministrationException.class,
                () -> new OpenBootstrapSessionHandler(context)
                        .handle(invocation(new BootstrapSessionRequest("bad-code"), Map.of(), Optional.empty())));

        assertSame(refused, ex);
    }

    @ParameterizedTest
    @MethodSource("faults")
    void openSessionGuessesNoStatusFromAnExceptionsType(RuntimeException fault) {
        when(bootstrapAdministration.openSession(any())).thenThrow(fault);

        RuntimeException ex = assertThrows(
                RuntimeException.class,
                () -> new OpenBootstrapSessionHandler(context)
                        .handle(invocation(new BootstrapSessionRequest("setup-code"), Map.of(), Optional.empty())));

        assertSame(fault, ex);
    }

    @ParameterizedTest
    @MethodSource("bodiesThatAreNoObject")
    void openSessionRefusesABodyThatIsNoJsonObject(Object body) {
        PlatformAdminEndpointException ex = assertThrows(
                PlatformAdminEndpointException.class,
                () -> new OpenBootstrapSessionHandler(context).handle(untyped(body)));

        assertEquals("platform-admin.bootstrap_request_invalid", ex.errorCode().wireCode());
        assertEquals(ErrorCategory.INVALID, ex.errorCode().category());
        assertNull(ex.getCause());
        verify(bootstrapAdministration, never()).openSession(any());
    }

    static Stream<Object> bodiesThatAreNoObject() {
        return Stream.of(List.of("setup-code"), "setup-code", 42);
    }

    @Test
    void openSessionRefusesAMissingBody() {
        PlatformAdminEndpointException ex = assertThrows(
                PlatformAdminEndpointException.class,
                () -> new OpenBootstrapSessionHandler(context).handle(untyped(null)));

        assertEquals("platform-admin.bootstrap_request_invalid", ex.errorCode().wireCode());
        verify(bootstrapAdministration, never()).openSession(any());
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

    @ParameterizedTest
    @EnumSource(PlatformBootstrapAdministrationException.Code.class)
    void createFirstAdminPassesTheOwnersRefusalOn(PlatformBootstrapAdministrationException.Code code) {
        PlatformBootstrapAdministrationException refused = new PlatformBootstrapAdministrationException(code);
        when(bootstrapAdministration.createFirstAdmin(any())).thenThrow(refused);

        PlatformBootstrapAdministrationException ex = assertThrows(
                PlatformBootstrapAdministrationException.class,
                () -> new CreateFirstAdminHandler(context).handle(invocation(
                        new CreateFirstAdminRequest("Owner", "owner@example.invalid", null),
                        Map.of(),
                        Optional.empty(),
                        Optional.of("session-jti"))));

        assertSame(refused, ex);
    }

    @ParameterizedTest
    @MethodSource("faults")
    void createFirstAdminGuessesNoStatusFromAnExceptionsType(RuntimeException fault) {
        when(bootstrapAdministration.createFirstAdmin(any())).thenThrow(fault);

        RuntimeException ex = assertThrows(
                RuntimeException.class,
                () -> new CreateFirstAdminHandler(context).handle(invocation(
                        new CreateFirstAdminRequest("Owner", "owner@example.invalid", null),
                        Map.of(),
                        Optional.empty(),
                        Optional.of("session-jti"))));

        assertSame(fault, ex);
    }

    static Stream<RuntimeException> faults() {
        return Stream.of(new IllegalArgumentException("a fault"), new IllegalStateException("a fault"));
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

    @SuppressWarnings("unchecked")
    private static EndpointInvocation<BootstrapSessionRequest> untyped(Object body) {
        return (EndpointInvocation<BootstrapSessionRequest>) (EndpointInvocation<?>) invocation(
                body, Map.of(), Optional.empty());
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
