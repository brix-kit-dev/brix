/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.brix.platform.identity.bootstrap;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Configuration properties for the Runtime-published first-time bootstrap flow.
 *
 * <h3>Architectural Position</h3>
 * <p>Layer 2C (platform-identity). Hosts (Layer 3) only contribute values via
 * YAML / environment variables. Bootstrap state changes happen only when the
 * identity protocol surface opens a session, when the Runtime-published
 * platform-admin endpoint creates the first administrator in it, and when an
 * administrator completes a setup, which ends the bootstrap.</p>
 *
 * <h3>Security</h3>
 * <p>No startup runner, Host initializer, or database Bootstrap user is created.
 * The short-lived setup code is used only to open a dedicated bootstrap setup
 * session after Host entry publication.</p>
 *
 * <h3>Properties</h3>
 * <ul>
 *   <li>{@code brix.platform.bootstrap.super-admin.enabled} (default {@code false})</li>
 *   <li>{@code brix.platform.bootstrap.super-admin.email} (reserved for operator context; not persisted by bootstrap)</li>
 *   <li>{@code brix.platform.bootstrap.super-admin.username} (default {@code "Super Admin"})</li>
 *   <li>{@code brix.platform.bootstrap.super-admin.setup-code} (random, of at least 32 characters: with one that is easy
 *       to guess an enabled host does not start, and without one nobody opens a session)</li>
 *   <li>{@code brix.platform.bootstrap.super-admin.setup-code-ttl-seconds} (default {@code 900}, at least
 *       {@code 60}: how long after its start the host takes the code)</li>
 * </ul>
 *
 * @author Brix Platform Team
 * @since 3.2.0
 */
@ConfigurationProperties(prefix = "brix.platform.bootstrap.super-admin")
public class SuperAdminBootstrapProperties {

    /** Whether the Runtime-published bootstrap setup flow is active. */
    private boolean enabled = false;

    /** Globally unique email used as the bootstrap identity login. */
    private String email;

    /** Display name applied to the bootstrap identity. */
    private String username = "Bootstrap Setup";

    /** One-time setup code used to open the dedicated bootstrap setup session. */
    private String setupCode;

    /** How long after the start of the host the setup code opens sessions, in seconds. */
    private long setupCodeTtlSeconds = 900L;

    /** Bootstrap setup JWT session TTL in seconds. */
    private long bootstrapSessionTtlSeconds = 300L;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getEmail() {
        return email;
    }

    public void setEmail(String email) {
        this.email = email;
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public String getSetupCode() {
        return setupCode;
    }

    public void setSetupCode(String setupCode) {
        this.setupCode = setupCode;
    }

    public long getSetupCodeTtlSeconds() {
        return setupCodeTtlSeconds;
    }

    public void setSetupCodeTtlSeconds(long setupCodeTtlSeconds) {
        this.setupCodeTtlSeconds = setupCodeTtlSeconds;
    }

    public long getBootstrapSessionTtlSeconds() {
        return bootstrapSessionTtlSeconds;
    }

    public void setBootstrapSessionTtlSeconds(long bootstrapSessionTtlSeconds) {
        this.bootstrapSessionTtlSeconds = bootstrapSessionTtlSeconds;
    }
}
