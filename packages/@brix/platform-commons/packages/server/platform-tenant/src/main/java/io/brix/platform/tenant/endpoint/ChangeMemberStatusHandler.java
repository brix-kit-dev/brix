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

/** Takes a member of the calling staff member's tenant out of use, or puts one back into use. */
public final class ChangeMemberStatusHandler implements EndpointHandler<ChangeMemberStatusRequest, Void> {

    private final TenantMemberService members;

    public ChangeMemberStatusHandler(TenantMemberService members) {
        this.members = Objects.requireNonNull(members, "members must not be null");
    }

    @Override
    public CompletionStage<Void> handle(EndpointInvocation<ChangeMemberStatusRequest> invocation) {
        ChangeMemberStatusRequest asked = invocation.body();
        members.changeStatus(StaffCalls.changer(invocation, "tenant:member:disable"), asked.memberId(), asked.status());
        return CompletableFuture.completedFuture(null);
    }
}
