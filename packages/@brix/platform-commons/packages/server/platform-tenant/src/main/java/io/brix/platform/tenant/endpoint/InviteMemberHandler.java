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

/**
 * Invites somebody to the calling staff member's tenant. As at the login (identity-auth IA-7), the answer does not tell
 * whether anybody has an account with the address.
 */
public final class InviteMemberHandler implements EndpointHandler<InviteMemberRequest, MemberInvitationDto> {

    private final MemberInvitationService invitations;

    public InviteMemberHandler(MemberInvitationService invitations) {
        this.invitations = Objects.requireNonNull(invitations, "invitations must not be null");
    }

    @Override
    public CompletionStage<MemberInvitationDto> handle(EndpointInvocation<InviteMemberRequest> invocation) {
        InviteMemberRequest asked = invocation.body();
        return CompletableFuture.completedFuture(MemberInvitationDto.of(
            invitations.invite(StaffCalls.inviter(invocation), asked.email(), asked.role())));
    }
}
