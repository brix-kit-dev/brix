/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.admin.handler;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import io.brix.platform.admin.dto.InstallationQuotaDto;
import io.brix.platform.tenant.internal.InstallationQuotaView;
import io.brix.platform.tenant.internal.TenantAdministration;
import io.runtime.orchestrator.operational.OperationalContext;
import io.runtime.sdk.plugin.EndpointInvocation;
import io.runtime.sdk.plugin.TypedEndpointHandler;

/**
 * Reads the installation's tenant quota for the platform console (super-admin §6:
 * {@code GET /api/platform/license/quota}, {@code platform:tenant:read}).
 *
 * <p>The runtime has checked the request against {@code platform-admin/installation-quota-request}, which allows no
 * parameter, and checks the answer against {@code platform-admin/installation-quota} (convergence list point
 * 45k-1).</p>
 */
public final class GetInstallationQuotaHandler implements TypedEndpointHandler<Void, InstallationQuotaDto> {

    private final TenantAdministration tenantAdministration;

    public GetInstallationQuotaHandler(OperationalContext context) {
        this.tenantAdministration = context.requireInternalContract(TenantAdministration.class);
    }

    @Override
    public CompletionStage<InstallationQuotaDto> handle(EndpointInvocation<Void> invocation) {
        PlatformOperationalInvocationSupport.requirePlatformActorId(invocation);
        InstallationQuotaView quota = tenantAdministration.installationQuota();
        return CompletableFuture.completedFuture(new InstallationQuotaDto(
            quota.installationId(),
            quota.quota(),
            quota.used(),
            quota.licenseStatus(),
            quota.expiresAt(),
            quota.canCreateTenant(),
            quota.refusalReason(),
            quota.updatedAt()));
    }
}
