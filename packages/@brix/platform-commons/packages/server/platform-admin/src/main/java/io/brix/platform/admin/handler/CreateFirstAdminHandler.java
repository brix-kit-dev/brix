/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.admin.handler;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import io.brix.platform.admin.dto.CreateFirstAdminRequest;
import io.brix.platform.admin.dto.CreatePlatformAdminResponse;
import io.brix.platform.identity.internal.CreateFirstPlatformAdminCommand;
import io.brix.platform.identity.internal.PlatformBootstrapAdministration;
import io.runtime.orchestrator.operational.OperationalContext;
import io.runtime.sdk.plugin.EndpointInvocation;
import io.runtime.sdk.plugin.TypedEndpointHandler;

/**
 * Handler for creating the first formal platform super administrator.
 *
 * <p>Its caller is the BOOTSTRAP_SETUP session the runtime verified before the handler (standard-link plan point
 * 10b-7a): the handler names that session to the identity owner, which spends it, and never sees its token.</p>
 *
 * <p>The caller names a key, and the runtime keeps the record with the owner's write, under the session: a repeated
 * call gets the first answer before this handler runs. A call that stopped after the owner committed runs it again,
 * and the contract gives its result again without writing (root BRX-RS-MANIFEST-018; idempotency design §5.6;
 * standard-link plan point 10b-7, D95).</p>
 *
 * <p>The owner's refusals are answered by category (standard-link queue item 39, 39d, D263): what it finds invalid is
 * {@code platform-admin.bootstrap_request_invalid}, 400, and a bootstrap that does not allow it now is
 * {@code platform-admin.bootstrap_not_ready}, 409. The runtime refuses a call without a verified session or with a
 * tenant context before the handler.</p>
 */
public final class CreateFirstAdminHandler
        implements TypedEndpointHandler<CreateFirstAdminRequest, CreatePlatformAdminResponse> {

    private final PlatformBootstrapAdministration bootstrapAdministration;

    public CreateFirstAdminHandler(OperationalContext context) {
        this.bootstrapAdministration = context.requireInternalContract(PlatformBootstrapAdministration.class);
    }

    @Override
    public CompletionStage<CreatePlatformAdminResponse> handle(EndpointInvocation<CreateFirstAdminRequest> invocation) {
        if (invocation.tenantId().isPresent()) {
            throw new IllegalStateException("The runtime handed a bootstrap entry a tenant context, which it forbids");
        }
        String session = invocation.actorId().orElseThrow(() -> new IllegalStateException(
                "The runtime handed the first administrator's creation no verified bootstrap session, which it "
                        + "requires"));
        CreateFirstAdminRequest request = invocation.body();
        try {
            var created = bootstrapAdministration.createFirstAdmin(new CreateFirstPlatformAdminCommand(
                    session,
                    request.username(),
                    request.email(),
                    request.notes()));
            return CompletableFuture.completedFuture(
                    new CreatePlatformAdminResponse(created.id(), created.identityId(), created.setupLinkSent()));
        } catch (IllegalArgumentException e) {
            throw new PlatformAdminEndpointException(PlatformAdminEndpointException.Code.BOOTSTRAP_REQUEST_INVALID, e);
        } catch (IllegalStateException e) {
            throw new PlatformAdminEndpointException(PlatformAdminEndpointException.Code.BOOTSTRAP_NOT_READY, e);
        }
    }
}
