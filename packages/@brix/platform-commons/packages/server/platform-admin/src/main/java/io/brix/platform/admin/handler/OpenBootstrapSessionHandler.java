/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.admin.handler;

import java.util.Map;

import io.brix.platform.admin.dto.BootstrapSessionRequest;
import io.brix.platform.admin.dto.BootstrapSessionResponse;
import io.brix.platform.identity.internal.BootstrapSessionCommand;
import io.brix.platform.identity.internal.PlatformBootstrapAdministration;
import io.runtime.orchestrator.operational.OperationalContext;
import io.runtime.sdk.plugin.EndpointHandler;
import io.runtime.sdk.plugin.EndpointInvocation;

/**
 * Handler for exchanging a setup code for a BOOTSTRAP_SETUP session.
 *
 * <p>The bootstrap owner's refusals pass through as it raised them, and the runtime answers each code with its
 * category's status (contract 3.0.0; standard-link queue item 39, 39g, D269). The handler has one refusal of its own:
 * a body that is not a JSON object is {@code platform-admin.bootstrap_request_invalid}, 400, as the runtime does not
 * check this untyped handler's request against its schema. The runtime refuses a tenant context before the
 * handler.</p>
 */
public final class OpenBootstrapSessionHandler
        implements EndpointHandler<EndpointInvocation<BootstrapSessionRequest>, BootstrapSessionResponse> {

    private final PlatformBootstrapAdministration bootstrapAdministration;

    public OpenBootstrapSessionHandler(OperationalContext context) {
        this.bootstrapAdministration = context.requireInternalContract(PlatformBootstrapAdministration.class);
    }

    @Override
    public BootstrapSessionResponse handle(EndpointInvocation<BootstrapSessionRequest> invocation) {
        if (invocation.tenantId().isPresent()) {
            throw new IllegalStateException("The runtime handed a bootstrap entry a tenant context, which it forbids");
        }
        var session = bootstrapAdministration.openSession(
                new BootstrapSessionCommand(request(invocation.body()).setupCode()));
        return new BootstrapSessionResponse(session.tokenType(), session.accessToken(), session.expiresIn());
    }

    private static BootstrapSessionRequest request(Object body) {
        if (body instanceof BootstrapSessionRequest typed) {
            return typed;
        }
        if (body instanceof Map<?, ?> map) {
            Object value = map.get("setupCode");
            return new BootstrapSessionRequest(value == null ? null : String.valueOf(value));
        }
        throw new PlatformAdminEndpointException(PlatformAdminEndpointException.Code.BOOTSTRAP_REQUEST_INVALID);
    }
}
