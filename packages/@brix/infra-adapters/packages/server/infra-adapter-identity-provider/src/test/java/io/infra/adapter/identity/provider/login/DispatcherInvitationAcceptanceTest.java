/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.identity.provider.login;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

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

    /** The tenant Owner's codes name their module (standard-link queue item 39, 39c, D263; 39g, D269). */
    @ParameterizedTest
    @CsvSource({
        "409, platform-tenant.installation_quota_exceeded, invitation_quota",
        "409, platform-tenant.first_owner_already_exists, invitation_taken",
        "409, platform-tenant.tenant_not_pending_activation, invitation_taken",
        "409, platform-tenant.first_owner_invitation_email_mismatch, invitation_mismatch",
        "409, platform-tenant.first_owner_invitee_identity_not_eligible, invitation_not_eligible",
        "409, platform-tenant.already_member, invitation_already_member",
        "409, platform-tenant.tenant_not_in_use, invitation_tenant_closed",
        "404, platform-tenant.first_owner_invitation_invalid, invitation_invalid",
        "409, platform-tenant.first_owner_invitation_not_acceptable, invitation_invalid",
        "403, platform-tenant.first_owner_actor_identity_required, invitation_invalid"
    })
    void theOwnersRefusalsKeepTheirReasons(int status, String code, String reason) {
        assertThat(DispatcherInvitationAcceptance.reason(status, code)).isEqualTo(reason);
    }

    /** Only the tenant Owner knows that an invitation is no good. Somebody else's refusal passes, and the link still works. */
    @ParameterizedTest
    @CsvSource({
        "401, endpoint.authentication_required", "403, endpoint.token_not_accepted", "409, persistence.lock_timeout",
        "409, TENANT_NOT_PENDING_ACTIVATION", "429, endpoint.rate_limited", "400,", "500, platform.unknown",
        "503, platform-tenant.anything", "503,"
    })
    void anAnswerThatSaysNothingAboutTheInvitationDoesNotCallItInvalid(int status, String code) {
        assertThat(DispatcherInvitationAcceptance.reason(status, code)).isEqualTo("unavailable");
    }
}
