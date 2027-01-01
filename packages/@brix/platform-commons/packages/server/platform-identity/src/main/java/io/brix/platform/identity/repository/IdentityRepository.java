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
package io.brix.platform.identity.repository;

import io.brix.platform.identity.entity.Identity;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * Repository for Identity entity operations.
 *
 * <p>Provides data access methods for the sys_identity table.
 * This is a system-level repository (no automatic tenant filtering)
 * as identities exist at the platform level.
 *
 * <h3>Security Considerations</h3>
 * <ul>
 *   <li>Email lookup is used for authentication - must be efficient</li>
 *   <li>Password hash should never be logged or returned in toString</li>
 * </ul>
 *
 * @author Brix Platform Team
 * @since 3.1.0
 * @see Identity
 */
public interface IdentityRepository extends JpaRepository<Identity, Long> {

    /**
     * Finds an identity and locks its row for the rest of the transaction: what is decided from it and written back
     * neither misses nor undoes a change that commits meanwhile. Must be the transaction's first read of the identity.
     *
     * @param id the identity ID
     * @return the identity as it is once the row is locked, or empty if not found
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT i FROM PlatformIdentityIdentity i WHERE i.id = :id")
    Optional<Identity> findByIdForUpdate(@Param("id") Long id);

    /**
     * Finds an identity by email address.
     *
     * <p>Primary method for authentication lookup.
     * Email is case-insensitive for matching.
     *
     * @param email the email address
     * @return optional containing the identity, or empty if not found
     */
    @Query("SELECT i FROM PlatformIdentityIdentity i WHERE LOWER(i.email) = LOWER(:email)")
    Optional<Identity> findByEmail(@Param("email") String email);

    /** Whose email address this is, without reading the identity; matched like {@link #findByEmail}. */
    @Query("SELECT i.id FROM PlatformIdentityIdentity i WHERE LOWER(i.email) = LOWER(:email)")
    Optional<Long> findIdByEmail(@Param("email") String email);

    /** The addresses of these identities, without reading the identities, which hold their credentials. */
    @Query("SELECT i.id AS id, i.email AS email FROM PlatformIdentityIdentity i WHERE i.id IN :ids")
    List<Address> findAddresses(@Param("ids") Collection<Long> ids);

    /** An identity's e-mail address. */
    interface Address {

        Long getId();

        String getEmail();
    }

    /**
     * Checks if an email address is already registered.
     *
     * <p>Used for registration validation.
     *
     * @param email the email to check
     * @return true if the email is already in use
     */
    @Query("SELECT CASE WHEN COUNT(i) > 0 THEN true ELSE false END "
            + "FROM PlatformIdentityIdentity i WHERE LOWER(i.email) = LOWER(:email)")
    boolean existsByEmail(@Param("email") String email);

    /**
     * Records an accepted TOTP time step when it is later than the last accepted one.
     * The conditional update makes concurrent uses of one code accept at most once.
     *
     * @param identityId identity ID
     * @param step       matched RFC 6238 time step
     * @param updatedAt  update time
     * @return 1 when the step was accepted, 0 when it was already used or is older
     * @since 3.2.0
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE PlatformIdentityIdentity i SET i.mfaLastUsedStep = :step, i.updatedAt = :updatedAt "
            + "WHERE i.id = :id AND (i.mfaLastUsedStep IS NULL OR i.mfaLastUsedStep < :step)")
    int acceptTotpStep(@Param("id") Long identityId,
                       @Param("step") long step,
                       @Param("updatedAt") OffsetDateTime updatedAt);
}
