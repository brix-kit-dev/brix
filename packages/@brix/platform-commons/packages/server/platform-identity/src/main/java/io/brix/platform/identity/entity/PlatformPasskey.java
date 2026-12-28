/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 */
package io.brix.platform.identity.entity;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Objects;

import org.springframework.data.domain.Persistable;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import jakarta.persistence.UniqueConstraint;

/**
 * A passkey of a platform administrator: what the host needs to check its signature, never a secret (identity-auth
 * {@code BRX-IA-CRED-002}). Only {@link #recordUse} changes it; one that is no longer trusted is deleted.
 *
 * @since 3.4.0
 */
@Entity(name = "PlatformIdentityPlatformPasskey")
@Table(
    name = "sys_platform_passkey",
    uniqueConstraints = {
        @UniqueConstraint(name = "uk_sys_platform_passkey_credential", columnNames = "credential_id")
    },
    indexes = {
        @Index(name = "idx_sys_platform_passkey_identity", columnList = "identity_id")
    }
)
public class PlatformPasskey implements Persistable<Long> {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private Long id;

    @Column(name = "identity_id", nullable = false, updatable = false)
    private Long identityId;

    @Column(name = "credential_id", nullable = false, updatable = false, length = 1364)
    private String credentialId;

    /** As the authenticator gave it at the registration, in base64url. It holds the public key. */
    @Column(name = "attestation_object", nullable = false, updatable = false, length = Integer.MAX_VALUE)
    private String attestationObject;

    /** How the authenticator can be reached, as the browser named it, separated by commas. */
    @Column(name = "transports", nullable = false, updatable = false, length = 255)
    private String transports;

    /** The signature counter of the last login; a passkey that is synchronized between devices always sends 0. */
    @Column(name = "signature_count", nullable = false)
    private long signatureCount;

    /** Whether the authenticator may copy the passkey to other devices. */
    @Column(name = "backup_eligible", nullable = false, updatable = false)
    private boolean backupEligible;

    /** Whether it had done so at the last login. */
    @Column(name = "backed_up", nullable = false)
    private boolean backedUp;

    /** The name that the administrator tells their passkeys apart by. */
    @Column(name = "label", nullable = false, updatable = false, length = 64)
    private String label;

    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt;

    @Column(name = "last_used_at")
    private OffsetDateTime lastUsedAt;

    /** Whether the row is not in the database yet. */
    @Transient
    private boolean newRecord;

    /** For JPA. */
    protected PlatformPasskey() {
    }

    public PlatformPasskey(Long id, Long identityId, String credentialId, String attestationObject,
                           List<String> transports, long signatureCount, boolean backupEligible, boolean backedUp,
                           String label, OffsetDateTime createdAt) {
        this.id = Objects.requireNonNull(id, "id must not be null");
        this.identityId = Objects.requireNonNull(identityId, "identityId must not be null");
        this.credentialId = Objects.requireNonNull(credentialId, "credentialId must not be null");
        this.attestationObject = Objects.requireNonNull(attestationObject, "attestationObject must not be null");
        this.transports = String.join(",", transports);
        this.signatureCount = signatureCount;
        this.backupEligible = backupEligible;
        this.backedUp = backedUp;
        this.label = Objects.requireNonNull(label, "label must not be null");
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt must not be null");
        this.newRecord = true;
    }

    /**
     * Whether a signature with this counter can be the next one of this passkey. Where either counter is not 0, it has
     * to grow with every signature; one that does not may come from a copy (WebAuthn Level 3 §7.2).
     */
    public boolean canFollow(long nextSignatureCount) {
        return nextSignatureCount > signatureCount || nextSignatureCount == 0 && signatureCount == 0;
    }

    public void recordUse(long newSignatureCount, boolean nowBackedUp, OffsetDateTime usedAt) {
        this.signatureCount = newSignatureCount;
        this.backedUp = nowBackedUp;
        this.lastUsedAt = usedAt;
    }

    @PostPersist
    @PostLoad
    void markNotNew() {
        newRecord = false;
    }

    /** The id is given before the row is saved: it is inserted, never merged into a row that has the same id. */
    @Override
    @Transient
    public boolean isNew() {
        return newRecord;
    }

    @Override
    public Long getId() {
        return id;
    }

    public Long getIdentityId() {
        return identityId;
    }

    public String getCredentialId() {
        return credentialId;
    }

    public String getAttestationObject() {
        return attestationObject;
    }

    public List<String> getTransports() {
        return transports.isEmpty() ? List.of() : List.of(transports.split(","));
    }

    public long getSignatureCount() {
        return signatureCount;
    }

    public boolean isBackupEligible() {
        return backupEligible;
    }

    public boolean isBackedUp() {
        return backedUp;
    }

    public String getLabel() {
        return label;
    }

    public OffsetDateTime getCreatedAt() {
        return createdAt;
    }

    public OffsetDateTime getLastUsedAt() {
        return lastUsedAt;
    }
}
