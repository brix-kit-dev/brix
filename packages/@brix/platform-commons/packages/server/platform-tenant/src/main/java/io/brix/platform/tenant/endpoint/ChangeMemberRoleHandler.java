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

import io.brix.platform.tenant.service.TenantMemberService;
import io.runtime.sdk.plugin.EndpointHandler;
import io.runtime.sdk.plugin.EndpointInvocation;

/** Gives a member of the calling staff member's tenant another role. */
public final class ChangeMemberRoleHandler implements EndpointHandler<ChangeMemberRoleRequest, Void> {

    private final TenantMemberService members;

    public ChangeMemberRoleHandler(TenantMemberService members) {
        this.members = Objects.requireNonNull(members, "members must not be null");
    }

    @Override
    public CompletionStage<Void> handle(EndpointInvocation<ChangeMemberRoleRequest> invocation) {
        ChangeMemberRoleRequest asked = invocation.body();
        members.changeRole(StaffCalls.changer(invocation, "tenant:member:update-role"), asked.memberId(), asked.role());
        return CompletableFuture.completedFuture(null);
    }
}
