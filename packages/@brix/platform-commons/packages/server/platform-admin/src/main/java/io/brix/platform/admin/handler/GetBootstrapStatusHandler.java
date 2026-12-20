/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.admin.handler;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import io.brix.platform.admin.dto.BootstrapStatusResponse;
import io.brix.platform.identity.internal.PlatformBootstrapAdministration;
import io.runtime.orchestrator.operational.OperationalContext;
import io.runtime.sdk.plugin.EndpointInvocation;
import io.runtime.sdk.plugin.TypedEndpointHandler;

/**
 * Answers whether the platform's bootstrap is open, to everybody (super-admin §6).
 *
 * <p>The runtime has checked the request against {@code platform-admin/bootstrap-status-request}, which allows no
 * parameter, and checks the answer against {@code platform-admin/bootstrap-status} (convergence list point 45k-1). It
 * refuses a tenant context before the handler.</p>
 */
public final class GetBootstrapStatusHandler implements TypedEndpointHandler<Void, BootstrapStatusResponse> {

    private final PlatformBootstrapAdministration bootstrapAdministration;

    public GetBootstrapStatusHandler(OperationalContext context) {
        this.bootstrapAdministration = context.requireInternalContract(PlatformBootstrapAdministration.class);
    }

    @Override
    public CompletionStage<BootstrapStatusResponse> handle(EndpointInvocation<Void> invocation) {
        if (invocation.tenantId().isPresent()) {
            throw new IllegalStateException("The runtime handed a bootstrap entry a tenant context, which it forbids");
        }
        var status = bootstrapAdministration.status();
        return CompletableFuture.completedFuture(
                new BootstrapStatusResponse(status.open(), status.setupCodeExpiresAt(), status.completedAt()));
    }
}
