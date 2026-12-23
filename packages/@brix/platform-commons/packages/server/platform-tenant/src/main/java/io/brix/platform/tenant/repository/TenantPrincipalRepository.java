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

import io.brix.platform.tenant.entity.TenantPrincipal;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

/**
 * Repository for TenantPrincipal entity operations.
 *
 * <p>Provides data access methods for the sys_tenant_principal table.
 * This repository handles the C-side (Subject) relationships between
 * identities and tenants in the B2B2C model.
 *
 * @author Brix Platform Team
 * @since 3.2.0
 * @see TenantPrincipal
 */
public interface TenantPrincipalRepository extends JpaRepository<TenantPrincipal, Long> {

    /**
     * Finds a principal by immutable context ID.
     *
     * @param contextId immutable context ID
     * @return principal if present
     */
    Optional<TenantPrincipal> findByContextId(UUID contextId);

    /**
     * Finds a principal in the given tenant. {@code TenantReferenceQuery} uses it: the tenant comes
     * from the caller's call, so a principal of another tenant is not found.
     *
     * @param id       principal ID
     * @param tenantId tenant of the caller's call
     * @return the principal, if it is in that tenant
     * @since 3.3.0
     */
    Optional<TenantPrincipal> findByIdAndTenantId(Long id, Long tenantId);

    /**
     * Counts active principals per tenant.
     *
     * @param tenantId the tenant ID
     * @return count of active principals
     */
    @Query("SELECT COUNT(tp) FROM TenantPrincipal tp WHERE tp.tenantId = :tenantId AND tp.status = 'ACTIVE'")
    long countActivePrincipals(@Param("tenantId") Long tenantId);
}
