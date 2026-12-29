/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.identity.provider.login;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * What the hosted page says about the tenant Owner's answer to an acceptance (identity-auth BRX-IA-ONBOARD-002).
 */
class DispatcherInvitationAcceptanceTest {

    @Test
    void anAcceptanceThatIsStillRunningSaysNothingAgainstTheInvitation() {
        // Standard-link plan point 10b-1: a second submit while the first runs must not call the invitation invalid.
        assertThat(DispatcherInvitationAcceptance.reason(409, "endpoint.idempotency_in_progress"))
                .isEqualTo("unavailable");
    }

    @Test
    void theOwnersRefusalsKeepTheirReasons() {
        // Standard-link queue item 39, 39c, D263: the tenant Owner's codes name their module; the old capitals are
        // no longer answered and tell the page nothing more than their status. 39g (D266, D269): an exhausted
        // installation quota has a code of its own, which the page tells apart; it was 500 and said "unavailable".
        assertThat(DispatcherInvitationAcceptance.reason(409, "platform-tenant.installation_quota_exceeded"))
                .isEqualTo("invitation_quota");
        assertThat(DispatcherInvitationAcceptance.reason(409, "INSTALLATION_QUOTA_EXCEEDED"))
                .isEqualTo("invitation_invalid");
        assertThat(DispatcherInvitationAcceptance.reason(409, "QUOTA_EXCEEDED"))
                .isEqualTo("invitation_invalid");
        assertThat(DispatcherInvitationAcceptance.reason(500, "platform.unknown"))
                .isEqualTo("unavailable");
        assertThat(DispatcherInvitationAcceptance.reason(409, "platform-tenant.first_owner_already_exists"))
                .isEqualTo("invitation_taken");
        assertThat(DispatcherInvitationAcceptance.reason(409, "platform-tenant.tenant_not_pending_activation"))
                .isEqualTo("invitation_taken");
        assertThat(DispatcherInvitationAcceptance.reason(409, "platform-tenant.first_owner_invitation_email_mismatch"))
                .isEqualTo("invitation_mismatch");
        assertThat(DispatcherInvitationAcceptance.reason(409, "platform-tenant.first_owner_invitee_identity_not_eligible"))
                .isEqualTo("invitation_not_eligible");
        assertThat(DispatcherInvitationAcceptance.reason(404, "platform-tenant.first_owner_invitation_invalid"))
                .isEqualTo("invitation_invalid");
        assertThat(DispatcherInvitationAcceptance.reason(403, "platform-tenant.first_owner_actor_identity_required"))
                .isEqualTo("invitation_invalid");
        assertThat(DispatcherInvitationAcceptance.reason(409, "TENANT_NOT_PENDING_ACTIVATION"))
                .isEqualTo("invitation_invalid");
        assertThat(DispatcherInvitationAcceptance.reason(409, "FIRST_OWNER_INVITATION_EMAIL_MISMATCH"))
                .isEqualTo("invitation_invalid");
        assertThat(DispatcherInvitationAcceptance.reason(503, null)).isEqualTo("unavailable");
    }
}
