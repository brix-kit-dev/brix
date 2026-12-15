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
package io.brix.platform.tenant;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import static org.mockito.ArgumentMatchers.any;
import org.mockito.Mock;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import org.mockito.junit.jupiter.MockitoExtension;

import io.brix.platform.tenant.core.IdGenerator;
import io.brix.platform.tenant.dto.CreateTenantRequest;
import io.brix.platform.tenant.entity.InstallationQuota;
import io.brix.platform.tenant.entity.Organization;
import io.brix.platform.tenant.entity.Tenant;
import io.brix.platform.tenant.enums.TenantStatus;
import io.brix.platform.tenant.exception.QuotaExceededException;
import io.brix.platform.tenant.internal.TenantAdministrationException;
import io.brix.platform.tenant.repository.BizUserProfileRepository;
import io.brix.platform.tenant.repository.InstallationQuotaRepository;
import io.brix.platform.tenant.repository.OrganizationRepository;
import io.brix.platform.tenant.repository.TenantMemberRepository;
import io.brix.platform.tenant.repository.TenantRepository;
import io.brix.platform.tenant.service.TenantProvisioningService;
import io.brix.platform.tenant.service.TenantProvisioningServiceImpl;

/**
 * Unit tests for {@link TenantProvisioningService}.
 *
 * <p>This test class validates the tenant provisioning workflow including
 * creation, suspension, and activation. Uses Mockito to isolate the service
 * from database dependencies.
 *
 * <h3>Test Categories</h3>
 * <ul>
 *   <li>Create Tenant Tests - Tests for the complete provisioning workflow</li>
 *   <li>Suspend Tenant Tests - Tests for tenant suspension state transitions</li>
 *   <li>Activate Tenant Tests - Tests for tenant activation state transitions</li>
 *   <li>Lock Order Tests - The tenant's row is locked before the installation quota</li>
 *   <li>Validation Tests - Tests for input validation and error handling</li>
 * </ul>
 *
 * <h3>Transaction Behavior</h3>
 * <p>Note: Transaction rollback behavior cannot be fully tested in unit tests.
 * Integration tests with actual database are needed for transaction semantics.</p>
 *
 * @author Brix Platform Team
 * @since 3.1.0
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("TenantProvisioningService Tests")
class TenantProvisioningServiceTest {

    @Mock
    private TenantRepository tenantRepository;

    @Mock
    private TenantMemberRepository tenantMemberRepository;

    @Mock
    private InstallationQuotaRepository installationQuotaRepository;

    @Mock
    private OrganizationRepository organizationRepository;

    @Mock
    private BizUserProfileRepository bizUserProfileRepository;

    @Mock
    private IdGenerator idGenerator;

    private TenantProvisioningService service;

    @BeforeEach
    void setUp() {
        service = new TenantProvisioningServiceImpl(
            tenantRepository,
            tenantMemberRepository,
            installationQuotaRepository,
            organizationRepository,
            bizUserProfileRepository,
            idGenerator
        );
    }

    // =========================================================================
    // Create Tenant Tests
    // =========================================================================

    @Nested
    @DisplayName("Create Tenant Tests")
    class CreateTenantTests {

        @Test
        @DisplayName("should create pending tenant without owner member or profile")
        void shouldCreatePendingTenantWithoutOwnerMemberOrProfile() {
            // Given
            Long tenantId = 1001L;
            Long orgId = 3001L;

            CreateTenantRequest request = CreateTenantRequest.builder()
                .code("acme-corp")
                .name("Acme Corporation")
                .build();

            when(tenantRepository.existsByCode("acme-corp")).thenReturn(false);
            when(idGenerator.nextId()).thenReturn(tenantId, orgId);
            when(tenantRepository.saveAndFlush(any(Tenant.class))).thenAnswer(inv -> inv.getArgument(0));
            when(organizationRepository.save(any(Organization.class))).thenAnswer(inv -> inv.getArgument(0));

            // When
            Tenant result = service.createTenant(request);

            // Then - verify tenant created correctly
            assertNotNull(result);
            assertEquals(tenantId, result.getId());
            assertEquals("acme-corp", result.getCode());
            assertEquals("Acme Corporation", result.getName());
            assertEquals(TenantStatus.PENDING_ACTIVATION, result.getStatus());
            assertEquals("[\"phone_sms\", \"email_password\"]", result.getAllowedLoginMethods());
            assertNotNull(result.getPasswordPolicy());
            assertEquals("[\"in_app\"]", result.getNotificationChannels());
            assertEquals("{}", result.getBusinessHours());
            assertEquals("{}", result.getSettings());

            verify(tenantMemberRepository, never()).save(any());
            verify(bizUserProfileRepository, never()).save(any());

            // Verify organization created
            ArgumentCaptor<Organization> orgCaptor = ArgumentCaptor.forClass(Organization.class);
            verify(organizationRepository).save(orgCaptor.capture());
            Organization savedOrg = orgCaptor.getValue();
            assertEquals(orgId, savedOrg.getId());
            assertEquals(tenantId, savedOrg.getTenantId());
            assertEquals("default", savedOrg.getCode());
            assertEquals("Acme Corporation", savedOrg.getName());
        }

        @Test
        @DisplayName("should throw exception when tenant code already exists")
        void shouldThrowWhenTenantCodeExists() {
            // Given
            CreateTenantRequest request = CreateTenantRequest.builder()
                .code("existing-code")
                .name("Test Company")
                .build();

            when(tenantRepository.existsByCode("existing-code")).thenReturn(true);

            // When & Then: the contract's code, answered 409, where an IllegalStateException was answered 500
            // (standard-link queue item 39, 39g, D266, D269).
            TenantAdministrationException exception = assertThrows(
                TenantAdministrationException.class,
                () -> service.createTenant(request)
            );

            assertEquals(TenantAdministrationException.Code.TENANT_CODE_EXISTS, exception.code());
            assertEquals("platform-tenant.tenant_code_exists", exception.getMessage());
            verify(tenantRepository, never()).saveAndFlush(any());
        }

        @Test
        @DisplayName("should reject legacy owner identity field")
        void shouldRejectLegacyOwnerIdentityField() {
            // Given
            CreateTenantRequest request = CreateTenantRequest.builder()
                .code("new-tenant")
                .name("Test Company")
                .ownerIdentityId(999L)
                .build();

            // When & Then
            IllegalArgumentException exception = assertThrows(
                IllegalArgumentException.class,
                () -> service.createTenant(request)
            );

            assertTrue(exception.getMessage().contains("FIRST_OWNER invitation"));
            verify(tenantRepository, never()).saveAndFlush(any());
        }

        @Test
        @DisplayName("should generate unique IDs for each entity")
        void shouldGenerateUniqueIdsForEachEntity() {
            // Given
            CreateTenantRequest request = CreateTenantRequest.builder()
                .code("unique-test")
                .name("Unique ID Test")
                .build();

            when(tenantRepository.existsByCode(any())).thenReturn(false);
            when(idGenerator.nextId()).thenReturn(1L, 2L);
            when(tenantRepository.saveAndFlush(any())).thenAnswer(inv -> inv.getArgument(0));
            when(organizationRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

            // When
            service.createTenant(request);

            // Then - tenant and root organization each receive one generated id.
            verify(idGenerator, times(2)).nextId();
        }
    }

    // =========================================================================
    // Validation Tests
    // =========================================================================

    @Nested
    @DisplayName("Validation Tests")
    class ValidationTests {

        @Test
        @DisplayName("should throw exception for null request")
        void shouldThrowForNullRequest() {
            // When & Then
            assertThrows(
                IllegalArgumentException.class,
                () -> service.createTenant(null)
            );
        }

        @Test
        @DisplayName("should throw exception for null tenant code")
        void shouldThrowForNullCode() {
            // Given
            CreateTenantRequest request = CreateTenantRequest.builder()
                .code(null)
                .name("Test Company")
                .build();

            // When & Then
            assertThrows(
                IllegalArgumentException.class,
                () -> service.createTenant(request)
            );
        }

        @Test
        @DisplayName("should throw exception for empty tenant code")
        void shouldThrowForEmptyCode() {
            // Given
            CreateTenantRequest request = CreateTenantRequest.builder()
                .code("")
                .name("Test Company")
                .build();

            // When & Then
            assertThrows(
                IllegalArgumentException.class,
                () -> service.createTenant(request)
            );
        }

        @Test
        @DisplayName("should throw exception for null tenant name")
        void shouldThrowForNullName() {
            // Given
            CreateTenantRequest request = CreateTenantRequest.builder()
                .code("test-code")
                .name(null)
                .build();

            // When & Then
            assertThrows(
                IllegalArgumentException.class,
                () -> service.createTenant(request)
            );
        }

    }

    // =========================================================================
    // Suspend Tenant Tests
    // =========================================================================

    @Nested
    @DisplayName("Suspend Tenant Tests")
    class SuspendTenantTests {

        @Test
        @DisplayName("should suspend active tenant successfully")
        void shouldSuspendActiveTenant() {
            // Given
            Long tenantId = 1L;
            Tenant tenant = createActiveTenant(tenantId, "test-tenant");
                InstallationQuota quota = createQuota(3, 1);

            when(tenantRepository.findByIdForUpdate(tenantId)).thenReturn(Optional.of(tenant));
                when(installationQuotaRepository.findByInstallationIdForUpdate(InstallationQuota.DEFAULT_INSTALLATION_ID))
                    .thenReturn(Optional.of(quota));
                when(installationQuotaRepository.save(any(InstallationQuota.class))).thenAnswer(inv -> inv.getArgument(0));
            when(tenantRepository.save(any(Tenant.class))).thenAnswer(inv -> inv.getArgument(0));

            // When
            service.suspendTenant(tenantId);

            // Then
            ArgumentCaptor<Tenant> captor = ArgumentCaptor.forClass(Tenant.class);
            verify(tenantRepository).save(captor.capture());
            assertEquals(TenantStatus.SUSPENDED, captor.getValue().getStatus());
            assertEquals(0, quota.getUsed());
        }

        @Test
        @DisplayName("should throw exception for null tenant ID")
        void shouldThrowForNullTenantId() {
            // When & Then
            assertThrows(
                IllegalArgumentException.class,
                () -> service.suspendTenant(null)
            );
        }

        @Test
        @DisplayName("should throw exception when tenant not found")
        void shouldThrowWhenTenantNotFound() {
            // Given
            Long nonExistentId = 999L;
            when(tenantRepository.findByIdForUpdate(nonExistentId)).thenReturn(Optional.empty());

            // When & Then
            IllegalArgumentException error = assertThrows(
                IllegalArgumentException.class,
                () -> service.suspendTenant(nonExistentId)
            );
            assertEquals("Tenant not found: 999", error.getMessage());
        }

        @Test
        @DisplayName("should throw exception when suspending non-active tenant")
        void shouldThrowWhenSuspendingNonActiveTenant() {
            // Given
            Long tenantId = 1L;
            Tenant tenant = createPendingTenant(tenantId, "pending-tenant");

            when(tenantRepository.findByIdForUpdate(tenantId)).thenReturn(Optional.of(tenant));

            // When & Then
            assertThrows(
                IllegalStateException.class,
                () -> service.suspendTenant(tenantId)
            );
        }
    }

    // =========================================================================
    // Activate Tenant Tests
    // =========================================================================

    @Nested
    @DisplayName("Activate Tenant Tests")
    class ActivateTenantTests {

        @Test
        @DisplayName("should activate pending tenant successfully")
        void shouldActivatePendingTenant() {
            // Given
            Long tenantId = 1L;
            Tenant tenant = createPendingTenant(tenantId, "pending-tenant");
                InstallationQuota quota = createQuota(3, 0);

            when(tenantRepository.findByIdForUpdate(tenantId)).thenReturn(Optional.of(tenant));
                when(installationQuotaRepository.findByInstallationIdForUpdate(InstallationQuota.DEFAULT_INSTALLATION_ID))
                    .thenReturn(Optional.of(quota));
                when(installationQuotaRepository.save(any(InstallationQuota.class))).thenAnswer(inv -> inv.getArgument(0));
            when(tenantRepository.save(any(Tenant.class))).thenAnswer(inv -> inv.getArgument(0));

            // When
            service.activateTenant(tenantId);

            // Then
            ArgumentCaptor<Tenant> captor = ArgumentCaptor.forClass(Tenant.class);
            verify(tenantRepository).save(captor.capture());
            assertEquals(TenantStatus.ACTIVE, captor.getValue().getStatus());
            assertEquals(1, quota.getUsed());
        }

        @Test
        @DisplayName("should reactivate suspended tenant successfully")
        void shouldReactivateSuspendedTenant() {
            // Given
            Long tenantId = 1L;
            Tenant tenant = createSuspendedTenant(tenantId, "suspended-tenant");
                InstallationQuota quota = createQuota(3, 0);

            when(tenantRepository.findByIdForUpdate(tenantId)).thenReturn(Optional.of(tenant));
                when(installationQuotaRepository.findByInstallationIdForUpdate(InstallationQuota.DEFAULT_INSTALLATION_ID))
                    .thenReturn(Optional.of(quota));
                when(installationQuotaRepository.save(any(InstallationQuota.class))).thenAnswer(inv -> inv.getArgument(0));
            when(tenantRepository.save(any(Tenant.class))).thenAnswer(inv -> inv.getArgument(0));

            // When
            service.activateTenant(tenantId);

            // Then
            ArgumentCaptor<Tenant> captor = ArgumentCaptor.forClass(Tenant.class);
            verify(tenantRepository).save(captor.capture());
            assertEquals(TenantStatus.ACTIVE, captor.getValue().getStatus());
            assertEquals(1, quota.getUsed());
        }

        @Test
        @DisplayName("should reject activation when installation quota is full")
        void shouldRejectActivationWhenInstallationQuotaIsFull() {
            // Given
            Long tenantId = 1L;
            Tenant tenant = createPendingTenant(tenantId, "pending-tenant");
            InstallationQuota quota = createQuota(3, 3);

            when(tenantRepository.findByIdForUpdate(tenantId)).thenReturn(Optional.of(tenant));
            when(installationQuotaRepository.findByInstallationIdForUpdate(InstallationQuota.DEFAULT_INSTALLATION_ID))
                    .thenReturn(Optional.of(quota));

            // When & Then
            assertThrows(
                QuotaExceededException.class,
                () -> service.activateTenant(tenantId)
            );

            assertEquals(TenantStatus.PENDING_ACTIVATION, tenant.getStatus());
            verify(tenantRepository, never()).save(any(Tenant.class));
        }

        @Test
        @DisplayName("should throw exception for null tenant ID")
        void shouldThrowForNullTenantIdOnActivate() {
            // When & Then
            assertThrows(
                IllegalArgumentException.class,
                () -> service.activateTenant(null)
            );
        }

        @Test
        @DisplayName("should throw exception when tenant not found")
        void shouldThrowWhenTenantNotFoundOnActivate() {
            // Given
            Long nonExistentId = 999L;
            when(tenantRepository.findByIdForUpdate(nonExistentId)).thenReturn(Optional.empty());

            // When & Then
            IllegalArgumentException error = assertThrows(
                IllegalArgumentException.class,
                () -> service.activateTenant(nonExistentId)
            );
            assertEquals("Tenant not found: 999", error.getMessage());
        }
    }

    // =========================================================================
    // Terminate Tenant Tests
    // =========================================================================

    @Nested
    @DisplayName("terminateTenant")
    class TerminateTenantTests {

        @Test
        @DisplayName("should throw IllegalArgumentException, not a persistence exception, when tenant not found")
        void shouldThrowWhenTenantNotFoundOnTerminate() {
            // Given
            Long nonExistentId = 999L;
            when(tenantRepository.findByIdForUpdate(nonExistentId)).thenReturn(Optional.empty());

            // When & Then
            IllegalArgumentException error = assertThrows(
                IllegalArgumentException.class,
                () -> service.terminateTenant(nonExistentId)
            );
            assertEquals("Tenant not found: 999", error.getMessage());
        }
    }

    // =========================================================================
    // Lock Order Tests
    // =========================================================================

    @Nested
    @DisplayName("Lock Order Tests")
    class LockOrderTests {

        // Multi-tenant §5.7, standard-link queue item 43, 43a (D274): the FIRST_OWNER acceptance locks the tenant and
        // then the quota. A change of status that took the quota first could deadlock with it, and one that read the
        // tenant without its lock decided from a status that another transaction was changing.
        @Test
        @DisplayName("should lock the tenant before the installation quota")
        void shouldLockTheTenantBeforeTheInstallationQuota() {
            // Given
            when(tenantRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(createActiveTenant(1L, "suspended")));
            when(tenantRepository.findByIdForUpdate(2L)).thenReturn(Optional.of(createPendingTenant(2L, "activated")));
            when(tenantRepository.findByIdForUpdate(3L)).thenReturn(Optional.of(createActiveTenant(3L, "terminated")));
            when(installationQuotaRepository.findByInstallationIdForUpdate(InstallationQuota.DEFAULT_INSTALLATION_ID))
                .thenReturn(Optional.of(createQuota(3, 2)));

            // When
            service.suspendTenant(1L);
            service.activateTenant(2L);
            service.terminateTenant(3L);

            // Then
            InOrder locks = inOrder(tenantRepository, installationQuotaRepository);
            for (Long tenantId : List.of(1L, 2L, 3L)) {
                locks.verify(tenantRepository).findByIdForUpdate(tenantId);
                locks.verify(installationQuotaRepository)
                    .findByInstallationIdForUpdate(InstallationQuota.DEFAULT_INSTALLATION_ID);
            }
            verify(tenantRepository, never()).findById(any());
        }
    }

    // =========================================================================
    // Helper Methods
    // =========================================================================

    /**
     * Creates a tenant in PENDING_ACTIVATION status for testing.
     */
    private Tenant createPendingTenant(Long id, String code) {
        Tenant tenant = new Tenant(code, "Test Tenant " + code);
        tenant.setId(id);
        tenant.setStatus(TenantStatus.PENDING_ACTIVATION);
        return tenant;
    }

    /**
     * Creates a tenant in ACTIVE status for testing.
     */
    private Tenant createActiveTenant(Long id, String code) {
        Tenant tenant = createPendingTenant(id, code);
        tenant.activate(); // Transition to ACTIVE
        return tenant;
    }

    /**
     * Creates a tenant in SUSPENDED status for testing.
     */
    private Tenant createSuspendedTenant(Long id, String code) {
        Tenant tenant = createActiveTenant(id, code);
        tenant.suspend(); // Transition to SUSPENDED
        return tenant;
    }

    private InstallationQuota createQuota(int quota, int used) {
        return new InstallationQuota(InstallationQuota.DEFAULT_INSTALLATION_ID, quota, used);
    }
}
