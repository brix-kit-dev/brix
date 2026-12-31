/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 */
package io.brix.platform.identity.repository;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import io.brix.platform.identity.entity.PlatformPasskey;

/** Repository for the passkeys of platform administrators. */
public interface PlatformPasskeyRepository extends JpaRepository<PlatformPasskey, Long> {

    Optional<PlatformPasskey> findByCredentialId(String credentialId);

    boolean existsByCredentialId(String credentialId);

    List<PlatformPasskey> findByIdentityIdOrderById(Long identityId);

    boolean existsByIdentityIdAndCreatedAtBefore(Long identityId, OffsetDateTime time);

    /**
     * Whose passkey this is, without reading the passkey itself: whoever changes one locks its identity's row first,
     * and has to read the passkey behind that lock.
     */
    @Query("SELECT p.identityId FROM PlatformIdentityPlatformPasskey p WHERE p.credentialId = :credentialId")
    Optional<Long> findIdentityIdByCredentialId(@Param("credentialId") String credentialId);
}
