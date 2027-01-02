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
package io.brix.platform.tenant.config;

import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

import tools.jackson.databind.ObjectMapper;

import io.brix.platform.tenant.core.IdGenerator;
import io.brix.platform.tenant.core.SnowflakeIdGenerator;
import io.brix.platform.tenant.repository.BizUserProfileRepository;
import io.brix.platform.tenant.repository.InstallationQuotaRepository;
import io.brix.platform.tenant.repository.OrganizationRepository;
import io.brix.platform.tenant.repository.TenantAuditLogRepository;
import io.brix.platform.tenant.repository.TenantInvitationRepository;
import io.brix.platform.tenant.repository.TenantMemberRepository;
import io.brix.platform.tenant.repository.TenantPrincipalRepository;
import io.brix.platform.tenant.repository.TenantRepository;
import io.brix.platform.tenant.service.FirstOwnerInvitationService;
import io.brix.platform.tenant.service.InviteeService;
import io.brix.platform.tenant.service.InviteeServiceImpl;
import io.brix.platform.tenant.service.MemberInvitationService;
import io.brix.platform.tenant.service.MemberInvitationServiceImpl;
import io.brix.platform.tenant.service.TenantAdministrationService;
import io.brix.platform.tenant.service.TenantMemberService;
import io.brix.platform.tenant.service.TenantMemberServiceImpl;
import io.brix.platform.tenant.service.TenantProvisioningService;
import io.brix.platform.tenant.service.TenantProvisioningServiceImpl;
import io.brix.platform.tenant.service.TenantQuotaService;
import io.brix.platform.tenant.service.TenantQuotaServiceImpl;
import io.brix.platform.tenant.service.TenantAccessCapabilityImpl;
import io.runtime.sdk.capability.EventBusCapability;
import io.runtime.sdk.capability.FirstOwnerInviteeIdentitySetupCapability;
import io.runtime.sdk.capability.NotificationCapability;
import io.runtime.sdk.capability.PersistenceCapability;
import io.runtime.sdk.capability.TenantAccessCapability;

/**
 * Auto-configuration for multi-tenant infrastructure.
 *
 * <p>This configuration class sets up all the core beans required for multi-tenancy
 * support in the Brix Platform. It is designed to work as a Spring Boot auto-configuration,
 * automatically activating when the platform-tenant module is on the classpath.
 *
 * <h3>Architecture Layer</h3>
 * <p>Layer 2C: Implementation Layer - Platform Commons Auto-Configuration</p>
 *
 * <h3>Provided Beans</h3>
 * <ul>
 *   <li>{@link IdGenerator} - Snowflake-based distributed ID generator</li>
 *   <li>{@link TenantProvisioningService} - Tenant lifecycle management</li>
 *   <li>{@link TenantAccessCapability} - Login-time tenant access for the identity protocol surface</li>
 * </ul>
 *
 * <h3>Configuration Properties</h3>
 * <ul>
 *   <li>{@code brix.tenant.worker-id} - Snowflake worker ID (default: 1)</li>
 * </ul>
 *
 * <h3>Conditional Bean Creation</h3>
 * <p>All beans use {@code @ConditionalOnMissingBean} to allow custom implementations
 * to override defaults. For example, a Kubernetes deployment might provide a custom
 * IdGenerator that derives worker ID from pod ordinal.
 *
 * <h3>Persistence</h3>
 * <p>Entities in {@code io.brix.platform.tenant.entity} join the shared persistence unit: the runtime registers
 * them from the owner's manifest, which declares {@link PersistenceCapability} (root BRX-RS-DATA-027).
 * Repositories come only from the owner-scoped {@link PersistenceCapability}
 * (BRX-RS-DATA-026), and transactions are platform-tenant units of work: the Runtime
 * opens them around HTTP entry points, internal contract calls, event deliveries and the
 * tenant access capability, and binds each to its tenant scope; the persistence adapter
 * filters every statement by that scope (BRX-RS-DATA-028, BRX-RS-DATA-040). Nothing here
 * sets a tenant context or is component-scanned.
 *
 * @author Brix Platform Team
 * @since 3.1.0
 * @see TenantProvisioningService
 * @see IdGenerator
 */
