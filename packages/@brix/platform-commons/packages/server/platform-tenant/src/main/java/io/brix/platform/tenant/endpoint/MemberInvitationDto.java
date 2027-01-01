/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.tenant.endpoint;

import java.time.OffsetDateTime;

import io.brix.platform.tenant.service.MemberInvitationView;

/**
 * An invitation that nobody has accepted yet, without its link, which is in the mail alone.
 *
 * @param invitationId the invitation's id
 * @param email the address that was invited
 * @param role what whoever accepts it becomes
 * @param status {@code PENDING}, or {@code EXPIRED} when its link works no more
 * @param createdAt when the address was invited
 * @param expiresAt until when the link works
 */
public record MemberInvitationDto(
        String invitationId,
        String email,
        String role,
        String status,
        OffsetDateTime createdAt,
        OffsetDateTime expiresAt) {

    static MemberInvitationDto of(MemberInvitationView invitation) {
        return new MemberInvitationDto(Long.toString(invitation.invitationId()), invitation.email(),
            invitation.role().name(), invitation.expired() ? "EXPIRED" : "PENDING",
            invitation.createdAt(), invitation.expiresAt());
    }
}
