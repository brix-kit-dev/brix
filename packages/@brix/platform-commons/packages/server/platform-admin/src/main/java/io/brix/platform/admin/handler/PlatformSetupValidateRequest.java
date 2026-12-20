/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.admin.handler;

/**
 * The query of {@code GET /api/platform/auth/setup/validate}. The runtime has checked it against
 * {@code platform-admin/platform-setup-validate-request} before the handler runs (convergence list point 45k-1).
 *
 * @param token the setup link's token, which the identity owner checks without spending it
 * @author Brix Platform Team
 * @since 3.3.0
 */
public record PlatformSetupValidateRequest(String token) {
}
