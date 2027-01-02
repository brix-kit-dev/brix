/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.admin.handler;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import io.brix.platform.audit.api.PlatformAuditActions;
import io.brix.platform.tenant.internal.ChangeTenantStatusCommand;
import io.brix.platform.tenant.internal.TenantAdministration;
import io.runtime.orchestrator.operational.OperationalContext;
import io.runtime.sdk.plugin.EndpointHandler;
import io.runtime.sdk.plugin.EndpointInvocation;

/**
 * Handler for taking a tenant out of use and putting it back (super-admin §6, multi-tenant §1.2).
 *
 * <p>The tenant owner does it and keeps the reason in the tenant's own audit, in one transaction. The platform's audit
 * has who did it, and which of the two it was as the reason code: it takes no free text.</p>
 *
 * @since 3.4.0
 */
public final class ChangeTenantStatusHandler implements EndpointHandler<ChangeTenantStatusRequest, Void> {

    private final TenantAdministration tenantAdministration;
    private final PlatformOperationAudit audit;

    public ChangeTenantStatusHandler(OperationalContext context) {
        this.tenantAdministration = context.requireInternalContract(TenantAdministration.class);
        this.audit = new PlatformOperationAudit(context);
    }

    @Override
    public CompletionStage<Void> handle(EndpointInvocation<ChangeTenantStatusRequest> invocation) {
        Long actorId = PlatformOperationalInvocationSupport.requirePlatformActorId(invocation);
        ChangeTenantStatusRequest request = invocation.body();
        boolean inUse = "ACTIVE".equals(request.status());
        PlatformOperationAudit.Target tenant =
            new PlatformOperationAudit.Target("TENANT", request.tenantId(), request.tenantId());
        audit.<Void>run(invocation, actorId, PlatformAuditActions.TENANT_STATUS_CHANGED,
            inUse ? "tenant-enabled" : "tenant-disabled", tenant, changed -> tenant,
            () -> {
                tenantAdministration.changeTenantStatus(
                    new ChangeTenantStatusCommand(request.tenantId(), inUse, request.reason().strip()));
                return null;
            });
        return CompletableFuture.completedFuture(null);
    }
}
