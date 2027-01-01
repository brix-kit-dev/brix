/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.tenant.endpoint;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import io.brix.platform.tenant.service.MemberInvitationService;
import io.runtime.sdk.plugin.EndpointHandler;
import io.runtime.sdk.plugin.EndpointInvocation;

/** Ends an invitation of the calling staff member's tenant. */
public final class RevokeMemberInvitationHandler implements EndpointHandler<MemberInvitationRequest, Void> {

    private final MemberInvitationService invitations;

    public RevokeMemberInvitationHandler(MemberInvitationService invitations) {
        this.invitations = Objects.requireNonNull(invitations, "invitations must not be null");
    }

    @Override
    public CompletionStage<Void> handle(EndpointInvocation<MemberInvitationRequest> invocation) {
        invitations.revoke(StaffCalls.inviter(invocation), invocation.body().invitationId());
        return CompletableFuture.completedFuture(null);
    }
}
