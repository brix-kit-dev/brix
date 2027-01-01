/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.tenant.service;

import java.time.OffsetDateTime;

import io.brix.platform.tenant.enums.TenantMemberType;

/**
 * An invitation that nobody has accepted yet, as the tenant's own staff see it. Its link is in the mail alone.
 *
 * @param invitationId the invitation's id
 * @param email the address that the link was sent to
 * @param role the role that whoever accepts it gets
 * @param expired whether the link works no more; the invitation can be sent again
 * @param createdAt when the address was invited
 * @param expiresAt until when the link works
 */
public record MemberInvitationView(
        long invitationId,
        String email,
        TenantMemberType role,
        boolean expired,
        OffsetDateTime createdAt,
        OffsetDateTime expiresAt) {
}
