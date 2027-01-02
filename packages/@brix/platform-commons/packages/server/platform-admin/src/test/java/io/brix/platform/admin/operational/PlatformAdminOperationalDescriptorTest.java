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

import io.brix.platform.audit.internal.PlatformAuditAdministration;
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
        assertEquals(18, descriptor.endpoints().size());
        assertTrue(descriptor.endpoints().values().stream()
            .allMatch(endpoint -> endpoint.path().startsWith("/api/platform/")));

        assertEquals(4, descriptor.requiredContracts().size());
        var tenantContract = descriptor.requiredContracts().get(0);
        assertEquals("brix.internal.tenant.administration", tenantContract.contractId());
        assertEquals("io.brix.platform.tenant.internal.TenantAdministration", tenantContract.contractType());
        assertEquals("platform-admin.tenant-administration", tenantContract.privilegeAllowlistRef());
        // Multi-tenant list 1: contract 4.0.0 has the blueprint's names for a tenant's status, and 5.0.0 and 6.0.0 are
        // without a method each that only platform-tenant itself called. 6.1.0 takes a tenant out of use and puts it back.
        assertEquals(BrixRange.parse(">=6.1.0 <7.0.0"), tenantContract.versionRange());
        assertTrue(tenantContract.versionRange().contains(TenantAdministration.CONTRACT_VERSION));
        var bootstrapContract = descriptor.requiredContracts().stream()
            .filter(contract -> "brix.internal.platform.bootstrap-administration".equals(contract.contractId()))
            .findFirst()
            .orElseThrow();
        assertEquals("io.brix.platform.identity.internal.PlatformBootstrapAdministration",
            bootstrapContract.contractType());
        // Contract 4.0.0 opens no session any more: the identity protocol surface does (RFC-013).
        assertEquals(BrixRange.parse(">=4.0.0 <5.0.0"), bootstrapContract.versionRange());
        assertTrue(bootstrapContract.versionRange().contains(PlatformBootstrapAdministration.CONTRACT_VERSION));
        // Contract 2.1.0 adds an administrator, 2.2.0 resets and revokes one, and 2.3.0 says whether their account is
        // open and when they last signed in; they set up at the identity protocol surface.
        assertTrue(descriptor.requiredContracts().stream()
            .anyMatch(contract -> "brix.internal.platform.identity-administration".equals(contract.contractId())
                && "io.brix.platform.identity.internal.PlatformIdentityAdministration".equals(contract.contractType())
                && BrixRange.parse(">=2.3.0 <3.0.0").equals(contract.versionRange())
                && contract.versionRange().contains(PlatformIdentityAdministration.CONTRACT_VERSION)));
        // super-admin §5, §6 and multi-tenant T-3: the audit query, and the audit of platform-admin's writes and looks. An
        // audit owner before contract 1.2.0 does not know the actions of a look at messages, and would refuse each.
        assertTrue(descriptor.requiredContracts().stream()
            .anyMatch(contract -> "brix.internal.platform.audit".equals(contract.contractId())
                && "io.brix.platform.audit.internal.PlatformAuditAdministration".equals(contract.contractType())
                && "platform-admin.platform-audit".equals(contract.privilegeAllowlistRef())
                && BrixRange.parse(">=1.2.0 <2.0.0").equals(contract.versionRange())
                && contract.versionRange().contains(PlatformAuditAdministration.CONTRACT_VERSION)));
        assertTrue(descriptor.endpoints().containsKey("platform.audit-logs.list.v1"));
        assertTrue(descriptor.endpoints().containsKey("platform.admins.list.v1"));
        assertTrue(descriptor.endpoints().containsKey("platform.admins.create.v1"));
        assertTrue(descriptor.endpoints().containsKey("platform.admins.revoke.v1"));
        assertTrue(descriptor.endpoints().containsKey("platform.admins.reset-password.v1"));
        assertTrue(descriptor.endpoints().containsKey("platform.tenants.list.v1"));
        assertTrue(descriptor.endpoints().containsKey("platform.license.quota.v1"));
        assertTrue(descriptor.endpoints().containsKey("platform.tenants.first-owner-invitations.revoke.v1"));
    }

    @Test
    void aLookAtMessagesHasTheTimeOfARead() {
        // Ten seconds: the runtime reads for five of them at most, and the record of the look comes after that.
        assertEquals(List.of("interactive-read", "interactive-read", "interactive-read"),
            new OperationalModuleDescriptorLoader().load(getClass().getClassLoader().getResource(
                    OperationalModuleDescriptorLoader.DESCRIPTOR_RESOURCE)).endpoints().values().stream()
                .filter(endpoint -> endpoint.path().startsWith("/api/platform/messages"))
                .map(endpoint -> endpoint.contract().timeoutPolicyRef()).toList());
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
