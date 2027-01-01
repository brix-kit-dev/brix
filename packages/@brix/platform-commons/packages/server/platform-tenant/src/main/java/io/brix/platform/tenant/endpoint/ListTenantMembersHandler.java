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
import io.brix.platform.tenant.service.TenantMemberView;
import io.runtime.sdk.page.Page;
import io.runtime.sdk.page.PageRequest;
import io.runtime.sdk.plugin.AccessScope;
import io.runtime.sdk.plugin.EndpointHandler;
import io.runtime.sdk.plugin.EndpointInvocation;

/**
 * The members of the calling staff member's tenant (multi-tenant §9.8.2): all of them for an owner or an
 * administrator, and a plain member themselves alone. How far that goes comes with the runtime's decision, and the
 * query reads no more.
 *
 * <p>The runtime refuses a call without a tenant context or without {@code tenant:member:read} before the handler runs,
 * and checks the query and the answer against their schemas (root BRX-RS-MANIFEST-022).</p>
 */
public final class ListTenantMembersHandler implements EndpointHandler<TenantMemberListRequest, TenantMemberPageDto> {

    private static final String PERMISSION = "tenant:member:read";

    private final TenantMemberService members;

    public ListTenantMembersHandler(TenantMemberService members) {
        this.members = Objects.requireNonNull(members, "members must not be null");
    }

    @Override
    public CompletionStage<TenantMemberPageDto> handle(EndpointInvocation<TenantMemberListRequest> invocation) {
        long tenantId = Long.parseLong(invocation.scope().tenantId().orElseThrow());
        long caller = Long.parseLong(invocation.access().tenantRefId().orElseThrow());
        AccessScope scope = invocation.access().scopeOf(PERMISSION).orElseThrow();
        TenantMemberListRequest asked = invocation.body();
        Page<TenantMemberView> page =
            members.list(tenantId, scope, caller, PageRequest.of(asked.page(), asked.size(), null));
        return CompletableFuture.completedFuture(new TenantMemberPageDto(scope.name(),
            page.items().stream().map(member -> toDto(member, caller)).toList(),
            page.page(), page.size(), page.total()));
    }

    private static TenantMemberPageDto.Member toDto(TenantMemberView member, long caller) {
        return new TenantMemberPageDto.Member(Long.toString(member.memberId()), member.email(),
            member.memberType().name(), member.status().name(), member.joinedAt(), member.memberId() == caller);
    }
}
