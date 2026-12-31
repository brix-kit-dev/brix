/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.identity.internal;

/**
 * Owner command for adding another platform administrator.
 *
 * @param actorIdentityId identity of the administrator who adds them
 * @param username the new administrator's name
 * @param email their mail address, which nobody's account has yet; the setup link goes there and nowhere else
 * @param notes what they are an administrator for, or {@code null}
 * @since 3.4.0
 */
public record CreatePlatformAdminCommand(Long actorIdentityId, String username, String email, String notes) {

    public CreatePlatformAdminCommand {
        if (actorIdentityId == null) {
            throw new IllegalArgumentException("actorIdentityId is required");
        }
        if (username == null || username.isBlank()) {
            throw new IllegalArgumentException("username is required");
        }
        if (email == null || email.isBlank()) {
            throw new IllegalArgumentException("email is required");
        }
    }
}
