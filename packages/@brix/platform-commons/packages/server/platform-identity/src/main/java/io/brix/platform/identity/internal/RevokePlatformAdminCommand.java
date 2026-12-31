/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.identity.internal;

/**
 * Owner command for ending the platform grant of an administrator, asked for by another one.
 *
 * @param actorIdentityId identity of the administrator who asks
 * @param administratorId the platform grant that ends
 * @param reason why; it goes into the audit, so it holds no mail address and no link
 * @since 3.4.0
 */
public record RevokePlatformAdminCommand(Long actorIdentityId, Long administratorId, String reason) {

    public RevokePlatformAdminCommand {
        if (actorIdentityId == null || administratorId == null) {
            throw new IllegalArgumentException("actorIdentityId and administratorId are required");
        }
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("reason is required");
        }
    }
}
