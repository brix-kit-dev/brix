/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 */
package io.brix.platform.identity.repository;

import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.Set;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import io.brix.platform.identity.entity.PlatformRecoveryCode;

/** Repository for the hashes of platform administrators' recovery codes. */
public interface PlatformRecoveryCodeRepository extends JpaRepository<PlatformRecoveryCode, Long> {

    /**
     * Whose code this is, if it was not used yet and is of the identity with this mail address. It is one question, so
     * that the answer takes as long for a wrong address as for a wrong code.
     */
    @Query("SELECT c.identityId FROM PlatformIdentityPlatformRecoveryCode c, PlatformIdentityIdentity i "
            + "WHERE i.id = c.identityId AND LOWER(i.email) = LOWER(:email) AND c.codeHash = :codeHash "
            + "AND c.usedAt IS NULL")
    Optional<Long> findOwnerOfUnused(@Param("email") String email, @Param("codeHash") String codeHash);

    /** The hashes of all of an identity's codes, used or not. */
    @Query("SELECT c.codeHash FROM PlatformIdentityPlatformRecoveryCode c WHERE c.identityId = :identityId")
    Set<String> findCodeHashes(@Param("identityId") Long identityId);

    /**
     * Uses a code up. The conditional update gives it to one of several requests that bring it at the same time.
     *
     * @return 1 when this call used it, 0 when it is not one of the identity's codes or was used before
     */
    @Modifying(flushAutomatically = true)
    @Query("UPDATE PlatformIdentityPlatformRecoveryCode c SET c.usedAt = :usedAt "
            + "WHERE c.identityId = :identityId AND c.codeHash = :codeHash AND c.usedAt IS NULL")
    int use(@Param("identityId") Long identityId, @Param("codeHash") String codeHash,
            @Param("usedAt") OffsetDateTime usedAt);

    int countByIdentityIdAndUsedAtIsNull(Long identityId);

    /** When an identity's codes were made; all of them are made at once. */
    @Query("SELECT MAX(c.createdAt) FROM PlatformIdentityPlatformRecoveryCode c WHERE c.identityId = :identityId")
    Optional<OffsetDateTime> findMadeAt(@Param("identityId") Long identityId);

    @Modifying(flushAutomatically = true)
    @Query("DELETE FROM PlatformIdentityPlatformRecoveryCode c WHERE c.identityId = :identityId")
    int deleteByIdentityId(@Param("identityId") Long identityId);
}
