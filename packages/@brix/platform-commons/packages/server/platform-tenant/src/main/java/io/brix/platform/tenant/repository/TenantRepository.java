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
package io.brix.platform.tenant.repository;

import io.brix.platform.tenant.entity.Tenant;
import io.brix.platform.tenant.enums.TenantStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import jakarta.persistence.LockModeType;

import java.util.Optional;

/**
 * Repository for Tenant entity operations.
 *
 * <p>Provides data access methods for the sys_tenant table.
 * This is a system-level repository (no automatic tenant filtering).
 *
 * <h3>Note on Tenant Isolation</h3>
 * <p>The sys_tenant table itself does not have tenant_id as it defines
 * the tenants. Access to this repository should be restricted to
 * platform-level operations.
 *
 * <h3>Usage</h3>
 * <ul>
 *   <li>Platform admin: Full access</li>
 *   <li>Tenant admin: Read access to own tenant only</li>
 *   <li>Regular user: No direct access (go through service layer)</li>
 * </ul>
 *
 * @author Brix Platform Team
 * @since 3.1.0
 * @see Tenant
 */
public interface TenantRepository extends JpaRepository<Tenant, Long> {

    /**
     * Checks if a tenant code already exists.
     *
     * <p>Used for validation during tenant creation.
     *
     * @param code the tenant code to check
     * @return true if the code is already in use
     */
    boolean existsByCode(String code);

    /**
     * Lists tenants for platform administration by status.
     *
     * @param status tenant status
     * @param pageable pagination and sort
     * @return page of matching tenants
     */
    Page<Tenant> findPlatformAdminPageByStatus(TenantStatus status, Pageable pageable);

    /**
     * Lists tenants for platform administration by search term.
     *
     * @param term code/name search term
     * @param pageable pagination and sort
     * @return page of matching tenants
     */
    @Query("SELECT t FROM Tenant t "
           + "WHERE LOWER(t.code) LIKE LOWER(CONCAT('%', :term, '%')) "
           + "OR LOWER(t.name) LIKE LOWER(CONCAT('%', :term, '%'))")
    Page<Tenant> findPlatformAdminPageByTerm(
            @Param("term") String term,
            Pageable pageable);

    /**
     * Lists tenants for platform administration by status and search term.
     *
     * @param status tenant status
     * @param term code/name search term
     * @param pageable pagination and sort
     * @return page of matching tenants
     */
    @Query("SELECT t FROM Tenant t "
           + "WHERE t.status = :status "
           + "AND (LOWER(t.code) LIKE LOWER(CONCAT('%', :term, '%')) "
           + "OR LOWER(t.name) LIKE LOWER(CONCAT('%', :term, '%')))")
    Page<Tenant> findPlatformAdminPageByStatusAndTerm(
            @Param("status") TenantStatus status,
            @Param("term") String term,
            Pageable pageable);

    /**
     * Locks one tenant row for lifecycle changes.
     *
     * @param id tenant id
     * @return tenant when present
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT t FROM Tenant t WHERE t.id = :id")
    Optional<Tenant> findByIdForUpdate(@Param("id") Long id);
}
