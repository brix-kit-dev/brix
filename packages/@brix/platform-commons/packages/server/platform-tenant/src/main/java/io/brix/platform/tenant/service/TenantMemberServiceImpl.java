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

import tools.jackson.databind.ObjectMapper;

import io.brix.platform.tenant.core.IdGenerator;
import io.brix.platform.tenant.entity.TenantMember;
import io.brix.platform.tenant.enums.TenantMemberType;
import io.brix.platform.tenant.repository.TenantAuditLogRepository;
import io.brix.platform.tenant.repository.TenantMemberRepository;
import io.brix.platform.tenant.service.TenantMemberException.Code;
import io.runtime.sdk.capability.FirstOwnerInviteeIdentitySetupCapability;
import io.runtime.sdk.capability.registry.Capability;
import io.runtime.sdk.page.Page;
import io.runtime.sdk.page.PageRequest;
import io.runtime.sdk.plugin.AccessScope;

/** The members of a tenant, out of the tenant owner's tables, with the addresses that the identity owner keeps. */
@Capability(
    type = TenantMemberService.class,
    name = "platform-tenant-members",
    description = "The members of a tenant, for platform-tenant's own endpoints"
)
public class TenantMemberServiceImpl implements TenantMemberService {

    private final TenantMemberRepository members;
    private final TenantStaffAudit audit;
    private final FirstOwnerInviteeIdentitySetupCapability identities;

    public TenantMemberServiceImpl(
            TenantMemberRepository members,
            TenantAuditLogRepository audits,
            FirstOwnerInviteeIdentitySetupCapability identities,
            IdGenerator ids,
            ObjectMapper json) {
        this.members = Objects.requireNonNull(members, "members must not be null");
        this.audit = new TenantStaffAudit(audits, ids, json);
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

    @Override
    public void changeRole(StaffCaller caller, long memberId, TenantMemberType role) {
        TenantMember member = members.findByIdForUpdate(caller.tenantId(), memberId)
            .orElseThrow(() -> new TenantMemberException(Code.MEMBER_NOT_FOUND));
        TenantMemberType former = member.getMemberType();
        if ((former.isOwner() || role.isOwner()) && !caller.mayAppointOwners()) {
            throw new TenantMemberException(Code.OWNER_ONLY);
        }
        if (role == former) {
            return;
        }
        member.changeRole(role);
        members.save(member);
        audit.record(caller.memberId(), "MEMBER_ROLE_CHANGED", member, Map.of("from", former, "to", role));
    }
}
