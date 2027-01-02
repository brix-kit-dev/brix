/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.identity.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

import io.brix.platform.identity.PlatformIdentityPlugin;
import io.runtime.manifest.loader.PluginManifestLoader;
import io.runtime.manifest.model.PluginManifest;
import io.runtime.sdk.error.BrixException;
import io.runtime.sdk.error.ErrorCategory;

/**
 * The bootstrap administration contract's refusals (standard-link queue item 39, 39g, D263, D266, D269): each code
 * declares its category, so the bootstrap endpoints answer with the category's status. A wrong or missing setup code
 * and a session that is no longer usable stay 400; a closed or disabled bootstrap stays 409; an email another identity
 * has is 409 where it was 400; a missing notification provider, setup base URL or JWT issuer is the installation's,
 * 503 where it was 409. Contract 3.0.0 carries them.
 */
class PlatformBootstrapAdministrationExceptionTest {

    @Test
    void eachCodeDeclaresItsCategory() {
        Map<String, ErrorCategory> expected = new LinkedHashMap<>();
        expected.put("platform-identity.bootstrap_setup_code_invalid", ErrorCategory.INVALID);
        expected.put("platform-identity.bootstrap_setup_code_expired", ErrorCategory.CONFLICT);
        expected.put("platform-identity.bootstrap_session_invalid", ErrorCategory.INVALID);
        expected.put("platform-identity.bootstrap_closed", ErrorCategory.CONFLICT);
        expected.put("platform-identity.bootstrap_disabled", ErrorCategory.CONFLICT);
        expected.put("platform-identity.bootstrap_email_registered", ErrorCategory.CONFLICT);
        expected.put("platform-identity.notification_provider_missing", ErrorCategory.UNAVAILABLE);
        expected.put("platform-identity.setup_base_url_not_configured", ErrorCategory.UNAVAILABLE);
        expected.put("platform-identity.jwt_issuer_missing", ErrorCategory.UNAVAILABLE);

        Map<String, ErrorCategory> declared = Arrays.stream(PlatformBootstrapAdministrationException.Code.values())
            .collect(Collectors.toMap(PlatformBootstrapAdministrationException.Code::wireCode,
                PlatformBootstrapAdministrationException.Code::category, (first, second) -> first,
                LinkedHashMap::new));

        assertEquals(expected, declared);
    }

    @Test
    void eachCodeIsTheModuleWithItsReasonInLowerCase() {
        // D263: {module id}.{reason}; the constant is the reason.
        for (var code : PlatformBootstrapAdministrationException.Code.values()) {
            assertEquals("platform-identity." + code.name().toLowerCase(Locale.ROOT), code.wireCode(), code.name());
            assertTrue(code.wireCode().matches("[a-z][a-z0-9_.-]{0,63}"), "the audit keeps " + code.wireCode());
        }
    }

    @Test
    void itCarriesOnlyItsCode() {
        // Root BRX-RS-ERROR-013: no message of its own, and nothing a caller should not see.
        PlatformBootstrapAdministrationException refused = new PlatformBootstrapAdministrationException(
            PlatformBootstrapAdministrationException.Code.BOOTSTRAP_EMAIL_REGISTERED);

        assertTrue(refused instanceof BrixException);
        assertSame(PlatformBootstrapAdministrationException.Code.BOOTSTRAP_EMAIL_REGISTERED, refused.code());
        assertSame(refused.code(), refused.errorCode());
        assertEquals("platform-identity.bootstrap_email_registered", refused.getMessage());
        assertEquals(Map.of(), refused.safeParameters());
        assertNull(refused.getCause());
    }

    @Test
    void theManifestProvidesTheContractAtFourPointOne() {
        // RFC-013: the contract no longer opens a session, which its consumer has called, so it is a Major, as D99,
        // D267 and D269 were.
        assertEquals("4.1.0", PlatformBootstrapAdministration.CONTRACT_VERSION);
        PluginManifest manifest = new PluginManifestLoader().loadActiveFromClasspath(PlatformIdentityPlugin.class);
        List<String> provided = manifest.getInternalContracts().getProvides().stream()
            .filter(contract -> PlatformBootstrapAdministration.CONTRACT_ID.equals(contract.getContractId()))
            .map(contract -> contract.getContractType() + "@" + contract.getContractVersion())
            .toList();

        assertEquals(List.of(PlatformBootstrapAdministration.class.getName() + "@"
            + PlatformBootstrapAdministration.CONTRACT_VERSION), provided);
    }
}
