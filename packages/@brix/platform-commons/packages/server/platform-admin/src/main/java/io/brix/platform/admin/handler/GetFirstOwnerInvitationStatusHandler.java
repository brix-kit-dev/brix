/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.admin.handler;

import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import io.brix.platform.admin.handler.PlatformOperationAudit.Target;
import io.brix.platform.audit.api.PlatformAuditActions;
import io.brix.platform.tenant.internal.FirstOwnerInvitationLookup;
import io.brix.platform.tenant.internal.FirstOwnerInvitationView;
import io.brix.platform.tenant.internal.TenantAdministration;
import io.runtime.orchestrator.operational.OperationalContext;
import io.runtime.sdk.plugin.EndpointHandler;
import io.runtime.sdk.plugin.EndpointInvocation;

/**
 * Operational handler that reads the current FIRST_OWNER invitation status.
 *
 * <p>The handler only calls the tenant Data Owner internal contract through the
 * restricted operational context. It never reads tenant repositories or token
 * material.</p>
 *
 * <p>Its request is the path's tenant, which the runtime has checked against the request schema before the handler
 * runs, as on the other invitation endpoints: a tenant id that is no positive integer is answered 400
 * {@code endpoint.invalid_request}. A tenant without an invitation is answered with {@code null}, which the response
 * schema allows (standard-link queue item 39, 39h, D270).</p>
 *
 * <p>The look is recorded before the answer, which names an address, is given away (multi-tenant T-3).</p>
 *
 * @author Brix Platform Team
 * @since 3.2.0
 */
public final class GetFirstOwnerInvitationStatusHandler
        implements EndpointHandler<CurrentFirstOwnerInvitationRequest, FirstOwnerInvitationDto> {

    private final TenantAdministration tenantAdministration;
    private final PlatformOperationAudit audit;

    public GetFirstOwnerInvitationStatusHandler(OperationalContext context) {
        this.tenantAdministration = context.requireInternalContract(TenantAdministration.class);
        this.audit = new PlatformOperationAudit(context);
    }

    @Override
    public CompletionStage<FirstOwnerInvitationDto> handle(
            EndpointInvocation<CurrentFirstOwnerInvitationRequest> invocation) {
        Long actorId = PlatformOperationalInvocationSupport.requirePlatformActorId(invocation);
        Long tenantId = invocation.body().tenantId();
        Optional<FirstOwnerInvitationView> invitation = audit.look(invocation, actorId,
            PlatformAuditActions.FIRST_OWNER_INVITATION_VIEWED, PlatformOperationAudit.REASON,
            new Target("INVITATION", null, tenantId),
            seen -> new Target("INVITATION", seen.map(FirstOwnerInvitationView::id).orElse(null), tenantId),
            () -> tenantAdministration.latestFirstOwnerInvitation(new FirstOwnerInvitationLookup(tenantId)));
        return CompletableFuture.completedFuture(invitation.map(FirstOwnerInvitationDto::from).orElse(null));
    }
}
