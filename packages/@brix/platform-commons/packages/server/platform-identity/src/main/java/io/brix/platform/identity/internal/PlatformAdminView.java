/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.identity.internal;

import java.time.OffsetDateTime;

/**
 * Owner-side read view for a platform administrator.
 *
 * @param status whether the grant counts ({@code ACTIVE}) or has been revoked
 * @param mfaEnabled whether they have a passkey, without which nobody signs in
 * @param identityStatus whether their account is open; an operator may close it and leave the grant as it is
 * @param lastLoginAt when they last signed in to the platform, or {@code null} if never
 */
public record PlatformAdminView(
        Long adminId,
        Long identityId,
        String username,
        String email,
        String role,
        String status,
        boolean mfaEnabled,
        String notes,
        OffsetDateTime createdAt,
        String identityStatus,
        OffsetDateTime lastLoginAt
) {
}