@AutoConfiguration
@EnableConfigurationProperties({
    FirstOwnerInvitationProperties.class
})
public class TenantAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(TenantAutoConfiguration.class);

    // ========================================================================
    // Configuration Properties
    // ========================================================================

    /**
     * Snowflake worker ID for ID generation.
     * Should be unique across all instances in the distributed system.
     * Valid range: 0-1023.
     */
    @Value("${brix.tenant.worker-id:1}")
    private long workerId;




    // ========================================================================
    // Core Infrastructure Beans
    // ========================================================================

    /**
     * Creates the Snowflake ID generator bean.
     *
     * <p>The Snowflake algorithm generates time-ordered, globally unique 64-bit IDs.
     * The worker ID and datacenter ID should be configured based on deployment topology.
     *
     * <h4>Kubernetes Deployment</h4>
     * <p>For Kubernetes deployments, consider deriving worker ID from:
     * <ul>
     *   <li>StatefulSet pod ordinal (recommended)</li>
     *   <li>Hash of pod name or IP</li>
     *   <li>External ID assignment service</li>
     * </ul>
     *
     * @return configured IdGenerator instance
     */
    @Bean
    @ConditionalOnMissingBean(IdGenerator.class)
    public IdGenerator idGenerator() {
        log.info("Initializing SnowflakeIdGenerator: workerId={}", workerId);
        return new SnowflakeIdGenerator(workerId);
    }


    // ========================================================================
    // Service Beans
    // Every service is created here with repositories from PersistenceCapability;
    // @ConditionalOnMissingBean keeps them replaceable.
    // ========================================================================

    /**
     * Creates the TenantProvisioningService bean.
     *
     * <p>This service creates a tenant with its root organization, takes one out of use and puts it back into use.
     *
     * @param persistence owner-scoped persistence of platform-tenant
     * @param idGenerator ID generator for new entities
     * @param objectMapper writes what the tenant's audit says beyond its columns
     * @return configured TenantProvisioningService
     */
    @Bean
    @ConditionalOnMissingBean(TenantProvisioningService.class)
    public TenantProvisioningService tenantProvisioningService(
            PersistenceCapability persistence,
            IdGenerator idGenerator,
            ObjectMapper objectMapper) {
        log.debug("Registering TenantProvisioningService");
        return new TenantProvisioningServiceImpl(
            persistence.repository(TenantRepository.class),
            persistence.repository(TenantMemberRepository.class),
            persistence.repository(InstallationQuotaRepository.class),
            persistence.repository(OrganizationRepository.class),
            persistence.repository(BizUserProfileRepository.class),
            idGenerator,
            persistence.repository(TenantAuditLogRepository.class),
            objectMapper
        );
    }

    @Bean
    @ConditionalOnMissingBean(TenantQuotaService.class)
    public TenantQuotaService tenantQuotaService(PersistenceCapability persistence) {
        return new TenantQuotaServiceImpl(
            persistence.repository(TenantRepository.class),
            persistence.repository(TenantMemberRepository.class),
            persistence.repository(TenantPrincipalRepository.class),
            persistence.repository(InstallationQuotaRepository.class));
    }

    /**
     * Membership and principal lookups for the identity protocol surface and platform-auth.
     * Callers reach it outside any Runtime entry point, so each method opens its own
     * platform-tenant unit of work.
     */
    @Bean
    @ConditionalOnMissingBean(TenantAccessCapability.class)
    public TenantAccessCapability tenantAccessCapability(PersistenceCapability persistence, IdGenerator idGenerator) {
        return new TenantAccessCapabilityImpl(
            persistence.repository(TenantMemberRepository.class),
            persistence.repository(TenantPrincipalRepository.class),
            persistence.repository(TenantRepository.class),
            persistence.repository(TenantInvitationRepository.class),
            persistence.repository(TenantAuditLogRepository.class),
            idGenerator,
            persistence.unitOfWork());
    }

    /**
     * Creates the FIRST_OWNER invitation workflow service.
     *
     * <p>It publishes {@code TenantFirstOwnerAccepted} through platform-tenant's owner outbox bus, which the
     * persistence adapter provides to every owner that declares {@code data.outbox} (P4 design D13; Kafka design
     * §13 K9): the event is written to {@code platform_tenant_outbox} in the acceptance's own transaction.</p>
     *
     * @param persistence owner-scoped persistence of platform-tenant
     * @param notificationCapabilityProvider managed notification capability provider
     * @param idGenerator ID generator
     * @param outbox platform-tenant's owner outbox bus
     * @return configured FIRST_OWNER invitation service
     */
    @Bean
    @ConditionalOnMissingBean(FirstOwnerInvitationService.class)
    public FirstOwnerInvitationService firstOwnerInvitationService(
            PersistenceCapability persistence,
            FirstOwnerInviteeIdentitySetupCapability firstOwnerInviteeIdentitySetupCapability,
            ObjectProvider<NotificationCapability> notificationCapabilityProvider,
            IdGenerator idGenerator,
            ObjectMapper objectMapper,
            FirstOwnerInvitationProperties firstOwnerInvitationProperties,
            @Qualifier("ownerOutboxEventBus") EventBusCapability outbox) {
        return new FirstOwnerInvitationService(
            persistence.repository(TenantInvitationRepository.class),
            persistence.repository(TenantRepository.class),
            persistence.repository(TenantMemberRepository.class),
            firstOwnerInviteeIdentitySetupCapability,
            persistence.repository(InstallationQuotaRepository.class),
            persistence.repository(BizUserProfileRepository.class),
            outbox,
            persistence.repository(TenantAuditLogRepository.class),
            Optional.ofNullable(notificationCapabilityProvider.getIfAvailable()),
            idGenerator,
            objectMapper,
            firstOwnerInvitationProperties.getInviteBaseUrl());
    }

    /**
     * The members of a tenant, which the endpoints of its own staff get through their plugin's context. The declared
     * type is the class whose {@code @Capability} the host's registry looks for, before anything has made the bean.
     */
    @Bean
    @ConditionalOnMissingBean(TenantMemberService.class)
    public TenantMemberServiceImpl tenantMemberService(
            PersistenceCapability persistence,
            FirstOwnerInviteeIdentitySetupCapability identities,
            IdGenerator idGenerator,
            ObjectMapper objectMapper) {
        return new TenantMemberServiceImpl(persistence.repository(TenantRepository.class),
            persistence.repository(TenantMemberRepository.class),
            persistence.repository(TenantAuditLogRepository.class), identities, idGenerator, objectMapper);
    }

    /** The invitations of a tenant's own staff, for the same endpoints; its link opens the first owner's page, too. */
    @Bean
    @ConditionalOnMissingBean(MemberInvitationService.class)
    public MemberInvitationServiceImpl memberInvitationService(
            PersistenceCapability persistence,
            FirstOwnerInviteeIdentitySetupCapability identities,
            ObjectProvider<NotificationCapability> notifications,
            FirstOwnerInvitationProperties links,
            IdGenerator idGenerator,
            ObjectMapper objectMapper) {
        return new MemberInvitationServiceImpl(
            persistence.repository(TenantInvitationRepository.class),
            persistence.repository(TenantRepository.class),
            persistence.repository(TenantMemberRepository.class),
            persistence.repository(TenantAuditLogRepository.class),
            identities,
            Optional.ofNullable(notifications.getIfAvailable()),
            links.getInviteBaseUrl(),
            idGenerator,
            objectMapper);
    }

    /** What an invitee's own steps set off, for the handlers of this plugin. */
    @Bean
    @ConditionalOnMissingBean(InviteeService.class)
    public InviteeServiceImpl inviteeService(
            PersistenceCapability persistence,
            FirstOwnerInviteeIdentitySetupCapability identities,
            FirstOwnerInvitationService firstOwners,
            ObjectProvider<NotificationCapability> notifications,
            FirstOwnerInvitationProperties links,
            IdGenerator idGenerator,
            ObjectMapper objectMapper) {
        return new InviteeServiceImpl(
            persistence.repository(TenantInvitationRepository.class),
            persistence.repository(TenantRepository.class),
            persistence.repository(TenantMemberRepository.class),
            persistence.repository(BizUserProfileRepository.class),
            persistence.repository(TenantAuditLogRepository.class),
            identities,
            firstOwners,
            Optional.ofNullable(notifications.getIfAvailable()),
            links.getInviteBaseUrl(),
            idGenerator,
            objectMapper);
    }

    /**
     * Registers the TenantAdministration internal contract implementation owned
     * by platform-tenant.
     *
     * @param tenantProvisioningService tenant provisioning service
     * @param firstOwnerInvitationService FIRST_OWNER invitation service
     * @return internal contract implementation
     */
    @Bean
    @ConditionalOnMissingBean(io.brix.platform.tenant.internal.TenantAdministration.class)
    public io.brix.platform.tenant.internal.TenantAdministration tenantAdministration(
            TenantProvisioningService tenantProvisioningService,
            FirstOwnerInvitationService firstOwnerInvitationService,
            PersistenceCapability persistence,
            TenantQuotaService tenantQuotaService) {
        return new TenantAdministrationService(
            tenantProvisioningService,
            firstOwnerInvitationService,
            persistence.repository(TenantRepository.class),
            tenantQuotaService);
    }



}
