/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.identity.internal;

/**
 * Owner command for letting a platform administrator set up again, asked for by another one.
 *
 * @param actorIdentityId identity of the administrator who asks
 * @param administratorId the platform grant of the administrator who sets up again
 * @param reason why; it goes into the audit, so it holds no mail address and no link
 * @param confirmation how the one who asks made sure, by another way than the registered mailbox, that this is what the
 *        other one wants and that the mailbox is still theirs; it goes into the audit as well
 * @since 3.4.0
 */
public record ResetPlatformAdminCommand(Long actorIdentityId, Long administratorId, String reason,
                                        String confirmation) {

    public ResetPlatformAdminCommand {
        if (actorIdentityId == null || administratorId == null) {
            throw new IllegalArgumentException("actorIdentityId and administratorId are required");
        }
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("reason is required");
        }
        if (confirmation == null || confirmation.isBlank()) {
            throw new IllegalArgumentException("confirmation is required");
        }
    }
}
