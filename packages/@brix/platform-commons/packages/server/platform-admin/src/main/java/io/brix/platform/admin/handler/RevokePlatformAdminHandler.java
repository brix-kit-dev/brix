/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.admin.handler;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import io.brix.platform.admin.dto.RevokePlatformAdminRequest;
import io.brix.platform.audit.api.PlatformAuditActions;
import io.brix.platform.identity.internal.PlatformIdentityAdministration;
import io.brix.platform.identity.internal.RevokePlatformAdminCommand;
import io.runtime.orchestrator.operational.OperationalContext;
import io.runtime.sdk.plugin.EndpointHandler;
import io.runtime.sdk.plugin.EndpointInvocation;

/**
 * Handler for ending another administrator's access to the platform (super-admin §8.2, {@code BRX-SA-SEC-006}).
 *
 * <p>The identity owner ends the grant and records who did it and why, in one transaction. A refusal is recorded
 * here.</p>
 *
 * <p>The caller names a key, and the runtime keeps the record with the owner's write: a repeated call gets the first
 * answer, not that there is nobody to revoke any more (root BRX-RS-MANIFEST-018; idempotency design §5.6).</p>
 *
 * @since 3.4.0
 */
public final class RevokePlatformAdminHandler implements EndpointHandler<RevokePlatformAdminRequest, Void> {

    private final PlatformIdentityAdministration identityAdministration;
    private final PlatformOperationAudit audit;

    public RevokePlatformAdminHandler(OperationalContext context) {
        this.identityAdministration = context.requireInternalContract(PlatformIdentityAdministration.class);
        this.audit = new PlatformOperationAudit(context);
    }

    @Override
    public CompletionStage<Void> handle(EndpointInvocation<RevokePlatformAdminRequest> invocation) {
        Long actorId = PlatformOperationalInvocationSupport.requirePlatformActorId(invocation);
        RevokePlatformAdminRequest request = invocation.body();
        audit.runRecordedByItsOwner(invocation, actorId, PlatformAuditActions.SUPER_ADMIN_REVOKED,
            PlatformOperationAudit.Target.administrator(request.id()),
            () -> identityAdministration.revokeAdministrator(
                new RevokePlatformAdminCommand(actorId, request.id(), request.reason().strip())));
        return CompletableFuture.completedFuture(null);
    }
}
