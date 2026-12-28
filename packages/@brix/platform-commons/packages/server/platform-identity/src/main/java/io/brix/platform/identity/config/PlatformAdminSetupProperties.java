/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.identity.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Where platform administrators set themselves up (identity-auth {@code BRX-IA-RECOVERY-001}).
 *
 * @param setupBaseUrl address of the hosted setup page, that is the issuer and {@code /auth/platform/setup}. The links
 *                     in the mails lead there; without it none is sent
 * @since 3.4.0
 */
@ConfigurationProperties(prefix = "brix.identity.platform-admin-setup")
public record PlatformAdminSetupProperties(String setupBaseUrl) {
}
