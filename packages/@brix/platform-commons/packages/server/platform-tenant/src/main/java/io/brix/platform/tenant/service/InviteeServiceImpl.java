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

import io.brix.platform.tenant.entity.TenantInvitation;
import io.brix.platform.tenant.repository.TenantInvitationRepository;
import io.brix.platform.tenant.repository.TenantRepository;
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
    private final FirstOwnerInviteeIdentitySetupCapability identities;
    private final FirstOwnerInvitationService firstOwners;
    private final MemberInvitationLink memberLink;

    public InviteeServiceImpl(
            TenantInvitationRepository invitations,
            TenantRepository tenants,
            FirstOwnerInviteeIdentitySetupCapability identities,
            FirstOwnerInvitationService firstOwners,
            Optional<NotificationCapability> notifications,
            String inviteBaseUrl) {
        this.invitations = Objects.requireNonNull(invitations, "invitations must not be null");
        this.identities = Objects.requireNonNull(identities, "identities must not be null");
        this.firstOwners = Objects.requireNonNull(firstOwners, "firstOwners must not be null");
        this.memberLink = new MemberInvitationLink(tenants, notifications, inviteBaseUrl);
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

    private void sendToMember(TenantInvitation invitation) {
        OffsetDateTime now = OffsetDateTime.now();
        if (invitation.isPendingNow(now) && memberLink.tenantOf(invitation).getStatus().isInUse()) {
            InvitationMail.Token token = memberLink.renew(invitation, now);
            memberLink.send(invitations.saveAndFlush(invitation), token);
        }
    }
}
