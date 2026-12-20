/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.admin.handler;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import io.brix.platform.admin.dto.PlatformLoginRequest;
import io.brix.platform.admin.dto.PlatformLoginResponse;
import io.runtime.orchestrator.operational.OperationalContext;
import io.runtime.sdk.capability.AuthFlowCapability;
import io.runtime.sdk.capability.AuthFlowCapability.AuthFlowException;
import io.runtime.sdk.capability.AuthFlowCapability.LoginCommand;
import io.runtime.sdk.plugin.EndpointInvocation;
import io.runtime.sdk.plugin.TypedEndpointHandler;

/**
 * The first step of a platform administrator's login, until identity-auth M1 slice 4 deletes it.
 *
 * <p>The runtime has checked the request against {@code platform-admin/platform-login-request} before the handler, so
 * it names a login id and a password, and checks the answer against {@code platform-admin/platform-login-response}
 * (convergence list point 45k-1). The login owner's refusals still choose their status through
 * {@link PlatformEndpointErrors} (EX-2026-002, D262). The runtime refuses a tenant context before the handler.</p>
 */
public final class PlatformLoginHandler implements TypedEndpointHandler<PlatformLoginRequest, PlatformLoginResponse> {

    private final AuthFlowCapability authFlow;

    public PlatformLoginHandler(OperationalContext context) {
        this.authFlow = context.requireInternalContract(AuthFlowCapability.class);
    }

    @Override
    public CompletionStage<PlatformLoginResponse> handle(EndpointInvocation<PlatformLoginRequest> invocation) {
        if (invocation.tenantId().isPresent()) {
            throw new IllegalStateException("The runtime handed a platform login a tenant context, which it forbids");
        }
        PlatformLoginRequest request = invocation.body();
        try {
            var result = authFlow.loginPlatformAdmin(new LoginCommand(
                    request.loginId(),
                    request.password(),
                    invocation.callerAddress().orElse(null)));
            return CompletableFuture.completedFuture(PlatformAuthLoginResponseMapper.toResponse(result));
        } catch (AuthFlowException e) {
            throw PlatformEndpointErrors.authFlow(e);
        } catch (IllegalArgumentException e) {
            throw PlatformEndpointErrors.badRequest("PLATFORM_AUTH_INVALID_REQUEST", e);
        }
    }
}
