/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.tenant.service;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import io.brix.platform.tenant.entity.Tenant;
import io.brix.platform.tenant.entity.TenantInvitation;
import io.brix.platform.tenant.repository.TenantRepository;
import io.runtime.sdk.capability.NotificationCapability;
import io.runtime.sdk.capability.NotificationTemplateKeys;

/** The link of a later member's invitation: how long it works, and the mail it is in. */
final class MemberInvitationLink {

    /** As long as an invitation to an organization of GitHub. */
    private static final Duration WORKS_FOR = Duration.ofDays(7);

    private final TenantRepository tenants;
    private final InvitationMail mail;

    MemberInvitationLink(TenantRepository tenants, Optional<NotificationCapability> notifications, String pageUrl) {
        this.tenants = Objects.requireNonNull(tenants, "tenants must not be null");
        this.mail = new InvitationMail(notifications, pageUrl);
    }

    /** Gives the invitation a new link, for seven days from now; the earlier one works no more. */
    InvitationMail.Token renew(TenantInvitation invitation, OffsetDateTime now) {
        InvitationMail.Token token = InvitationMail.newToken();
        invitation.setTokenHash(token.hash());
        invitation.setExpiresAt(now.plus(WORKS_FOR));
        return token;
    }

    Tenant tenantOf(TenantInvitation invitation) {
        return tenants.findById(invitation.getTenantId()).orElseThrow();
    }

    /** The tenant's name for a mail: one pasted from a table has a tab in it, and no mail takes one. */
    String tenantNameOf(TenantInvitation invitation) {
        return tenantOf(invitation).getName().replaceAll("\\p{Cc}+", " ");
    }

    /**
     * The last step: the database has taken the rest by then. What fails after the mail has gone out, a commit or the
     * next mail of the same delivery, leaves a link that does not work; the next try sends another (root
     * BRX-RS-ERROR-017).
     */
    void send(TenantInvitation invitation, InvitationMail.Token token) {
        mail.send(invitation.getTenantId(), invitation.getInviteeEmail(),
            NotificationTemplateKeys.TENANT_MEMBER_INVITATION, null, token,
            Map.of("tenantName", tenantNameOf(invitation), "days", Long.toString(WORKS_FOR.toDays())));
    }
}
