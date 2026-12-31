/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.admin.dto;

/**
 * Request for letting another platform administrator set up again.
 *
 * @param id their platform grant, from the path
 * @param reason why
 * @param confirmation how the one who asks made sure, by another way than the registered mailbox, that this is what the
 *        other one wants and that the mailbox is still theirs
 * @since 3.4.0
 */
public record ResetPlatformAdminRequest(
        Long id,
        String reason,
        String confirmation
) {}
