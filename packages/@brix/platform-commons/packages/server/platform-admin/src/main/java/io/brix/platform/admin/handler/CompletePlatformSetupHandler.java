/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.admin.handler;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import io.brix.platform.admin.dto.PlatformSetupCompleteRequest;
import io.brix.platform.admin.dto.PlatformSetupCompleteResponse;
import io.brix.platform.identity.internal.CompletePlatformSetupCommand;
import io.brix.platform.identity.internal.PlatformIdentityAdministration;
import io.runtime.orchestrator.operational.OperationalContext;
import io.runtime.sdk.plugin.EndpointInvocation;
import io.runtime.sdk.plugin.TypedEndpointHandler;

/**
 * Completes a platform administrator's setup, the password and the authenticator app: the platform's old setup, which
 * the hosted setup page replaces and identity-auth M1 slice 4 deletes.
 *
 * <p>The runtime has checked the request against {@code platform-admin/platform-setup-complete-request} before the
 * handler, so it names the link, the enrollment, a password and a code of six digits, and checks the answer against
 * {@code platform-admin/platform-setup-complete-response} (convergence list point 45k-1). The identity owner's
 * refusals still choose their status through {@link PlatformEndpointErrors} (EX-2026-002, D262). The runtime refuses a
 * tenant context before the handler.</p>
 */
public final class CompletePlatformSetupHandler
        implements TypedEndpointHandler<PlatformSetupCompleteRequest, PlatformSetupCompleteResponse> {

    private final PlatformIdentityAdministration identityAdministration;

    public CompletePlatformSetupHandler(OperationalContext context) {
        this.identityAdministration = context.requireInternalContract(PlatformIdentityAdministration.class);
    }

    @Override
    public CompletionStage<PlatformSetupCompleteResponse> handle(
            EndpointInvocation<PlatformSetupCompleteRequest> invocation) {
        if (invocation.tenantId().isPresent()) {
            throw new IllegalStateException("The runtime handed a setup entry a tenant context, which it forbids");
        }
        PlatformSetupCompleteRequest request = invocation.body();
        try {
            var completion = identityAdministration.completeSetup(new CompletePlatformSetupCommand(
                    request.setupToken(),
                    request.challengeId(),
                    request.password(),
                    request.totpCode()));
            return CompletableFuture.completedFuture(new PlatformSetupCompleteResponse(completion.activated()));
        } catch (IllegalArgumentException e) {
            throw PlatformEndpointErrors.badRequest("PLATFORM_SETUP_INVALID_REQUEST", e);
        } catch (IllegalStateException e) {
            throw PlatformEndpointErrors.conflict("PLATFORM_SETUP_NOT_READY", e);
        }
    }
}
