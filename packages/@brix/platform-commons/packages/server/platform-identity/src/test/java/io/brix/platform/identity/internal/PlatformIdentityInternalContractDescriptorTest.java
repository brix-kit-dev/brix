/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 */
package io.brix.platform.identity.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.ServiceLoader;

import org.junit.jupiter.api.Test;

import io.runtime.sdk.internalcontract.InternalContractProvider;
import io.runtime.sdk.internalcontract.InternalContractProviderBootstrap;
import io.runtime.sdk.internalcontract.InternalContractProviderFactory;

class PlatformIdentityInternalContractDescriptorTest {

    @Test
    void manifestDeclaresBootstrapAndIdentityInternalContracts() throws IOException {
        String manifest = readResource("META-INF/brix/plugin-manifest.yaml");

        assertTrue(manifest.contains("pluginId: platform-identity"));
        assertTrue(manifest.contains("contractId: " + PlatformBootstrapAdministration.CONTRACT_ID));
        assertTrue(manifest.contains("contractType: " + PlatformBootstrapAdministration.class.getName()));
        assertTrue(manifest.contains("providerId: platform-identity.internal.bootstrap-administration"));
        assertTrue(manifest.contains("contractId: " + PlatformIdentityAdministration.CONTRACT_ID));
        assertTrue(manifest.contains("contractType: " + PlatformIdentityAdministration.class.getName()));
        assertTrue(manifest.contains("contractVersion: " + PlatformIdentityAdministration.CONTRACT_VERSION));
        assertTrue(manifest.contains("providerId: platform-identity.internal.identity-administration"));
        assertTrue(manifest.contains("owner: platform-identity"));
    }

    @Test
    void theResultsThatTheRuntimeKeepsHoldNoSecret() throws Exception {
        // Idempotency design D79; standard-link plan point 10b-7: the result holds ids and a delivery marker, no
        // secret, credential, token or link. The first administrator's and any other's (identity-auth M1 slice 4,
        // point 22) are the same, and of a reset and a revocation (point 23) there is no result at all.
        java.util.List<io.runtime.manifest.model.PluginManifest.ProvidedInternalContract> provided;
        try (var manifest = Thread.currentThread().getContextClassLoader()
                .getResourceAsStream("META-INF/brix/plugin-manifest.yaml")) {
            provided = new io.runtime.manifest.loader.PluginManifestLoader().load(manifest).getInternalContracts()
                    .getProvides();
        }
        Map<String, java.util.List<String>> writes = new LinkedHashMap<>();
        provided.forEach(contract -> writes.put(contract.getContractId(), contract.getReplayableWrites()));

        assertEquals(java.util.List.of("createFirstAdmin"), writes.get(PlatformBootstrapAdministration.CONTRACT_ID));
        assertEquals(java.util.List.of("createAdministrator", "resetAdministrator", "revokeAdministrator"),
                writes.get(PlatformIdentityAdministration.CONTRACT_ID));
        assertEquals(void.class, PlatformIdentityAdministration.class
                .getMethod("resetAdministrator", ResetPlatformAdminCommand.class).getReturnType());
        assertEquals(void.class, PlatformIdentityAdministration.class
                .getMethod("revokeAdministrator", RevokePlatformAdminCommand.class).getReturnType());
        assertEquals(java.util.List.of("id", "identityId", "setupLinkSent"), java.util.Arrays.stream(
                PlatformAdminCreationView.class.getRecordComponents())
                .map(java.lang.reflect.RecordComponent::getName).toList());
    }

    @Test
    void serviceLoaderPublishesInternalContractProvider() throws IOException {
        String serviceFile = readResource("META-INF/services/io.runtime.sdk.internalcontract.InternalContractProvider");

        assertEquals(IdentityInternalContractProvider.class.getName(), serviceFile.trim());
        assertTrue(ServiceLoader.load(InternalContractProvider.class).stream()
                .anyMatch(provider -> provider.type().equals(IdentityInternalContractProvider.class)));
    }

    @Test
    void providerBindsExactlyManifestDeclaredContracts() {
        CapturingBootstrap bootstrap = new CapturingBootstrap();

        new IdentityInternalContractProvider().configure(bootstrap);

        Map<String, Class<?>> expected = new LinkedHashMap<>();
        expected.put(PlatformBootstrapAdministration.CONTRACT_ID, PlatformBootstrapAdministration.class);
        expected.put(PlatformIdentityAdministration.CONTRACT_ID, PlatformIdentityAdministration.class);
        assertEquals(expected, bootstrap.bindings);
    }

    private static String readResource(String resource) throws IOException {
        try (var input = Thread.currentThread().getContextClassLoader().getResourceAsStream(resource)) {
            if (input == null) {
                throw new IOException("Missing test resource: " + resource);
            }
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static final class CapturingBootstrap implements InternalContractProviderBootstrap {

        private final Map<String, Class<?>> bindings = new LinkedHashMap<>();

        @Override
        public <C> void bind(
                String contractId,
                Class<C> contractType,
                InternalContractProviderFactory<C> factory) {
            bindings.put(contractId, contractType);
        }
    }
}
