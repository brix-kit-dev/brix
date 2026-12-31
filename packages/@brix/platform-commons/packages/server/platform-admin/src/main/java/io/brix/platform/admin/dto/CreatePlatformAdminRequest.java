/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.admin.dto;

/**
 * Request for adding a platform administrator.
 *
 * @param username their name
 * @param email their mail address, which nobody's account has yet
 * @param notes what they are an administrator for, or {@code null}
 * @since 3.4.0
 */
public record CreatePlatformAdminRequest(
        String username,
        String email,
        String notes
) {}
