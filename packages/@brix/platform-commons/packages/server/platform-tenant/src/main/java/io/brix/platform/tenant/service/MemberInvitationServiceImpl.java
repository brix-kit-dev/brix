/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.tenant.service;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import org.springframework.data.domain.Sort;

import tools.jackson.databind.ObjectMapper;

import io.brix.platform.tenant.core.IdGenerator;
import io.brix.platform.tenant.entity.TenantAuditLog;
import io.brix.platform.tenant.entity.TenantInvitation;
import io.brix.platform.tenant.entity.TenantInvitation.InvitationTargetType;
import io.brix.platform.tenant.enums.InvitationInviterType;
import io.brix.platform.tenant.enums.InvitationPurpose;
import io.brix.platform.tenant.enums.InvitationStatus;
import io.brix.platform.tenant.enums.TenantMemberType;
import io.brix.platform.tenant.repository.TenantAuditLogRepository;
import io.brix.platform.tenant.repository.TenantInvitationRepository;
import io.brix.platform.tenant.repository.TenantMemberRepository;
import io.brix.platform.tenant.repository.TenantRepository;
import io.brix.platform.tenant.service.TenantMemberException.Code;
import io.runtime.sdk.capability.FirstOwnerInviteeIdentitySetupCapability;
import io.runtime.sdk.capability.FirstOwnerInviteeIdentitySetupCapability.IdentitySetupException;
import io.runtime.sdk.capability.NotificationCapability;
import io.runtime.sdk.capability.PersistenceCapabilityException;
import io.runtime.sdk.capability.registry.Capability;
import io.runtime.sdk.page.Page;
import io.runtime.sdk.page.PageRequest;
import io.runtime.sdk.plugin.AccessScope;

/**
 * The invitations that a tenant's own staff sends, in the tenant owner's tables.
 *
 * <p>Each change locks the invitation it is about and not the tenant: while it waits for a slow mail server, only
 * changes of the same invitation or the same address wait for it. When two people invite an address at the same moment,
 * the database takes one of the two invitations, since an address has one open invitation in a tenant; the other is
 * refused before its mail goes out.</p>
 */
@Capability(
    type = MemberInvitationService.class,
    name = "platform-tenant-member-invitations",
    description = "The invitations of a tenant's own staff, for platform-tenant's own endpoints"
)
public class MemberInvitationServiceImpl implements MemberInvitationService {

    private final TenantInvitationRepository invitations;
    private final TenantMemberRepository members;
    private final TenantAuditLogRepository audits;
    private final FirstOwnerInviteeIdentitySetupCapability identities;
    private final MemberInvitationLink link;
    private final IdGenerator ids;
    private final ObjectMapper json;

    public MemberInvitationServiceImpl(
            TenantInvitationRepository invitations,
            TenantRepository tenants,
            TenantMemberRepository members,
            TenantAuditLogRepository audits,
            FirstOwnerInviteeIdentitySetupCapability identities,
            Optional<NotificationCapability> notifications,
            String inviteBaseUrl,
            IdGenerator ids,
            ObjectMapper json) {
        this.invitations = Objects.requireNonNull(invitations, "invitations must not be null");
        this.members = Objects.requireNonNull(members, "members must not be null");
        this.audits = Objects.requireNonNull(audits, "audits must not be null");
        this.identities = Objects.requireNonNull(identities, "identities must not be null");
        this.link = new MemberInvitationLink(tenants, notifications, inviteBaseUrl);
        this.ids = Objects.requireNonNull(ids, "ids must not be null");
        this.json = Objects.requireNonNull(json, "json must not be null");
    }

    @Override
    public Page<MemberInvitationView> open(long tenantId, AccessScope scope, PageRequest page) {
        if (scope != AccessScope.TENANT) {
            return Page.of(page, List.of(), 0);
        }
        OffsetDateTime now = OffsetDateTime.now();
        // The ids grow with time. Spring Data counts its pages from 0.
        var found = invitations.findByTenantIdAndInvitationPurposeAndStatus(tenantId, InvitationPurpose.TENANT_MEMBER,
            InvitationStatus.PENDING, org.springframework.data.domain.PageRequest.of(page.page() - 1, page.size(),
                Sort.by("id").descending()));
        return Page.of(page, found.map(invitation -> view(invitation, now)).getContent(), found.getTotalElements());
    }

