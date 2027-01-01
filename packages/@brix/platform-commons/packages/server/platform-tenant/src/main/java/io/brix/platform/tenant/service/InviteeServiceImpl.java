/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.tenant.service;

import java.time.OffsetDateTime;
import java.util.Objects;
import java.util.Optional;

import tools.jackson.databind.ObjectMapper;

import io.brix.platform.tenant.core.IdGenerator;
import io.brix.platform.tenant.entity.Tenant;
import io.brix.platform.tenant.entity.TenantInvitation;
import io.brix.platform.tenant.internal.TenantAdministrationException;
import io.brix.platform.tenant.internal.TenantAdministrationException.Code;
import io.brix.platform.tenant.repository.BizUserProfileRepository;
import io.brix.platform.tenant.repository.TenantAuditLogRepository;
import io.brix.platform.tenant.repository.TenantInvitationRepository;
import io.brix.platform.tenant.repository.TenantMemberRepository;
import io.brix.platform.tenant.repository.TenantRepository;
import io.brix.platform.tenant.security.SecretHashing;
import io.runtime.sdk.capability.FirstOwnerInviteeIdentitySetupCapability;
import io.runtime.sdk.capability.NotificationCapability;
import io.runtime.sdk.capability.registry.Capability;

/**
 * The invitees' steps, in the tenant owner's tables. Every invitation that a step needs is locked before any tenant, as
 * in {@link FirstOwnerInvitationService}.
 */
@Capability(
    type = InviteeService.class,
    name = "platform-tenant-invitees",
    description = "What the steps of an invitee set off, for platform-tenant's own handlers"
)
public class InviteeServiceImpl implements InviteeService {

    private final TenantInvitationRepository invitations;
    private final TenantRepository tenants;
    private final TenantMemberRepository members;
    private final BizUserProfileRepository profiles;
    private final FirstOwnerInviteeIdentitySetupCapability identities;
    private final FirstOwnerInvitationService firstOwners;
    private final MemberInvitationLink memberLink;
    private final MemberInvitationAudit audit;
    private final IdGenerator ids;

    public InviteeServiceImpl(
            TenantInvitationRepository invitations,
            TenantRepository tenants,
            TenantMemberRepository members,
            BizUserProfileRepository profiles,
            TenantAuditLogRepository audits,
            FirstOwnerInviteeIdentitySetupCapability identities,
            FirstOwnerInvitationService firstOwners,
            Optional<NotificationCapability> notifications,
            String inviteBaseUrl,
            IdGenerator ids,
            ObjectMapper json) {
        this.invitations = Objects.requireNonNull(invitations, "invitations must not be null");
        this.tenants = Objects.requireNonNull(tenants, "tenants must not be null");
        this.members = Objects.requireNonNull(members, "members must not be null");
        this.profiles = Objects.requireNonNull(profiles, "profiles must not be null");
        this.identities = Objects.requireNonNull(identities, "identities must not be null");
        this.firstOwners = Objects.requireNonNull(firstOwners, "firstOwners must not be null");
        this.memberLink = new MemberInvitationLink(tenants, notifications, inviteBaseUrl);
        this.audit = new MemberInvitationAudit(audits, ids, json);
        this.ids = Objects.requireNonNull(ids, "ids must not be null");
    }

    @Override
    public void sendPendingAfterSetup(long identityId) {
        String address = IdentitySetupErrors.asTheTenants(() -> identities.requireActiveIdentityEmail(identityId));
        for (TenantInvitation invitation : invitations.findPendingByInviteeEmailForUpdate(address)) {
            switch (invitation.getInvitationPurpose()) {
                case FIRST_OWNER -> firstOwners.sendAfterSetup(invitation);
                case TENANT_MEMBER -> sendToMember(invitation);
            }
        }
    }

    @Override
    public AcceptedInvitation accept(String token, long identityId) {
        TenantInvitation invitation = invitations.findByTokenHashForUpdate(SecretHashing.sha256Base64Url(token))
            .orElseThrow(() -> new TenantAdministrationException(Code.FIRST_OWNER_INVITATION_INVALID));
        OffsetDateTime now = OffsetDateTime.now();
        if (!invitation.isPendingNow(now)) {
            throw new TenantAdministrationException(Code.FIRST_OWNER_INVITATION_NOT_ACCEPTABLE);
        }
        String address = IdentitySetupErrors.asTheTenants(() -> identities.requireIdentityEmail(identityId));
        if (!FirstOwnerInvitationService.normalizeEmail(address)
                .equals(FirstOwnerInvitationService.normalizeEmail(invitation.getInviteeEmail()))) {
            throw new TenantAdministrationException(Code.FIRST_OWNER_INVITATION_EMAIL_MISMATCH);
        }
        return switch (invitation.getInvitationPurpose()) {
            case FIRST_OWNER -> firstOwners.accept(invitation, identityId, now);
            case TENANT_MEMBER -> join(invitation, identityId, now);
        };
    }

    /** §5.7: the tenant keeps its status and its slot, and nobody publishes that a first owner has accepted. */
    private AcceptedInvitation join(TenantInvitation invitation, long identityId, OffsetDateTime now) {
        // Locked, so that it does not go out of use at this moment, and that nobody joins it twice.
        Tenant tenant = tenants.findByIdForUpdate(invitation.getTenantId()).orElseThrow();
        if (!tenant.isInUse()) {
            throw new TenantMemberException(TenantMemberException.Code.TENANT_NOT_IN_USE);
        }
        if (members.findByTenantIdAndIdentityId(tenant.getId(), identityId).isPresent()) {
            throw new TenantMemberException(TenantMemberException.Code.ALREADY_MEMBER);
        }
        NewMember joined = NewMember.add(members, profiles, ids, tenant.getId(), identityId, invitation.getTargetRole());
        invitation.accept(now);
        invitations.save(invitation);
        audit.record(joined.member().getId(), "MEMBER_INVITATION_ACCEPTED", invitation);
        return new AcceptedInvitation(tenant.getId(), joined.member().getId(), joined.profile().getId(),
            tenant.getStatus());
    }

    private void sendToMember(TenantInvitation invitation) {
        OffsetDateTime now = OffsetDateTime.now();
        if (invitation.isPendingNow(now) && memberLink.tenantOf(invitation).isInUse()) {
            InvitationMail.Token token = memberLink.renew(invitation, now);
            memberLink.send(invitations.saveAndFlush(invitation), token);
        }
    }
}
