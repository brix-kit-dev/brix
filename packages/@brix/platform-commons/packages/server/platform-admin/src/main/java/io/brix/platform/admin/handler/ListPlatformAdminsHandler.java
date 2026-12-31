/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.admin.handler;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import io.brix.platform.admin.dto.PlatformAdminDto;
import io.brix.platform.admin.dto.PlatformPageDto;
import io.brix.platform.identity.internal.PlatformAdminView;
import io.brix.platform.identity.internal.PlatformIdentityAdministration;
import io.brix.platform.identity.internal.PlatformPageView;
import io.runtime.orchestrator.operational.OperationalContext;
import io.runtime.sdk.plugin.EndpointHandler;
import io.runtime.sdk.plugin.EndpointInvocation;

/**
 * Operational handler for the platform administrator list endpoint.
 *
 * <p>Its request is the query, which the runtime has checked against the request schema before the handler runs: a
 * page or size that is no integer of its range, a sort or status the schema does not name, an empty or repeated
 * parameter, a search longer than 256 characters and any other parameter are answered 400
 * {@code endpoint.invalid_request}, where a page or size that was no integer and a status the owner did not know were
 * 500 {@code platform.unknown} and the rest went unnoticed. Its answer is checked against the page's schema
 * (standard-link queue item 39, 39i, D271).</p>
 */
public final class ListPlatformAdminsHandler
        implements EndpointHandler<PlatformAdminListRequest, PlatformPageDto<PlatformAdminDto>> {

    private final PlatformIdentityAdministration identityAdministration;

    public ListPlatformAdminsHandler(OperationalContext context) {
        this.identityAdministration = context.requireInternalContract(PlatformIdentityAdministration.class);
    }

    @Override
    public CompletionStage<PlatformPageDto<PlatformAdminDto>> handle(
            EndpointInvocation<PlatformAdminListRequest> invocation) {
        PlatformOperationalInvocationSupport.requirePlatformActorId(invocation);
        PlatformPageView<PlatformAdminView> page =
            identityAdministration.listPlatformAdmins(PlatformReadQuerySupport.identityPageRequest(invocation.body()));
        return CompletableFuture.completedFuture(new PlatformPageDto<>(
            page.content().stream().map(ListPlatformAdminsHandler::toDto).toList(),
            page.page(),
            page.size(),
            page.totalElements(),
            page.totalPages(),
            page.first(),
            page.last()));
    }

    private static PlatformAdminDto toDto(PlatformAdminView admin) {
        return new PlatformAdminDto(
            admin.adminId(),
            admin.identityId(),
            admin.username(),
            admin.email(),
            admin.role(),
            admin.status(),
            admin.mfaEnabled(),
            admin.notes(),
            admin.createdAt(),
            admin.identityStatus(),
            admin.lastLoginAt());
    }
}
