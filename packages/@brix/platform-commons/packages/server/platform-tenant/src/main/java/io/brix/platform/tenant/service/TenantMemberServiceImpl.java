/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.tenant.service;

import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

import tools.jackson.databind.ObjectMapper;

import io.brix.platform.tenant.core.IdGenerator;
import io.brix.platform.tenant.entity.TenantMember;
import io.brix.platform.tenant.enums.MemberStatus;
import io.brix.platform.tenant.enums.TenantMemberType;
import io.brix.platform.tenant.repository.TenantAuditLogRepository;
import io.brix.platform.tenant.repository.TenantMemberRepository;
import io.brix.platform.tenant.repository.TenantRepository;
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

    /** A member goes back and forth between these. Whoever is not in yet, or out for good, has another one. */
    private static final Set<MemberStatus> SWITCHED = Set.of(MemberStatus.ACTIVE, MemberStatus.DISABLED);

    private final TenantRepository tenants;
    private final TenantMemberRepository members;
    private final TenantStaffAudit audit;
    private final FirstOwnerInviteeIdentitySetupCapability identities;

    public TenantMemberServiceImpl(
            TenantRepository tenants,
            TenantMemberRepository members,
            TenantAuditLogRepository audits,
            FirstOwnerInviteeIdentitySetupCapability identities,
            IdGenerator ids,
            ObjectMapper json) {
        this.tenants = Objects.requireNonNull(tenants, "tenants must not be null");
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
        TenantMember member = toChange(caller, memberId);
        if (role.isOwner() && !caller.mayAppointOwners()) {
            throw new TenantMemberException(Code.OWNER_ONLY);
        }
        TenantMemberType former = member.getMemberType();
        if (role == former) {
            return;
        }
        requireAnotherOwnerThan(member);
        member.changeRole(role);
        members.save(member);
        audit.record(caller.memberId(), "MEMBER_ROLE_CHANGED", member, Map.of("from", former, "to", role));
    }

    @Override
    public void changeStatus(StaffCaller caller, long memberId, MemberStatus status) {
        if (!SWITCHED.contains(status)) {
            throw new IllegalArgumentException("nobody becomes " + status + " here");
        }
        TenantMember member = toChange(caller, memberId);
        if (!SWITCHED.contains(member.getStatus())) {
            throw new TenantMemberException(Code.MEMBER_NOT_FOUND);
        }
        if (status == member.getStatus()) {
            return;
        }
        requireAnotherOwnerThan(member);
        member.changeStatus(status);
        members.save(member);
        audit.record(caller.memberId(), status == MemberStatus.ACTIVE ? "MEMBER_ENABLED" : "MEMBER_DISABLED", member,
            Map.of());
    }

    /**
     * The member to change, locked until the transaction ends. Only somebody who may appoint owners changes one. The
     * tenant is locked first, as by whoever joins it: one change of its members at a time (multi-tenant §5.6).
     *
     * <p>The runtime has let the caller in before, and the call may have waited while the caller was put down or out of
     * use. So who they are is looked up again: they could undo just that, or still put another owner down.</p>
     */
    private TenantMember toChange(StaffCaller caller, long memberId) {
        tenants.findByIdForUpdate(caller.tenantId()).orElseThrow();
        TenantMember member = members.findByIdForUpdate(caller.tenantId(), memberId)
            .orElseThrow(() -> new TenantMemberException(Code.MEMBER_NOT_FOUND));
        if (!members.existsByTenantIdAndIdAndMemberTypeAndStatus(
                caller.tenantId(), caller.memberId(), caller.role(), MemberStatus.ACTIVE)) {
            throw new TenantMemberException(Code.CALLER_CHANGED);
        }
        if (member.isOwner() && !caller.mayAppointOwners()) {
            throw new TenantMemberException(Code.OWNER_ONLY);
        }
        return member;
    }

    /** An owner in use is about to be none any more (T-18). The database has a trigger for it as well. */
    private void requireAnotherOwnerThan(TenantMember member) {
        if (member.isOwner() && member.getStatus() == MemberStatus.ACTIVE
                && !members.existsOtherActiveOwner(member.getTenantId(), member.getId())) {
            throw new TenantMemberException(Code.LAST_OWNER_PROTECTED);
        }
    }
}
