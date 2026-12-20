/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.admin.handler;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import io.brix.platform.admin.dto.PlatformSetupTotpInitRequest;
import io.brix.platform.admin.dto.PlatformSetupTotpInitResponse;
import io.brix.platform.identity.internal.PlatformIdentityAdministration;
import io.brix.platform.identity.internal.SetupLinkRefusedException;
import io.runtime.orchestrator.operational.OperationalContext;
import io.runtime.sdk.plugin.EndpointInvocation;
import io.runtime.sdk.plugin.TypedEndpointHandler;

/**
 * Starts the enrollment of an authenticator app for a platform setup link: the platform's old setup, which the hosted
 * setup page replaces and identity-auth M1 slice 4 deletes.
 *
 * <p>The runtime has checked the request against {@code platform-admin/platform-setup-totp-init-request} before the
 * handler, so it names the link's token, and checks the answer against
 * {@code platform-admin/platform-setup-totp-init-response} (convergence list point 45k-1). A link that is wrong, run
 * out or used up is {@code platform-admin.setup_link_invalid}, 400 (D289). The runtime refuses a tenant context before
 * the handler.</p>
 */
public final class InitPlatformSetupTotpHandler
        implements TypedEndpointHandler<PlatformSetupTotpInitRequest, PlatformSetupTotpInitResponse> {

    private final PlatformIdentityAdministration identityAdministration;

    public InitPlatformSetupTotpHandler(OperationalContext context) {
        this.identityAdministration = context.requireInternalContract(PlatformIdentityAdministration.class);
    }

    @Override
    public CompletionStage<PlatformSetupTotpInitResponse> handle(
            EndpointInvocation<PlatformSetupTotpInitRequest> invocation) {
        if (invocation.tenantId().isPresent()) {
            throw new IllegalStateException("The runtime handed a setup entry a tenant context, which it forbids");
        }
        try {
            var challenge = identityAdministration.initTotp(invocation.body().setupToken());
            return CompletableFuture.completedFuture(
                    new PlatformSetupTotpInitResponse(challenge.challengeId(), challenge.otpauthUri()));
        } catch (SetupLinkRefusedException refused) {
            throw new PlatformAdminEndpointException(PlatformAdminEndpointException.Code.SETUP_LINK_INVALID, refused);
        }
    }
}
