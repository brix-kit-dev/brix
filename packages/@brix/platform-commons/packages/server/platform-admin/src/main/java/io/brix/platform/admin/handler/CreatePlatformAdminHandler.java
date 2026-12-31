/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.admin.handler;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import io.brix.platform.admin.dto.CreatePlatformAdminRequest;
import io.brix.platform.admin.dto.CreatePlatformAdminResponse;
import io.brix.platform.audit.api.PlatformAuditActions;
import io.brix.platform.identity.internal.CreatePlatformAdminCommand;
import io.brix.platform.identity.internal.PlatformAdminCreationView;
import io.brix.platform.identity.internal.PlatformIdentityAdministration;
import io.runtime.orchestrator.operational.OperationalContext;
import io.runtime.sdk.plugin.EndpointHandler;
import io.runtime.sdk.plugin.EndpointInvocation;

/**
 * Handler for adding a platform administrator (super-admin §15.4).
 *
 * <p>The identity owner makes the account and mails the link to its setup; the answer says no more than that the link
 * was sent. The creation is then written to the platform audit.</p>
 *
 * <p>The caller names a key, and the runtime keeps the record with the owner's write: a repeated call gets the first
 * answer before this handler runs. A call that stopped after the owner committed runs it again, the contract gives its
 * result again, and the audit record is written then (root BRX-RS-MANIFEST-018; idempotency design §5.6).</p>
 *
 * @since 3.4.0
 */
public final class CreatePlatformAdminHandler
        implements EndpointHandler<CreatePlatformAdminRequest, CreatePlatformAdminResponse> {

    private final PlatformIdentityAdministration identityAdministration;
    private final PlatformOperationAudit audit;

    public CreatePlatformAdminHandler(OperationalContext context) {
        this.identityAdministration = context.requireInternalContract(PlatformIdentityAdministration.class);
        this.audit = new PlatformOperationAudit(context);
    }

    @Override
    public CompletionStage<CreatePlatformAdminResponse> handle(
            EndpointInvocation<CreatePlatformAdminRequest> invocation) {
        Long actorId = PlatformOperationalInvocationSupport.requirePlatformActorId(invocation);
        CreatePlatformAdminRequest request = invocation.body();
        PlatformAdminCreationView added = audit.run(invocation, actorId, PlatformAuditActions.SUPER_ADMIN_CREATED,
            PlatformOperationAudit.Target.administrator(null),
            created -> PlatformOperationAudit.Target.administrator(created.id()),
            () -> identityAdministration.createAdministrator(
                new CreatePlatformAdminCommand(actorId, request.username(), request.email(), request.notes())));
        return CompletableFuture.completedFuture(
            new CreatePlatformAdminResponse(added.id(), added.identityId(), added.setupLinkSent()));
    }
}
