/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 */
package io.brix.platform.tenant.endpoint;

import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import io.brix.platform.tenant.internal.AcceptFirstOwnerInvitationCommand;
import io.brix.platform.tenant.internal.TenantAdministration;
import io.runtime.sdk.plugin.EndpointHandler;
import io.runtime.sdk.plugin.EndpointInvocation;

/**
 * Tenant Data Owner Runtime Entry for FIRST_OWNER invitation acceptance.
 *
 * <p>The runtime checks the request against
 * {@code brix://schemas/platform-tenant/accept-first-owner-invitation-request/1.0.0} before the caller, and the answer
 * against {@code brix://schemas/platform-tenant/first-owner-acceptance/1.0.0} (standard-link plan L7.9).</p>
 *
 * <p>The runtime takes nothing but an identity token and refuses a tenant context before the handler runs (manifest
 * policies {@code identity-token} and {@code tenantContext: forbidden}; standard-link plan D300), and hands it the
 * typed request (root BRX-RS-MANIFEST-022). The handler refuses an identity token that does not allow to accept, with
 * its own code at 403; what the runtime guarantees it only checks as invariants, whose failure is the platform's own
 * error, answered 500 {@code platform.unknown}. The tenant owner's failures pass through, answered with their
 * category's status (standard-link queue item 39, 39c, D263).</p>
 */
public final class AcceptFirstOwnerInvitationHandler
        implements EndpointHandler<AcceptFirstOwnerInvitationRequest, FirstOwnerAcceptanceDto> {

    static final String FIRST_OWNER_ACCEPT_ACTION = "first_owner_accept";

    private final Supplier<TenantAdministration> tenantAdministrationSupplier;

    public AcceptFirstOwnerInvitationHandler(Supplier<TenantAdministration> tenantAdministrationSupplier) {
        this.tenantAdministrationSupplier = Objects.requireNonNull(
            tenantAdministrationSupplier,
            "tenantAdministrationSupplier must not be null");
    }

    @Override
    public CompletionStage<FirstOwnerAcceptanceDto> handle(
            EndpointInvocation<AcceptFirstOwnerInvitationRequest> invocation) {
        long identityId = verifiedIdentity(invocation);
        Object body = invocation.body();
        if (!(body instanceof AcceptFirstOwnerInvitationRequest request)) {
            throw new IllegalStateException("The runtime handed the acceptance no request of its type");
        }
        return CompletableFuture.completedFuture(FirstOwnerAcceptanceDto.from(
            tenantAdministration().acceptFirstOwnerInvitation(
                new AcceptFirstOwnerInvitationCommand(request.invitationToken(), identityId))));
    }

    private TenantAdministration tenantAdministration() {
        TenantAdministration tenantAdministration = tenantAdministrationSupplier.get();
        if (tenantAdministration == null) {
            throw new IllegalStateException("The tenant administration contract gave the acceptance no provider");
        }
        return tenantAdministration;
    }

    /**
     * The identity accepting. The runtime has refused a call with a tenant context or without a verified identity
     * token, whose subject is the identity id.
     */
    private static long verifiedIdentity(EndpointInvocation<?> invocation) {
        if (invocation.scope().tenantId().isPresent()) {
            throw new IllegalStateException("The runtime handed the acceptance a tenant context, which it forbids");
        }
        String actorId = invocation.caller().principalId().orElseThrow(() -> new IllegalStateException(
            "The runtime handed the acceptance no verified actor, which it requires"));
        if (!allowedActions(invocation).contains(FIRST_OWNER_ACCEPT_ACTION)) {
            throw new PlatformTenantEndpointException(
                PlatformTenantEndpointException.Code.FIRST_OWNER_ACTOR_IDENTITY_REQUIRED);
        }
        long identityId;
        try {
            identityId = Long.parseLong(actorId);
        } catch (NumberFormatException notAnId) {
            throw new IllegalStateException("The verified subject of an identity token is not an identity id", notAnId);
        }
        if (identityId <= 0) {
            throw new IllegalStateException("The verified subject of an identity token is not an identity id");
        }
        return identityId;
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }

    /**
     * What the verified token allows, as the runtime hands it, typed: a request header is not the token's word, and the
     * handler gets none (convergence list point 45l).
     */
    private static Set<String> allowedActions(EndpointInvocation<?> invocation) {
        return invocation.allowedActions()
            .stream()
            .map(AcceptFirstOwnerInvitationHandler::normalize)
            .collect(Collectors.toUnmodifiableSet());
    }
}
