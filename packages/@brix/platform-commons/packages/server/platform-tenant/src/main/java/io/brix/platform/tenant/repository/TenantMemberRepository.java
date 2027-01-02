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

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import io.brix.platform.tenant.entity.TenantMember;
import io.brix.platform.tenant.enums.MemberStatus;
import io.brix.platform.tenant.enums.TenantMemberType;
import jakarta.persistence.LockModeType;

/**
 * Repository for TenantMember entity operations.
 *
 * <p>Provides data access methods for the sys_tenant_member table.
 * This repository handles the many-to-many relationship between
 * identities and tenants.
 *
 * @author Brix Platform Team
 * @since 3.1.0
 * @see TenantMember
 */
public interface TenantMemberRepository extends JpaRepository<TenantMember, Long> {

    /**
     * Finds all active tenant memberships for an identity.
     *
     * <p>Used to determine which tenants a user can access.
     *
     * @param identityId the identity ID
     * @return list of active memberships
     */
    @Query("SELECT tm FROM TenantMember tm WHERE tm.identityId = :identityId AND tm.status = 'ACTIVE'")
    List<TenantMember> findActiveByIdentityId(@Param("identityId") Long identityId);

    /**
     * Finds a specific membership by tenant and identity.
     *
     * @param tenantId the tenant ID
     * @param identityId the identity ID
     * @return optional containing the membership
     */
    Optional<TenantMember> findByTenantIdAndIdentityId(Long tenantId, Long identityId);

    /**
     * Finds a membership by immutable context ID.
     *
     * @param contextId immutable context ID
     * @return membership if present
     */
    Optional<TenantMember> findByContextId(UUID contextId);

    /**
     * Finds a member in the given tenant. {@code TenantReferenceQuery} uses it: the tenant comes
     * from the caller's call, so a member of another tenant is not found.
     *
     * @param id       member ID
     * @param tenantId tenant of the caller's call
     * @return the member, if it is in that tenant
     * @since 3.3.0
     */
    Optional<TenantMember> findByIdAndTenantId(Long id, Long tenantId);

    /** Locks a member of the given tenant, as whoever held them before has left them. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT tm FROM TenantMember tm WHERE tm.id = :id AND tm.tenantId = :tenantId")
    Optional<TenantMember> findByIdForUpdate(@Param("tenantId") Long tenantId, @Param("id") Long id);

    /** Whether this member has this role and this status now, as the database has it. */
    boolean existsByTenantIdAndIdAndMemberTypeAndStatus(
        Long tenantId, Long id, TenantMemberType memberType, MemberStatus status);

    /** One page of a tenant's members, whatever their status. */
    Page<TenantMember> findByTenantId(Long tenantId, Pageable page);

    /** The same for somebody who sees only themselves: one member, if they are in that tenant. */
    Page<TenantMember> findByTenantIdAndId(Long tenantId, Long id, Pageable page);

    /**
     * Checks whether a tenant already has an active OWNER.
     *
     * @param tenantId tenant id
     * @return true when an active OWNER exists
     */
    @Query("SELECT CASE WHEN COUNT(tm) > 0 THEN true ELSE false END FROM TenantMember tm "
            + "WHERE tm.tenantId = :tenantId AND tm.memberType = 'OWNER' AND tm.status = 'ACTIVE'")
    boolean existsActiveOwnerByTenantId(@Param("tenantId") Long tenantId);

    /** Whether the tenant has an owner in use beside this member. */
    @Query("SELECT COUNT(tm) > 0 FROM TenantMember tm WHERE tm.tenantId = :tenantId AND tm.id <> :memberId "
            + "AND tm.memberType = 'OWNER' AND tm.status = 'ACTIVE'")
    boolean existsOtherActiveOwner(@Param("tenantId") Long tenantId, @Param("memberId") Long memberId);

    /**
     * Counts active members per tenant.
     *
     * @param tenantId the tenant ID
     * @return count of active members
     */
    @Query("SELECT COUNT(tm) FROM TenantMember tm WHERE tm.tenantId = :tenantId AND tm.status = 'ACTIVE'")
    long countActiveMembers(@Param("tenantId") Long tenantId);
}
