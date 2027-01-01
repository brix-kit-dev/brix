/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.tenant.service;

import java.time.Duration;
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
import io.runtime.sdk.capability.NotificationCapability;
import io.runtime.sdk.capability.NotificationTemplateKeys;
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

    /** As long as an invitation to an organization of GitHub. */
    private static final Duration LINK_WORKS_FOR = Duration.ofDays(7);

    private final TenantInvitationRepository invitations;
    private final TenantRepository tenants;
    private final TenantMemberRepository members;
    private final TenantAuditLogRepository audits;
    private final FirstOwnerInviteeIdentitySetupCapability identities;
    private final InvitationMail mail;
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
        this.tenants = Objects.requireNonNull(tenants, "tenants must not be null");
        this.members = Objects.requireNonNull(members, "members must not be null");
        this.audits = Objects.requireNonNull(audits, "audits must not be null");
        this.identities = Objects.requireNonNull(identities, "identities must not be null");
        this.mail = new InvitationMail(notifications, inviteBaseUrl);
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
        InvitationMail.Token token = InvitationMail.newToken();
        TenantInvitation invitation = new TenantInvitation();
        invitation.setId(ids.nextId());
        invitation.setTenantId(caller.tenantId());
        invitation.setTargetType(InvitationTargetType.MEMBER);
        invitation.setTargetRole(role);
        invitation.setInvitationPurpose(InvitationPurpose.TENANT_MEMBER);
        invitation.setInviterType(InvitationInviterType.TENANT_MEMBER);
        invitation.setInvitedByMemberId(caller.memberId());
        invitation.setInviteeEmail(address);
        invitation.setTokenHash(token.hash());
        invitation.setExpiresAt(now.plus(LINK_WORKS_FOR));
        invitation = saveNew(invitation);
        audit(caller, "MEMBER_INVITED", invitation);
        send(invitation, token);
        return view(invitation, now);
    }

    @Override
    public MemberInvitationView resend(StaffCaller caller, long invitationId) {
        TenantInvitation invitation = lockPending(caller, invitationId);
        OffsetDateTime now = OffsetDateTime.now();
        InvitationMail.Token token = InvitationMail.newToken();
        invitation.setTokenHash(token.hash());
        invitation.setExpiresAt(now.plus(LINK_WORKS_FOR));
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
     * The last step: the database has taken the rest by then. Only a commit that fails after the mail has gone out
     * leaves a link that does not work, and whoever tries again sends another (root BRX-RS-ERROR-017).
     */
    private void send(TenantInvitation invitation, InvitationMail.Token token) {
        // A name pasted from a table has a tab in it, and no mail takes one.
        String tenantName = tenants.findById(invitation.getTenantId()).orElseThrow().getName()
            .replaceAll("\\p{Cc}+", " ");
        mail.send(invitation.getTenantId(), invitation.getInviteeEmail(),
            NotificationTemplateKeys.TENANT_MEMBER_INVITATION, null, token,
            Map.of("tenantName", tenantName, "days", Long.toString(LINK_WORKS_FOR.toDays())));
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
