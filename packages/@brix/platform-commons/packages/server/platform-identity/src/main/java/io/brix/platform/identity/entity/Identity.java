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
package io.brix.platform.identity.entity;

import java.time.OffsetDateTime;
import java.util.Objects;

import io.brix.platform.identity.enums.IdentityStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

/**
 * Identity Entity representing a unique user account across the platform.
 *
 * <p>An identity is a global user account that can belong to multiple tenants
 * through tenant membership associations. This is a system-level entity
 * (no tenant_id) as identities exist at the platform level.
 *
 * <h3>Multi-Tenancy Model</h3>
 * <ul>
 *   <li>One identity = one person (globally unique email)</li>
 *   <li>Identity can join multiple tenants</li>
 *   <li>Each membership may have a different tenant role</li>
 * </ul>
 *
 * <h3>Authentication</h3>
 * <ul>
 *   <li>Email-based login (primary)</li>
 *   <li>OAuth integration (via separate table, not in MVP)</li>
 *   <li>Password stored as secure hash (bcrypt/Argon2)</li>
 * </ul>
 *
 * <h3>Columns nobody reads any more</h3>
 * <p>{@code email_verified}, {@code password_must_change}, and {@code failed_login_count} and {@code locked_until} of the
 * platform administrators' login with a password, which is gone. They stay in the table for the version before this one
 * (root {@code BRX-RS-HOST-013}).</p>
 *
 * @author Brix Platform Team
 * @since 3.1.0
 * @see IdentityStatus
 */
@Entity(name = "PlatformIdentityIdentity")
@Table(
    name = "sys_identity",
    uniqueConstraints = {
        @UniqueConstraint(name = "uk_sys_identity_email", columnNames = "email")
    },
    indexes = {
        @Index(name = "idx_sys_identity_status", columnList = "status")
    }
)
public class Identity {

    /**
     * Primary key - Snowflake-generated unique identifier.
     */
    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private Long id;

    /**
     * Display username.
     *
     * <p>Not unique - users can have the same display name.
     * Used for UI display purposes.
     */
    @Column(name = "username", nullable = false, length = 128)
    private String username;

    /**
     * Email address (unique identifier for authentication).
     *
     * <p>Used for:
     * <ul>
     *   <li>Login authentication</li>
     *   <li>Password reset</li>
     *   <li>Notifications</li>
     * </ul>
     *
     * <p>Must be globally unique across all identities.
     */
    @Column(name = "email", nullable = false, length = 256, unique = true)
    private String email;

    /**
     * Password hash using bcrypt or Argon2.
     *
     * <p>NULL for OAuth-only accounts (users who login via Google, etc.)
     *
     * <p><b>Security:</b> Never store plaintext passwords.
     * Use BCryptPasswordEncoder or similar.
     */
    @Column(name = "password_hash", length = 256)
    private String passwordHash;

    /**
     * Account status, which counts in every entry.
     *
     * @see IdentityStatus
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 32)
    private IdentityStatus status = IdentityStatus.PENDING_SETUP;

    /**
     * Token version for per-user JWT invalidation (A3 security baseline).
     *
     * <p>Incremented on every password change. The JWT {@code tv} claim must
     * match or exceed this value; otherwise the token is rejected by the
     * security filter. Starting at 1 so the default state is always valid.
     *
     * @since 3.2.1
     */
    @Column(name = "token_version", nullable = false)
    private long tokenVersion = 1L;

    /**
     * When a login at the platform console last succeeded, see {@link #recordPasskeyLogin}. Kept for security
     * monitoring; no code decides by it.
     */
    @Column(name = "last_login_at")
    private OffsetDateTime lastLoginAt;

    /**
     * IPv4 or IPv6 address of the last successful login.
     *
     * <p>Stored for audit and anomaly-detection purposes only. MUST NOT be used for
     * authorization decisions. Max 64 chars covers both IPv4 and IPv6.
     *
     * @since 3.2.0 (V015)
     */
    @Column(name = "last_login_ip", length = 64)
    private String lastLoginIp;

    /**
     * Encrypted TOTP secret of the staff login's second factor.
     *
     * <p>Stored encrypted by the auth capability. Plaintext secrets must never
     * be logged, returned, or exposed through DTOs.</p>
     *
     * @since 3.2.0
     */
    @Column(name = "mfa_secret_encrypted", length = 512)
    private String mfaSecretEncrypted;

    /** Whether TOTP MFA has been bound for this identity. */
    @Column(name = "mfa_enabled", nullable = false)
    private boolean mfaEnabled = false;

    /** Timestamp when MFA was bound. */
    @Column(name = "mfa_bound_at")
    private OffsetDateTime mfaBoundAt;

