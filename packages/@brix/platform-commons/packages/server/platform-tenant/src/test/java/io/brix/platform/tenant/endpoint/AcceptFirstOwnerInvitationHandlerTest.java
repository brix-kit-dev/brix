/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 */
package io.brix.platform.tenant.endpoint;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import io.brix.platform.tenant.internal.AcceptFirstOwnerInvitationCommand;
import io.brix.platform.tenant.internal.FirstOwnerAcceptanceResult;
import io.brix.platform.tenant.internal.TenantAdministration;
import io.brix.platform.tenant.internal.TenantAdministrationException;
import io.runtime.sdk.error.ErrorCategory;
import io.runtime.sdk.plugin.EndpointInvocation;

class AcceptFirstOwnerInvitationHandlerTest {

    private final TenantAdministration tenantAdministration =
        org.mockito.Mockito.mock(TenantAdministration.class);
    private final AcceptFirstOwnerInvitationHandler handler =
        new AcceptFirstOwnerInvitationHandler(() -> tenantAdministration);

    @Test
    void delegatesToTenantOwnerWithVerifiedIdentityToken() {
        when(tenantAdministration.acceptFirstOwnerInvitation(any())).thenReturn(
            new FirstOwnerAcceptanceResult(42L, 500L, 600L, "ACTIVE"));

        FirstOwnerAcceptanceDto response = handler.handle(invocation(
            new AcceptFirstOwnerInvitationRequest("raw-invite-token"),
            Optional.of("900"),
            Optional.empty(),
            "actor",
            "identity",
            Set.of(AcceptFirstOwnerInvitationHandler.FIRST_OWNER_ACCEPT_ACTION))).toCompletableFuture().join();

        assertEquals(42L, response.tenantId());
        assertEquals(500L, response.memberId());
        assertEquals("ACTIVE", response.tenantStatus());
        ArgumentCaptor<AcceptFirstOwnerInvitationCommand> command =
            ArgumentCaptor.forClass(AcceptFirstOwnerInvitationCommand.class);
        verify(tenantAdministration).acceptFirstOwnerInvitation(command.capture());
        assertEquals("raw-invite-token", command.getValue().invitationToken());
        assertEquals(900L, command.getValue().identityId());
    }

    @Test
    void acceptsAnActorAccessTokenToo() {
        when(tenantAdministration.acceptFirstOwnerInvitation(any())).thenReturn(
            new FirstOwnerAcceptanceResult(42L, 500L, 600L, "ACTIVE"));

        handler.handle(invocation(new AcceptFirstOwnerInvitationRequest("raw-invite-token"), Optional.of("900"),
            Optional.empty(), "actor", "access", Set.of())).toCompletableFuture().join();

        ArgumentCaptor<AcceptFirstOwnerInvitationCommand> command =
            ArgumentCaptor.forClass(AcceptFirstOwnerInvitationCommand.class);
        verify(tenantAdministration).acceptFirstOwnerInvitation(command.capture());
        assertEquals(900L, command.getValue().identityId());
    }

    @Test
    void refusesAnyOtherTokenWithItsOwnCodeAt403() {
        // Standard-link queue item 39, 39c, D263: the one refusal the runtime leaves to the handler. The token is
        // checked before the subject is read, so a token of another kind is refused whatever its subject.
        for (List<String> token : List.of(List.of("platform-admin", "access", "900"),
                List.of("subject", "access", "900"),
                List.of("actor", "identity", "900"), List.of("actor", "refresh", "900"),
                List.of("platform-admin", "access", "admin-7"))) {
            PlatformTenantEndpointException refused = assertThrows(PlatformTenantEndpointException.class,
                () -> handler.handle(invocation(new AcceptFirstOwnerInvitationRequest("raw-invite-token"),
                    Optional.of(token.get(2)), Optional.empty(), token.get(0), token.get(1), Set.of())),
                token.toString());

            assertEquals("platform-tenant.first_owner_actor_identity_required", refused.errorCode().wireCode());
            assertEquals(ErrorCategory.DENIED, refused.errorCode().category());
        }
        verifyNoInteractions(tenantAdministration);
    }

    @Test
    void whatTheRuntimeGuaranteesIsCheckedAsAnInvariant() {
        // Standard-link queue item 39, 39c, D263: the runtime refuses each of these before the handler
        // (PlatformTenantEndpointContractTest, PlatformTenantPluginTest); a call that still gets here is the platform's
        // own error, answered 500 platform.unknown.
        AcceptFirstOwnerInvitationRequest request = new AcceptFirstOwnerInvitationRequest("raw-invite-token");
        Set<String> accept = Set.of(AcceptFirstOwnerInvitationHandler.FIRST_OWNER_ACCEPT_ACTION);
        assertThrows(IllegalStateException.class, () -> handler.handle(invocation(request, Optional.of("900"),
            Optional.of("42"), "actor", "identity", accept)), "a tenant context");
        assertThrows(IllegalStateException.class, () -> handler.handle(invocation(request, Optional.empty(),
            Optional.empty(), "actor", "identity", accept)), "no verified actor");
        for (String subject : List.of("not-an-id", "0", "-5")) {
            assertThrows(IllegalStateException.class, () -> handler.handle(invocation(request, Optional.of(subject),
                Optional.empty(), "actor", "identity", accept)), subject);
        }
        assertThrows(IllegalStateException.class, () -> handler.handle(invocation(null, Optional.of("900"),
            Optional.empty(), "actor", "identity", accept)), "no typed request");
        assertThrows(IllegalStateException.class, () -> new AcceptFirstOwnerInvitationHandler(() -> null)
            .handle(invocation(request, Optional.of("900"), Optional.empty(), "actor", "identity", accept)),
            "no provider");
        verifyNoInteractions(tenantAdministration);
    }

    @Test
    void theTenantOwnersFailurePassesThroughWithItsCode() {
        TenantAdministrationException invalid = new TenantAdministrationException(
            TenantAdministrationException.Code.FIRST_OWNER_INVITATION_INVALID);
        when(tenantAdministration.acceptFirstOwnerInvitation(any())).thenThrow(invalid);

        TenantAdministrationException failure = assertThrows(TenantAdministrationException.class,
            () -> handler.handle(invocation(new AcceptFirstOwnerInvitationRequest("raw-invite-token"),
                Optional.of("900"), Optional.empty(), "actor", "identity",
                Set.of(AcceptFirstOwnerInvitationHandler.FIRST_OWNER_ACCEPT_ACTION))));

        assertSame(invalid, failure);
        assertEquals("platform-tenant.first_owner_invitation_invalid", failure.errorCode().wireCode());
        assertEquals(ErrorCategory.NOT_FOUND, failure.errorCode().category());
    }

    private static EndpointInvocation<AcceptFirstOwnerInvitationRequest> invocation(
            AcceptFirstOwnerInvitationRequest body,
            Optional<String> actorId,
            Optional<String> tenantId,
            String tokenRole,
            String tokenType,
            Set<String> allowedActions) {
        return new EndpointInvocation<>(
            body,
            Map.of(),
            Map.of(),
            headers(tokenRole, tokenType, allowedActions),
            tenantId,
            actorId,
            Optional.of("trace-1"),
            Instant.now().plusSeconds(30));
    }

    private static Map<String, List<String>> headers(
            String tokenRole,
            String tokenType,
            Set<String> allowedActions) {
        return Map.of(
            "x-auth-token-role", List.of(tokenRole),
            "x-auth-token-type", List.of(tokenType),
            "x-auth-allowed-action", List.copyOf(allowedActions));
    }
}