    @Override
    public MemberInvitationView invite(StaffCaller caller, String email, TenantMemberType role) {
        requireMayGive(caller, role);
        String address = email.trim().toLowerCase(Locale.ROOT);
        OffsetDateTime now = OffsetDateTime.now();
        Optional<TenantInvitation> earlier =
            invitations.findPendingMemberInvitationForUpdate(caller.tenantId(), address);
        if (earlier.isPresent()) {
            if (earlier.get().isPendingNow(now)) {
                throw new TenantMemberException(Code.MEMBER_INVITATION_EXISTS);
            }
            // The new invitation ends the one whose link has run out.
            requireMayGive(caller, earlier.get().getTargetRole());
        }
        if (identities.findIdentityId(address)
                .flatMap(identity -> members.findByTenantIdAndIdentityId(caller.tenantId(), identity)).isPresent()) {
            throw new TenantMemberException(Code.ALREADY_MEMBER);
        }
        earlier.ifPresent(expired -> {
            expired.setStatus(InvitationStatus.EXPIRED);
            invitations.saveAndFlush(expired);
        });
        TenantInvitation invitation = new TenantInvitation();
        invitation.setId(ids.nextId());
        invitation.setTenantId(caller.tenantId());
        invitation.setTargetType(InvitationTargetType.MEMBER);
        invitation.setTargetRole(role);
        invitation.setInvitationPurpose(InvitationPurpose.TENANT_MEMBER);
        invitation.setInviterType(InvitationInviterType.TENANT_MEMBER);
        invitation.setInvitedByMemberId(caller.memberId());
        invitation.setInviteeEmail(address);
        InvitationMail.Token token = link.renew(invitation, now);
        invitation = saveNew(invitation);
        audit(caller, "MEMBER_INVITED", invitation);
        send(invitation, token);
        return view(invitation, now);
    }

    @Override
    public MemberInvitationView resend(StaffCaller caller, long invitationId) {
        TenantInvitation invitation = lockPending(caller, invitationId);
        OffsetDateTime now = OffsetDateTime.now();
        InvitationMail.Token token = link.renew(invitation, now);
        invitation = invitations.saveAndFlush(invitation);
        audit(caller, "MEMBER_INVITATION_RESENT", invitation);
        send(invitation, token);
        return view(invitation, now);
    }

    @Override
    public void revoke(StaffCaller caller, long invitationId) {
        TenantInvitation invitation = lockPending(caller, invitationId);
        invitation.revoke(OffsetDateTime.now());
        invitations.save(invitation);
        audit(caller, "MEMBER_INVITATION_REVOKED", invitation);
    }

    /** The invitation, locked as whoever held it before has left it: the caller may touch it, and it is still open. */
    private TenantInvitation lockPending(StaffCaller caller, long invitationId) {
        TenantInvitation invitation = invitations.findMemberInvitationForUpdate(caller.tenantId(), invitationId)
            .orElseThrow(() -> new TenantMemberException(Code.MEMBER_INVITATION_NOT_FOUND));
        requireMayGive(caller, invitation.getTargetRole());
        if (invitation.getStatus() != InvitationStatus.PENDING) {
            throw new TenantMemberException(Code.MEMBER_INVITATION_NOT_PENDING);
        }
        return invitation;
    }

    private static void requireMayGive(StaffCaller caller, TenantMemberType role) {
        if (role == TenantMemberType.OWNER && !caller.mayAppointOwners()) {
            throw new TenantMemberException(Code.OWNER_ONLY);
        }
    }

    /** Somebody else may have invited the address since it was looked up: the database takes one of the two. */
    private TenantInvitation saveNew(TenantInvitation invitation) {
        try {
            return invitations.saveAndFlush(invitation);
        } catch (PersistenceCapabilityException failed) {
            if (failed.code() == PersistenceCapabilityException.Code.UNIQUE_CONSTRAINT_VIOLATION) {
                throw new TenantMemberException(Code.MEMBER_INVITATION_EXISTS, failed);
            }
            throw failed;
        }
    }

    /**
     * Sends the link, as the last step. Whoever cannot sign in yet gets the identity owner's link for that instead, and
     * this invitation's once they have set that up ({@link InviteeService}): the identity owner commits that link on its
     * own, so that it can go out for an invitation which then does not commit.
     */
    private void send(TenantInvitation invitation, InvitationMail.Token token) {
        if (!sendsSetup(invitation)) {
            link.send(invitation, token);
        }
    }

    private boolean sendsSetup(TenantInvitation invitation) {
        try {
            return identities.sendMemberSetupIfRequired(invitation.getTenantId(), link.tenantNameOf(invitation),
                invitation.getInviteeEmail());
        } catch (IdentitySetupException refused) {
            return switch (refused.code()) {
                // They cannot join, and learn so when they open the link. Whoever invites them is not told: it would
                // tell them of an account.
                case INVITEE_ACCOUNT_CLOSED, INVITEE_ADMINISTERS_PLATFORM -> false;
                default -> throw IdentitySetupErrors.asTheTenants(refused);
            };
        }
    }

    /** Multi-tenant §10.1: in the same transaction, and the address stays out of it. */
    private void audit(StaffCaller caller, String action, TenantInvitation invitation) {
        TenantAuditLog record = new TenantAuditLog();
        record.setId(ids.nextId());
        record.setTenantId(caller.tenantId());
        record.setActorRefId(caller.memberId());
        record.setAction(action);
        record.setResourceType("TENANT_INVITATION");
        record.setResourceId(Long.toString(invitation.getId()));
        record.setContext(json.writeValueAsString(Map.of("role", invitation.getTargetRole())));
        audits.saveAndFlush(record);
    }

    private static MemberInvitationView view(TenantInvitation invitation, OffsetDateTime now) {
        return new MemberInvitationView(invitation.getId(), invitation.getInviteeEmail(), invitation.getTargetRole(),
            !invitation.isPendingNow(now), invitation.getCreatedAt(), invitation.getExpiresAt());
    }
}
