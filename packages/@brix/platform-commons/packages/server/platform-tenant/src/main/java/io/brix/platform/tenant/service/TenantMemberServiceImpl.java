/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.tenant.service;

import java.util.Map;
import java.util.Objects;

import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

import io.brix.platform.tenant.entity.TenantMember;
import io.brix.platform.tenant.repository.TenantMemberRepository;
import io.runtime.sdk.capability.FirstOwnerInviteeIdentitySetupCapability;
import io.runtime.sdk.capability.registry.Capability;
import io.runtime.sdk.page.Page;
import io.runtime.sdk.page.PageRequest;
import io.runtime.sdk.plugin.AccessScope;

/** The members of a tenant, read from the tenant owner's tables, with the addresses that the identity owner keeps. */
@Capability(
    type = TenantMemberService.class,
    name = "platform-tenant-members",
    description = "The members of a tenant, for platform-tenant's own endpoints"
)
public class TenantMemberServiceImpl implements TenantMemberService {

    private final TenantMemberRepository members;
    private final FirstOwnerInviteeIdentitySetupCapability identities;

    public TenantMemberServiceImpl(
            TenantMemberRepository members,
            FirstOwnerInviteeIdentitySetupCapability identities) {
        this.members = Objects.requireNonNull(members, "members must not be null");
        this.identities = Objects.requireNonNull(identities, "identities must not be null");
    }

    @Override
    public Page<TenantMemberView> list(long tenantId, AccessScope scope, long caller, PageRequest page) {
        // The ids grow with time. Spring Data counts its pages from 0.
        Pageable asked =
            org.springframework.data.domain.PageRequest.of(page.page() - 1, page.size(), Sort.by("id"));
        org.springframework.data.domain.Page<TenantMember> found = scope == AccessScope.TENANT
            ? members.findByTenantId(tenantId, asked)
            : members.findByTenantIdAndId(tenantId, caller, asked);
        Map<Long, String> emails = identities.findIdentityEmails(found.map(TenantMember::getIdentityId).getContent());
        return Page.of(page, found.map(member -> new TenantMemberView(member.getId(),
            emails.get(member.getIdentityId()), member.getMemberType(), member.getStatus(), member.getJoinedAt()))
            .getContent(), found.getTotalElements());
    }
}