    /**
     * Last RFC 6238 time step accepted for this identity's TOTP factor. A code is
     * accepted only for a later step, so each code works at most once.
     *
     * @since 3.2.0
     */
    @Column(name = "mfa_last_used_step")
    private Long mfaLastUsedStep;

    /**
     * Record creation timestamp.
     */
    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt;

    /**
     * Last update timestamp.
     */
    @Column(name = "updated_at")
    private OffsetDateTime updatedAt;

    // ========================================================================
    // Constructors
    // ========================================================================

    /**
     * Default constructor required by JPA.
     */
    public Identity() {
    }

    /**
     * Creates a new identity with email and username.
     *
     * @param email unique email address
     * @param username display name
     */
    public Identity(String email, String username) {
        this.email = email;
        this.username = username;
        this.status = IdentityStatus.PENDING_SETUP;
    }

    // ========================================================================
    // JPA Lifecycle Callbacks
    // ========================================================================

    @PrePersist
    protected void onCreate() {
        this.createdAt = OffsetDateTime.now();
    }

    @PreUpdate
    protected void onUpdate() {
        this.updatedAt = OffsetDateTime.now();
    }

    // ========================================================================
    // Business Methods
    // ========================================================================

    /**
     * Records a platform login with a passkey, with IP tracking.
     *
     * @param ipAddress the remote IP address of the client (may be null)
     * @since 3.4.0
     */
    public void recordPasskeyLogin(String ipAddress) {
        this.lastLoginAt = OffsetDateTime.now();
        this.lastLoginIp = ipAddress;
    }

    // ========================================================================
    // Getters and Setters
    // ========================================================================

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public String getEmail() {
        return email;
    }

    public void setEmail(String email) {
        this.email = email;
    }

    public String getPasswordHash() {
        return passwordHash;
    }

    public void setPasswordHash(String passwordHash) {
        this.passwordHash = passwordHash;
    }

    public IdentityStatus getStatus() {
        return status;
    }

    public void setStatus(IdentityStatus status) {
        this.status = status;
    }

    public long getTokenVersion() {
        return tokenVersion;
    }

    public void setTokenVersion(long tokenVersion) {
        this.tokenVersion = tokenVersion;
    }

    public OffsetDateTime getLastLoginAt() {
        return lastLoginAt;
    }

    public void setLastLoginAt(OffsetDateTime lastLoginAt) {
        this.lastLoginAt = lastLoginAt;
    }

    public String getLastLoginIp() {
        return lastLoginIp;
    }

    public void setLastLoginIp(String lastLoginIp) {
        this.lastLoginIp = lastLoginIp;
    }

    public String getMfaSecretEncrypted() {
        return mfaSecretEncrypted;
    }

    public void setMfaSecretEncrypted(String mfaSecretEncrypted) {
        this.mfaSecretEncrypted = mfaSecretEncrypted;
    }

    /** Whether a second factor is bound that the staff login can ask for. */
    public boolean hasBoundTotp() {
        return mfaEnabled && mfaSecretEncrypted != null && !mfaSecretEncrypted.isBlank();
    }

    /**
     * Whether this account can have staff credentials set up (identity-auth BRX-IA-ONBOARD-002): it is open, and
     * nobody can sign in with it as staff yet. Somebody who has administered the platform with nothing but a passkey
     * has such an account, active and without a password.
     */
    public boolean needsStaffCredentials() {
        return status == IdentityStatus.PENDING_SETUP
            || status == IdentityStatus.ACTIVE && (passwordHash == null || passwordHash.isBlank() || !hasBoundTotp());
    }

    public boolean isMfaEnabled() {
        return mfaEnabled;
    }

    public void setMfaEnabled(boolean mfaEnabled) {
        this.mfaEnabled = mfaEnabled;
    }

    public OffsetDateTime getMfaBoundAt() {
        return mfaBoundAt;
    }

    public void setMfaBoundAt(OffsetDateTime mfaBoundAt) {
        this.mfaBoundAt = mfaBoundAt;
    }

    public Long getMfaLastUsedStep() {
        return mfaLastUsedStep;
    }

    public void setMfaLastUsedStep(Long mfaLastUsedStep) {
        this.mfaLastUsedStep = mfaLastUsedStep;
    }

    public OffsetDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(OffsetDateTime createdAt) {
        this.createdAt = createdAt;
    }

    public OffsetDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(OffsetDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }

    // ========================================================================
    // Object Methods
    // ========================================================================

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        Identity identity = (Identity) o;
        return Objects.equals(id, identity.id);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id);
    }

    @Override
    public String toString() {
        return "Identity{" +
               "id=" + id +
               ", email='" + email + '\'' +
               ", username='" + username + '\'' +
               ", status=" + status +
               '}';
    }
}
