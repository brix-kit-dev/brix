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
 * <p>This service provides the contract for tenant lifecycle management,
 * including creation, suspension, and activation. It encapsulates the
 * complete tenant provisioning workflow ensuring data consistency.
 *
 * <h3>Architecture Layer</h3>
 * <p>Layer 2C: Implementation Layer - Platform Commons Capability Implementation</p>
 *
 * <h3>Design Rationale</h3>
 * <p>Tenant provisioning is a critical operation that must:
 * <ul>
 *   <li>Create the tenant and its root organization, both or neither</li>
 *   <li>Maintain audit trail for compliance</li>
 * </ul>
 *
 * <h3>Transaction Semantics</h3>
 * <p>All operations in this service are transactional:
 * <ul>
 *   <li>{@link #createTenant} - Creates the tenant and its root organization</li>
 *   <li>{@link #suspendTenant} - Updates tenant status within transaction</li>
 *   <li>{@link #activateTenant} - Updates tenant status within transaction</li>
 *   <li>{@link #terminateTenant} - Terminates tenant within transaction</li>
 * </ul>
 *
 * <h3>State Transitions</h3>
 * <pre>
 *     ┌──────────────────┐
 *     │ PENDING_ACTIVATION │
 *     └─────────┬────────┘
 *               │ activate()
 *               ▼
 *     ┌──────────────────┐
 *     │      ACTIVE      │ ◄────────┐
 *     └─────────┬────────┘          │
 *               │ suspend()         │ activate()
 *               ▼                   │
 *     ┌──────────────────┐          │
 *     │    SUSPENDED     │ ─────────┘
 *     └──────────────────┘
 * </pre>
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
     * Suspends an active tenant.
     *
     * <p>Suspension temporarily disables tenant access while preserving all data.
     * A suspended tenant can be reactivated using {@link #activateTenant}.
     *
     * <h4>Effects of Suspension</h4>
     * <ul>
     *   <li>User logins for this tenant are blocked</li>
     *   <li>API access returns 403 Forbidden</li>
     *   <li>Data remains intact (read-only for platform admins)</li>
     *   <li>Audit logs continue to be preserved</li>
     * </ul>
     *
     * <h4>Valid State Transitions</h4>
     * <p>Suspension is only valid from ACTIVE status. Attempting to suspend
     * a tenant in PENDING_ACTIVATION, SUSPENDED, or TERMINATED status will
     * throw an exception.
     *
     * @param tenantId the ID of the tenant to suspend
     * @throws IllegalArgumentException if tenantId is null or no tenant has it
     * @throws IllegalStateException if tenant is not in ACTIVE status
     */
    void suspendTenant(Long tenantId);

    /**
     * Activates a tenant.
     *
     * <p>Activation enables full tenant access. This method can be used to:
     * <ul>
     *   <li>Activate a newly created tenant (from PENDING_ACTIVATION)</li>
     *   <li>Reactivate a suspended tenant (from SUSPENDED)</li>
     * </ul>
     *
     * <h4>Effects of Activation</h4>
     * <ul>
     *   <li>User logins for this tenant are enabled</li>
     *   <li>Full API access is restored</li>
     *   <li>All tenant operations resume normally</li>
     * </ul>
     *
     * <h4>Valid State Transitions</h4>
     * <p>Activation is valid from PENDING_ACTIVATION or SUSPENDED status.
     * Attempting to activate a TERMINATED tenant will throw an exception.
     *
     * @param tenantId the ID of the tenant to activate
     * @throws IllegalArgumentException if tenantId is null or no tenant has it
     * @throws IllegalStateException if tenant cannot be activated (e.g., TERMINATED)
     */
    void activateTenant(Long tenantId);

    /**
     * Terminates a tenant.
     *
     * <p>Termination is irreversible. If the tenant was active, the
     * installation-level active tenant quota usage is released in the same
     * transaction.</p>
     *
     * @param tenantId the ID of the tenant to terminate
     * @throws IllegalArgumentException if tenantId is null or no tenant has it
     */
    void terminateTenant(Long tenantId);
}
