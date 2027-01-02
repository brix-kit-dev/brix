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
package io.brix.platform.tenant.service;

import io.brix.platform.tenant.dto.CreateTenantRequest;
import io.brix.platform.tenant.entity.Tenant;

/**
 * Service interface for tenant provisioning operations.
 *
 * <p>This service provides the contract for tenant lifecycle management:
 * creating a tenant, taking it out of use and putting it into use. It encapsulates the
 * complete tenant provisioning workflow ensuring data consistency.
 *
 * <h3>Architecture Layer</h3>
 * <p>Layer 2C: Implementation Layer - Platform Commons Capability Implementation</p>
 *
 * <h3>Transaction Semantics</h3>
 * <p>All operations in this service are transactional:
 * <ul>
 *   <li>{@link #createTenant} - Creates the tenant and its root organization</li>
 *   <li>{@link #disableTenant} - Updates tenant status and installation quota within transaction</li>
 *   <li>{@link #activateTenant} - Updates tenant status and installation quota within transaction</li>
 * </ul>
 *
 * <h3>Usage Example</h3>
 * <pre>{@code
 * @Service
 * public class TenantOnboardingService {
 *     private final TenantProvisioningService provisioningService;
 *
 *     public void onboardNewCustomer(CustomerDTO customer) {
 *         CreateTenantRequest request = CreateTenantRequest.builder()
 *             .code(customer.getCompanyCode())
 *             .name(customer.getCompanyName())
 *             .build();
 *
 *         Tenant tenant = provisioningService.createTenant(request);
 *         // Continue with additional onboarding steps...
 *     }
 * }
 * }</pre>
 *
 * @author Brix Platform Team
 * @since 3.1.0
 * @see CreateTenantRequest
 * @see Tenant
 * @see io.brix.platform.tenant.enums.TenantStatus
 */
public interface TenantProvisioningService {

    /**
     * Creates a tenant that waits for its owner: the tenant, PENDING_ACTIVATION, and its root organization, both or
     * neither. The owner comes with the FIRST_OWNER invitation, whose acceptance makes the tenant active.
     *
     * @param request the tenant's code, unique and at most 64 characters long, and its name, at most 256
     * @return the created tenant entity with generated ID
     * @throws IllegalArgumentException if the code or the name is missing
     * @throws io.brix.platform.tenant.internal.TenantAdministrationException
     *     {@code platform-tenant.tenant_code_exists} if another tenant has the code
     */
    Tenant createTenant(CreateTenantRequest request);

    /**
     * Takes a tenant out of use: none of its members gets in any more, from their next call on, and its place in the
     * installation's quota is free. All its data stays, and {@link #activateTenant} puts it back into use. One that is
     * disabled already stays as it is.
     *
     * @param tenantId the ID of the tenant
     * @param reason why, for the tenant's audit
     * @throws io.brix.platform.tenant.internal.TenantAdministrationException {@code platform-tenant.tenant_not_found} if
     *     no tenant has the ID, {@code platform-tenant.tenant_status_not_changeable} if it is not in use
     */
    void disableTenant(long tenantId, String reason);

    /**
     * Puts a tenant that was out of use back into use, as long as the installation's quota has a place for it. One that
     * is in use already stays as it is, and one that waits for its first owner comes into use with the acceptance of the
     * owner's invitation alone.
     *
     * @param tenantId the ID of the tenant
     * @param reason why, for the tenant's audit
     * @throws io.brix.platform.tenant.internal.TenantAdministrationException {@code platform-tenant.tenant_not_found} if
     *     no tenant has the ID, {@code platform-tenant.tenant_status_not_changeable} if it waits for its first owner or
     *     is deleted, {@code platform-tenant.installation_quota_exceeded} if there is no place for it
     */
    void activateTenant(long tenantId, String reason);
}
