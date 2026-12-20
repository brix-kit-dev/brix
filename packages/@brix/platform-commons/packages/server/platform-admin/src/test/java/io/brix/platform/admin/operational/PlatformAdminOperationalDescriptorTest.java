/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.admin.operational;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.ServiceLoader;

import org.junit.jupiter.api.Test;

import io.brix.platform.identity.internal.PlatformBootstrapAdministration;
import io.brix.platform.identity.internal.PlatformIdentityAdministration;
import io.brix.platform.tenant.internal.TenantAdministration;
import io.runtime.manifest.version.BrixRange;
import io.runtime.orchestrator.operational.OperationalModuleDescriptorLoader;
import io.runtime.orchestrator.operational.PlatformOperationalModule;
import io.runtime.orchestrator.operational.ServiceLoaderOperationalModuleDiscovery;

class PlatformAdminOperationalDescriptorTest {

    @Test
    void descriptorDeclaresPlatformAdminAsTenantOperationalConsumer() {
        var descriptor = new OperationalModuleDescriptorLoader().load(
            getClass().getClassLoader().getResource(
                OperationalModuleDescriptorLoader.DESCRIPTOR_RESOURCE));

        assertEquals("platform-admin", descriptor.identity().moduleId());
        assertEquals("platform-commons", descriptor.identity().owner());
        assertEquals(BrixRange.parse(">=3.0.10 <4.0.0"), descriptor.runtimeRange());
        assertEquals(17, descriptor.endpoints().size());
        assertTrue(descriptor.endpoints().values().stream()
            .allMatch(endpoint -> endpoint.path().startsWith("/api/platform/")));

        assertEquals(5, descriptor.requiredContracts().size());
        var tenantContract = descriptor.requiredContracts().get(0);
        assertEquals("brix.internal.tenant.administration", tenantContract.contractId());
        assertEquals("io.brix.platform.tenant.internal.TenantAdministration", tenantContract.contractType());
        assertEquals("platform-admin.tenant-administration", tenantContract.privilegeAllowlistRef());
        // Standard-link queue item 39, 39c, D267: contract 2.0.0 renamed the stable errors this module passes on.
        assertEquals(BrixRange.parse(">=2.0.0 <3.0.0"), tenantContract.versionRange());
        assertTrue(tenantContract.versionRange().contains(TenantAdministration.CONTRACT_VERSION));
        var bootstrapContract = descriptor.requiredContracts().stream()
            .filter(contract -> "brix.internal.platform.bootstrap-administration".equals(contract.contractId()))
            .findFirst()
            .orElseThrow();
        assertEquals("io.brix.platform.identity.internal.PlatformBootstrapAdministration",
            bootstrapContract.contractType());
        // Standard-link queue item 39, 39g, D269: contract 3.0.0 made the bootstrap owner's refusals categorized codes,
        // which the two bootstrap handlers pass on instead of guessing a status from the exception's type.
        assertEquals(BrixRange.parse(">=3.0.0 <4.0.0"), bootstrapContract.versionRange());
        assertTrue(bootstrapContract.versionRange().contains(PlatformBootstrapAdministration.CONTRACT_VERSION));
        // Standard-link plan point 45c-4, D289: contract 1.1.0 refuses a setup link with an exception of its own.
        assertTrue(descriptor.requiredContracts().stream()
            .anyMatch(contract -> "brix.internal.platform.identity-administration".equals(contract.contractId())
                && "io.brix.platform.identity.internal.PlatformIdentityAdministration".equals(contract.contractType())
                && BrixRange.parse(">=1.1.0 <2.0.0").equals(contract.versionRange())
                && contract.versionRange().contains(PlatformIdentityAdministration.CONTRACT_VERSION)));
        // Standard-link plan point 45c-3, D288: contract 2.0.0 gave the second step's command the caller's address.
        assertTrue(descriptor.requiredContracts().stream()
            .anyMatch(contract -> "brix.internal.platform.auth-flow".equals(contract.contractId())
                && BrixRange.parse(">=2.0.0 <3.0.0").equals(contract.versionRange())));
        // super-admin §5, §6 and multi-tenant T-3: the audit query and the audit of platform-admin's writes.
        assertTrue(descriptor.requiredContracts().stream()
            .anyMatch(contract -> "brix.internal.platform.audit".equals(contract.contractId())
                && "io.brix.platform.audit.internal.PlatformAuditAdministration".equals(contract.contractType())
                && "platform-admin.platform-audit".equals(contract.privilegeAllowlistRef())));
        assertTrue(descriptor.endpoints().containsKey("platform.audit-logs.list.v1"));
        assertTrue(descriptor.endpoints().containsKey("platform.auth.login.v1"));
        assertTrue(descriptor.endpoints().containsKey("platform.auth.login.totp.v1"));
        assertTrue(descriptor.endpoints().containsKey("platform.admins.list.v1"));
        assertTrue(descriptor.endpoints().containsKey("platform.tenants.list.v1"));
        assertTrue(descriptor.endpoints().containsKey("platform.license.quota.v1"));
        assertTrue(descriptor.endpoints().containsKey("platform.tenants.first-owner-invitations.revoke.v1"));
    }

    @Test
    void serviceLoaderPublishesExactlyOneOperationalProvider() {
        List<PlatformOperationalModule> providers = ServiceLoader
            .load(PlatformOperationalModule.class, getClass().getClassLoader())
            .stream()
            .map(ServiceLoader.Provider::get)
            .toList();

        assertEquals(1, providers.size());
        assertInstanceOf(PlatformAdminOperationalModule.class, providers.get(0));
    }

    @Test
    void discoveryAssociatesProviderWithSameArtifactDescriptor() {
        var discovered = new ServiceLoaderOperationalModuleDiscovery(
            getClass().getClassLoader(),
            new OperationalModuleDescriptorLoader()).discover();

        assertEquals(1, discovered.size());
        assertEquals("platform-admin", discovered.get(0).descriptor().identity().moduleId());
        assertInstanceOf(PlatformAdminOperationalModule.class, discovered.get(0).provider());
    }
}
