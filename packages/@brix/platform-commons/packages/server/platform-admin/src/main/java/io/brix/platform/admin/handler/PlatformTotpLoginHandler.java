/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.admin.handler;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import io.brix.platform.admin.dto.PlatformLoginResponse;
import io.brix.platform.admin.dto.PlatformTotpLoginRequest;
import io.runtime.orchestrator.operational.OperationalContext;
import io.runtime.sdk.capability.AuthFlowCapability;
import io.runtime.sdk.capability.AuthFlowCapability.AuthFlowException;
import io.runtime.sdk.capability.AuthFlowCapability.MfaVerifyCommand;
import io.runtime.sdk.plugin.EndpointInvocation;
import io.runtime.sdk.plugin.TypedEndpointHandler;

/**
 * The second step of a platform administrator's login, the code of the authenticator app, until identity-auth M1
 * slice 4 deletes it.
 *
 * <p>The runtime has checked the request against {@code platform-admin/platform-login-totp-request} before the
 * handler, so it names the first step's challenge and a code of six digits, and checks the answer against
 * {@code platform-admin/platform-login-response} (convergence list point 45k-1). The login owner's refusals still
 * choose their status through {@link PlatformEndpointErrors} (EX-2026-002, D262). The runtime refuses a tenant context
 * before the handler.</p>
 */
public final class PlatformTotpLoginHandler
        implements TypedEndpointHandler<PlatformTotpLoginRequest, PlatformLoginResponse> {

    private final AuthFlowCapability authFlow;

    public PlatformTotpLoginHandler(OperationalContext context) {
        this.authFlow = context.requireInternalContract(AuthFlowCapability.class);
    }

    @Override
    public CompletionStage<PlatformLoginResponse> handle(EndpointInvocation<PlatformTotpLoginRequest> invocation) {
        if (invocation.tenantId().isPresent()) {
            throw new IllegalStateException("The runtime handed a platform login a tenant context, which it forbids");
        }
        PlatformTotpLoginRequest request = invocation.body();
        try {
            var result = authFlow.mfaVerify(new MfaVerifyCommand(
                    request.mfaChallengeToken(),
                    request.totpCode(),
                    invocation.callerAddress().orElse(null)));
            return CompletableFuture.completedFuture(PlatformAuthLoginResponseMapper.toResponse(result));
        } catch (AuthFlowException e) {
            throw PlatformEndpointErrors.authFlow(e);
        } catch (IllegalArgumentException e) {
            throw PlatformEndpointErrors.badRequest("PLATFORM_AUTH_INVALID_REQUEST", e);
        }
    }
}
