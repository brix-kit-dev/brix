/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.admin.handler;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import io.brix.platform.admin.dto.ResetPlatformAdminRequest;
import io.brix.platform.audit.api.PlatformAuditActions;
import io.brix.platform.identity.internal.PlatformIdentityAdministration;
import io.brix.platform.identity.internal.ResetPlatformAdminCommand;
import io.runtime.orchestrator.operational.OperationalContext;
import io.runtime.sdk.plugin.EndpointHandler;
import io.runtime.sdk.plugin.EndpointInvocation;

/**
 * Handler for letting another platform administrator set up again (super-admin §8.2, identity-auth
 * {@code BRX-IA-RECOVERY-001}).
 *
 * <p>The identity owner takes what they sign in with, mails them the link to a new setup, and records who asked for it,
 * why and how they made sure of the person, all in one transaction. A refusal is recorded here.</p>
 *
 * <p>The caller names a key, and the runtime keeps the record with the owner's write: a repeated call gets the first
 * answer and sends no second mail (root BRX-RS-MANIFEST-018; idempotency design §5.6).</p>
 *
 * @since 3.4.0
 */
public final class ResetPlatformAdminHandler implements EndpointHandler<ResetPlatformAdminRequest, Void> {

    private final PlatformIdentityAdministration identityAdministration;
    private final PlatformOperationAudit audit;

    public ResetPlatformAdminHandler(OperationalContext context) {
        this.identityAdministration = context.requireInternalContract(PlatformIdentityAdministration.class);
        this.audit = new PlatformOperationAudit(context);
    }

    @Override
    public CompletionStage<Void> handle(EndpointInvocation<ResetPlatformAdminRequest> invocation) {
        Long actorId = PlatformOperationalInvocationSupport.requirePlatformActorId(invocation);
        ResetPlatformAdminRequest request = invocation.body();
        audit.runRecordedByItsOwner(invocation, actorId, PlatformAuditActions.SUPER_ADMIN_PASSWORD_RESET,
            PlatformOperationAudit.Target.administrator(request.id()),
            () -> identityAdministration.resetAdministrator(new ResetPlatformAdminCommand(actorId, request.id(),
                request.reason().strip(), request.confirmation().strip())));
        return CompletableFuture.completedFuture(null);
    }
}
