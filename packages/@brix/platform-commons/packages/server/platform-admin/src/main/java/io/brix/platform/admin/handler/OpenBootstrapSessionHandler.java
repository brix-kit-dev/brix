/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.admin.handler;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import io.brix.platform.admin.dto.BootstrapSessionRequest;
import io.brix.platform.admin.dto.BootstrapSessionResponse;
import io.brix.platform.identity.internal.BootstrapSessionCommand;
import io.brix.platform.identity.internal.PlatformBootstrapAdministration;
import io.runtime.orchestrator.operational.OperationalContext;
import io.runtime.sdk.plugin.EndpointInvocation;
import io.runtime.sdk.plugin.TypedEndpointHandler;

/**
 * Exchanges the installation's setup code for a BOOTSTRAP_SETUP session.
 *
 * <p>The runtime has checked the request against {@code platform-admin/bootstrap-session-request} before the handler,
 * so it names a code, and checks the answer against {@code platform-admin/bootstrap-session-response} (convergence
 * list point 45k-1). The bootstrap owner's refusals pass through as it raised them, and the runtime answers each code
 * with its category's status (contract 3.0.0; standard-link queue item 39, 39g, D269). The runtime refuses a tenant
 * context before the handler.</p>
 */
public final class OpenBootstrapSessionHandler
        implements TypedEndpointHandler<BootstrapSessionRequest, BootstrapSessionResponse> {

    private final PlatformBootstrapAdministration bootstrapAdministration;

    public OpenBootstrapSessionHandler(OperationalContext context) {
        this.bootstrapAdministration = context.requireInternalContract(PlatformBootstrapAdministration.class);
    }

    @Override
    public CompletionStage<BootstrapSessionResponse> handle(EndpointInvocation<BootstrapSessionRequest> invocation) {
        if (invocation.tenantId().isPresent()) {
            throw new IllegalStateException("The runtime handed a bootstrap entry a tenant context, which it forbids");
        }
        var session = bootstrapAdministration.openSession(new BootstrapSessionCommand(invocation.body().setupCode()));
        return CompletableFuture.completedFuture(
                new BootstrapSessionResponse(session.tokenType(), session.accessToken(), session.expiresIn()));
    }
}
