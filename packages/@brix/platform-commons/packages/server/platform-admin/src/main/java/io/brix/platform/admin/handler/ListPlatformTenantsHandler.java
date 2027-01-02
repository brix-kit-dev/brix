/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.admin.handler;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.stream.Stream;

import io.brix.platform.admin.dto.PlatformPageDto;
import io.brix.platform.admin.dto.PlatformTenantDto;
import io.brix.platform.admin.handler.PlatformOperationAudit.Target;
import io.brix.platform.audit.api.PlatformAuditActions;
import io.brix.platform.tenant.internal.PlatformPageView;
import io.brix.platform.tenant.internal.PlatformTenantView;
import io.brix.platform.tenant.internal.TenantAdministration;
import io.runtime.orchestrator.operational.OperationalContext;
import io.runtime.sdk.plugin.EndpointHandler;
import io.runtime.sdk.plugin.EndpointInvocation;

/**
 * Operational handler for the tenant list endpoint.
 *
 * <p>Its request is the query, which the runtime has checked against the request schema before the handler runs: a
 * page or size that is no integer of its range, a sort or status the schema does not name, an empty or repeated
 * parameter, a search longer than 256 characters and any other parameter are answered 400
 * {@code endpoint.invalid_request}, where a page or size that was no integer and a status the owner did not know were
 * 500 {@code platform.unknown} and the rest went unnoticed. Its answer is checked against the page's schema
 * (standard-link queue item 39, 39i, D271).</p>
 *
 * <p>The look is recorded with the tenants its answer names, before the answer is given away (multi-tenant T-3).</p>
 */
public final class ListPlatformTenantsHandler
        implements EndpointHandler<PlatformTenantListRequest, PlatformPageDto<PlatformTenantDto>> {

    private final TenantAdministration tenantAdministration;
    private final PlatformOperationAudit audit;

    public ListPlatformTenantsHandler(OperationalContext context) {
        this.tenantAdministration = context.requireInternalContract(TenantAdministration.class);
        this.audit = new PlatformOperationAudit(context);
    }

    @Override
    public CompletionStage<PlatformPageDto<PlatformTenantDto>> handle(
            EndpointInvocation<PlatformTenantListRequest> invocation) {
        Long actorId = PlatformOperationalInvocationSupport.requirePlatformActorId(invocation);
        PlatformPageView<PlatformTenantView> page = audit.look(invocation, actorId, PlatformAuditActions.TENANTS_VIEWED,
            PlatformOperationAudit.REASON, Target.tenants(Stream.empty()),
            seen -> Target.tenants(seen.content().stream().map(PlatformTenantView::tenantId)),
            () -> tenantAdministration.listTenants(PlatformReadQuerySupport.pageRequest(invocation.body())));
        return CompletableFuture.completedFuture(new PlatformPageDto<>(
            page.content().stream().map(ListPlatformTenantsHandler::toDto).toList(),
            page.page(),
            page.size(),
            page.totalElements(),
            page.totalPages(),
            page.first(),
            page.last()));
    }

    private static PlatformTenantDto toDto(PlatformTenantView tenant) {
        return new PlatformTenantDto(
            tenant.tenantId(),
            tenant.code(),
            tenant.name(),
            tenant.status(),
            tenant.createdAt(),
            tenant.updatedAt(),
            tenant.quotaUsed(),
            tenant.quotaLimit(),
            tenant.licenseStatus(),
            tenant.defaultLocale(),
            tenant.defaultTimezone(),
            tenant.defaultTheme());
    }
}
