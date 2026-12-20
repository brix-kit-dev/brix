/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.admin.handler;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import io.brix.platform.admin.dto.PlatformSetupValidateResponse;
import io.brix.platform.identity.internal.PlatformIdentityAdministration;
import io.brix.platform.identity.internal.SetupLinkRefusedException;
import io.runtime.orchestrator.operational.OperationalContext;
import io.runtime.sdk.plugin.EndpointInvocation;
import io.runtime.sdk.plugin.TypedEndpointHandler;

/**
 * Tells whether a platform setup link works, without spending it: the platform's old setup, which the hosted setup page
 * replaces and identity-auth M1 slice 4 deletes.
 *
 * <p>The runtime has checked the query against {@code platform-admin/platform-setup-validate-request} before the
 * handler, so it names the link's token, and checks the answer against
 * {@code platform-admin/platform-setup-validate-response} (convergence list point 45k-1). A link that is wrong, run out
 * or used up is {@code platform-admin.setup_link_invalid}, 400, as at the start of the enrollment (D289); it used to be
 * 500. The runtime refuses a tenant context before the handler.</p>
 */
public final class ValidatePlatformSetupHandler
        implements TypedEndpointHandler<PlatformSetupValidateRequest, PlatformSetupValidateResponse> {

    private final PlatformIdentityAdministration identityAdministration;

    public ValidatePlatformSetupHandler(OperationalContext context) {
        this.identityAdministration = context.requireInternalContract(PlatformIdentityAdministration.class);
    }

    @Override
    public CompletionStage<PlatformSetupValidateResponse> handle(
            EndpointInvocation<PlatformSetupValidateRequest> invocation) {
        if (invocation.tenantId().isPresent()) {
            throw new IllegalStateException("The runtime handed a setup entry a tenant context, which it forbids");
        }
        try {
            var view = identityAdministration.validateSetupToken(invocation.body().token());
            return CompletableFuture.completedFuture(new PlatformSetupValidateResponse(
                    view.valid(),
                    view.identityId(),
                    view.email(),
                    view.username(),
                    view.purpose(),
                    view.expiresAt()));
        } catch (SetupLinkRefusedException refused) {
            throw new PlatformAdminEndpointException(PlatformAdminEndpointException.Code.SETUP_LINK_INVALID, refused);
        }
    }
}
