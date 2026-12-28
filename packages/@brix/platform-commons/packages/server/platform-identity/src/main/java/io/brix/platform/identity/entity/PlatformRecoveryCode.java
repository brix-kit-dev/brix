/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 */
package io.brix.platform.identity.entity;

import java.time.OffsetDateTime;
import java.util.Objects;

import org.springframework.data.domain.Persistable;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import jakarta.persistence.UniqueConstraint;

/**
 * The hash of one of a platform administrator's recovery codes (identity-auth {@code BRX-IA-RECOVERY-001}). The codes
 * of one administrator are made together and replaced together; a used one stays with them until then.
 *
 * @since 3.4.0
 */
@Entity(name = "PlatformIdentityPlatformRecoveryCode")
@Table(
    name = "sys_platform_recovery_code",
    uniqueConstraints = {
        @UniqueConstraint(name = "uk_sys_platform_recovery_code", columnNames = {"identity_id", "code_hash"})
    }
)
public class PlatformRecoveryCode implements Persistable<Long> {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private Long id;

    @Column(name = "identity_id", nullable = false, updatable = false)
    private Long identityId;

    @Column(name = "code_hash", nullable = false, updatable = false, length = 43)
    private String codeHash;

    @Column(name = "used_at")
    private OffsetDateTime usedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt;

    /** Whether the row is not in the database yet. */
    @Transient
    private boolean newRecord;

    /** For JPA. */
    protected PlatformRecoveryCode() {
    }

    public PlatformRecoveryCode(Long id, Long identityId, String codeHash, OffsetDateTime createdAt) {
        this.id = Objects.requireNonNull(id, "id must not be null");
        this.identityId = Objects.requireNonNull(identityId, "identityId must not be null");
        this.codeHash = Objects.requireNonNull(codeHash, "codeHash must not be null");
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt must not be null");
        this.newRecord = true;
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

    public String getCodeHash() {
        return codeHash;
    }

    public OffsetDateTime getUsedAt() {
        return usedAt;
    }

    public OffsetDateTime getCreatedAt() {
        return createdAt;
    }
}
