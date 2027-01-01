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
import io.brix.platform.identity.entity.PlatformAdmin;
import io.brix.platform.identity.enums.PlatformAdminStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

/**
 * Repository for PlatformAdmin entity operations.
 *
 * <p>Provides data access methods for the sys_platform_admin table.
 * Platform admins have cross-tenant access for platform management.
 *
 * <h3>Security Note</h3>
 * <p>Access to this repository should be heavily restricted.
 * All operations should be audit logged.
 *
 * @author Brix Platform Team
 * @since 3.1.0
 * @see PlatformAdmin
 */
public interface PlatformAdminRepository extends JpaRepository<PlatformAdmin, Long> {

    /**
     * Finds a platform admin by identity ID.
     *
     * @param identityId the identity ID
     * @return optional containing the platform admin
     */
    Optional<PlatformAdmin> findByIdentityId(Long identityId);

    /**
     * Finds a platform admin and locks its row for the rest of the transaction: whoever ends the grant meanwhile waits,
     * so the caller may write what it has read.
     *
     * @param identityId the identity ID
     * @return optional containing the platform admin
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT pa FROM PlatformIdentityPlatformAdmin pa WHERE pa.identityId = :identityId")
    Optional<PlatformAdmin> findByIdentityIdForUpdate(@Param("identityId") Long identityId);

    /**
     * Whose grant this is, without reading the grant: whoever changes one locks its identity's row first and has to read
     * the grant behind that lock.
     *
     * @param id the grant
     * @return the identity ID, empty when there is no such grant
     */
    @Query("SELECT pa.identityId FROM PlatformIdentityPlatformAdmin pa WHERE pa.id = :id")
    Optional<Long> findIdentityIdById(@Param("id") Long id);

    /**
     * Lists platform admin grants by status.
     *
     * @param status grant status
     * @param pageable pagination and sort
     * @return page of matching grants
     */
    Page<PlatformAdmin> findPlatformAdminPageByStatus(PlatformAdminStatus status, Pageable pageable);

    /**
     * Lists platform admin grants by identity search.
     *
     * @param term email/username search term
     * @param pageable pagination and sort
     * @return page of matching grants
     */
    @Query("SELECT pa FROM PlatformIdentityPlatformAdmin pa JOIN PlatformIdentityIdentity i ON i.id = pa.identityId "
           + "WHERE LOWER(i.email) LIKE LOWER(CONCAT('%', :term, '%')) "
           + "OR LOWER(i.username) LIKE LOWER(CONCAT('%', :term, '%'))")
    Page<PlatformAdmin> findPlatformAdminPageByTerm(
            @Param("term") String term,
            Pageable pageable);

    /**
     * Lists platform admin grants by status and identity search.
     *
     * @param status grant status
     * @param term email/username search term
     * @param pageable pagination and sort
     * @return page of matching grants
     */
    @Query("SELECT pa FROM PlatformIdentityPlatformAdmin pa JOIN PlatformIdentityIdentity i ON i.id = pa.identityId "
           + "WHERE pa.status = :status "
           + "AND (LOWER(i.email) LIKE LOWER(CONCAT('%', :term, '%')) "
           + "OR LOWER(i.username) LIKE LOWER(CONCAT('%', :term, '%')))")
    Page<PlatformAdmin> findPlatformAdminPageByStatusAndTerm(
            @Param("status") PlatformAdminStatus status,
            @Param("term") String term,
            Pageable pageable);

    /**
     * How many super administrators have set up and are not kept out: their grant is in force and says that they have,
     * and their account is open. What they have as an employee, such as an authenticator app, does not count.
     */
    @Query("SELECT COUNT(pa) FROM PlatformIdentityPlatformAdmin pa JOIN PlatformIdentityIdentity i "
           + "ON i.id = pa.identityId "
           + "WHERE pa.role = io.brix.platform.identity.enums.PlatformAdminRole.PLATFORM_SUPER_ADMIN "
           + "AND pa.status = io.brix.platform.identity.enums.PlatformAdminStatus.ACTIVE "
           + "AND i.status = io.brix.platform.identity.enums.IdentityStatus.ACTIVE "
           + "AND pa.mfaEnabled = true")
    long countCompletedFormalSuperAdmins();

    /**
     * The super administrators whose grant is in force and whose account is open, the oldest account first. Whoever has
     * been reset and has to set up again is one of them, whoever has never set up is not.
     */
    @Query("SELECT i FROM PlatformIdentityPlatformAdmin pa JOIN PlatformIdentityIdentity i ON i.id = pa.identityId "
           + "WHERE pa.role = io.brix.platform.identity.enums.PlatformAdminRole.PLATFORM_SUPER_ADMIN "
           + "AND pa.status = io.brix.platform.identity.enums.PlatformAdminStatus.ACTIVE "
           + "AND i.status = io.brix.platform.identity.enums.IdentityStatus.ACTIVE ORDER BY i.id")
    List<Identity> findSuperAdminsInForce();

    /**
     * The identities of the super administrators whose grant is in force and who have not set up yet. An operator may
     * have kept one of them out meanwhile.
     */
    @Query("SELECT pa.identityId FROM PlatformIdentityPlatformAdmin pa JOIN PlatformIdentityIdentity i "
           + "ON i.id = pa.identityId "
           + "WHERE pa.role = io.brix.platform.identity.enums.PlatformAdminRole.PLATFORM_SUPER_ADMIN "
           + "AND pa.status = io.brix.platform.identity.enums.PlatformAdminStatus.ACTIVE "
           + "AND i.status <> io.brix.platform.identity.enums.IdentityStatus.ACTIVE AND pa.mfaEnabled = false "
           + "ORDER BY pa.identityId")
    List<Long> findUnfinishedSuperAdmins();

    /**
     * Gives a grant its WebAuthn user handle when it has none yet. It writes that column only: somebody may have ended
     * the grant since the caller read it.
     *
     * @param identityId the identity ID
     * @param userHandle the handle
     * @return 1 when the grant has this handle now, 0 when it had one before
     */
    @Modifying(flushAutomatically = true)
    @Query("UPDATE PlatformIdentityPlatformAdmin pa SET pa.webauthnUserHandle = :userHandle "
           + "WHERE pa.identityId = :identityId AND pa.webauthnUserHandle IS NULL")
    int giveUserHandle(@Param("identityId") Long identityId, @Param("userHandle") String userHandle);

    /**
     * Reads a grant's WebAuthn user handle as the database has it, whatever copy of the grant the caller holds.
     *
     * @param identityId the identity ID
     * @return the handle, empty when there is none yet
     */
    @Query("SELECT pa.webauthnUserHandle FROM PlatformIdentityPlatformAdmin pa WHERE pa.identityId = :identityId")
    Optional<String> findUserHandle(@Param("identityId") Long identityId);
}
