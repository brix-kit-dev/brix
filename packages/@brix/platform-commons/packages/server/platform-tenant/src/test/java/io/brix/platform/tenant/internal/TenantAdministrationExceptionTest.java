/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.tenant.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

import io.brix.platform.tenant.PlatformTenantPlugin;
import io.runtime.manifest.loader.PluginManifestLoader;
import io.runtime.manifest.model.PluginManifest;
import io.runtime.sdk.error.BrixException;
import io.runtime.sdk.error.ErrorCategory;

/**
 * The tenant administration contract's failures (standard-link queue item 39, 39c, D263, D267): each code declares its
 * category, so an endpoint answers with the category's status, the status the old code got at the endpoints that
 * reach it, except the serialization failure, the platform's own, now 500 where it was 400. Contract 2.0.0 carries
 * them. Contract 2.1.0 adds a duplicate tenant code and an exhausted installation quota, 409 where they were 500 (39g,
 * D266, D269).
 */
class TenantAdministrationExceptionTest {

    @Test
    void eachCodeDeclaresItsCategory() {
        Map<String, ErrorCategory> expected = new LinkedHashMap<>();
        expected.put("platform-tenant.tenant_not_found", ErrorCategory.NOT_FOUND);
        expected.put("platform-tenant.first_owner_identity_not_found", ErrorCategory.NOT_FOUND);
        expected.put("platform-tenant.first_owner_invitation_invalid", ErrorCategory.NOT_FOUND);
        expected.put("platform-tenant.first_owner_invitation_missing", ErrorCategory.NOT_FOUND);
        expected.put("platform-tenant.first_owner_invitation_exists", ErrorCategory.CONFLICT);
        expected.put("platform-tenant.tenant_not_pending_activation", ErrorCategory.CONFLICT);
        expected.put("platform-tenant.tenant_status_not_changeable", ErrorCategory.CONFLICT);
        expected.put("platform-tenant.tenant_code_exists", ErrorCategory.CONFLICT);
        expected.put("platform-tenant.first_owner_invitation_not_revokable", ErrorCategory.CONFLICT);
        expected.put("platform-tenant.first_owner_invitation_not_acceptable", ErrorCategory.CONFLICT);
        expected.put("platform-tenant.first_owner_invitation_email_mismatch", ErrorCategory.CONFLICT);
        expected.put("platform-tenant.first_owner_invitee_identity_not_eligible", ErrorCategory.CONFLICT);
        expected.put("platform-tenant.first_owner_invitee_identity_not_active", ErrorCategory.CONFLICT);
        expected.put("platform-tenant.first_owner_already_exists", ErrorCategory.CONFLICT);
        expected.put("platform-tenant.installation_quota_exceeded", ErrorCategory.CONFLICT);
        expected.put("platform-tenant.notification_provider_missing", ErrorCategory.UNAVAILABLE);
        expected.put("platform-tenant.first_owner_invite_base_url_not_configured", ErrorCategory.UNAVAILABLE);
        expected.put("platform-tenant.first_owner_invite_base_url_invalid", ErrorCategory.UNAVAILABLE);
        expected.put("platform-tenant.first_owner_setup_base_url_not_configured", ErrorCategory.UNAVAILABLE);
        expected.put("platform-tenant.first_owner_setup_base_url_invalid", ErrorCategory.UNAVAILABLE);
        expected.put("platform-tenant.tenant_event_serialization_failed", ErrorCategory.INTERNAL);

        Map<String, ErrorCategory> declared = Arrays.stream(TenantAdministrationException.Code.values())
            .collect(Collectors.toMap(TenantAdministrationException.Code::wireCode,
                TenantAdministrationException.Code::category, (first, second) -> first, LinkedHashMap::new));

        assertEquals(expected, declared);
    }

    @Test
    void eachCodeIsTheModuleWithTheOldReasonInLowerCase() {
        // D263: {module id}.{reason}; the constant keeps the old code's name, which the changelog lists.
        for (TenantAdministrationException.Code code : TenantAdministrationException.Code.values()) {
            assertEquals("platform-tenant." + code.name().toLowerCase(Locale.ROOT), code.wireCode(), code.name());
            assertTrue(code.wireCode().matches("[a-z][a-z0-9_.-]{0,63}"), "the audit keeps " + code.wireCode());
        }
    }

    @Test
    void itCarriesOnlyItsCodeAndItsCause() {
        // Root BRX-RS-ERROR-013: no message of its own; the cause stays for the log.
        IllegalStateException cause = new IllegalStateException("underneath");
        TenantAdministrationException failure = new TenantAdministrationException(
            TenantAdministrationException.Code.TENANT_EVENT_SERIALIZATION_FAILED, cause);

        assertTrue(failure instanceof BrixException);
        assertSame(TenantAdministrationException.Code.TENANT_EVENT_SERIALIZATION_FAILED, failure.code());
        assertSame(failure.code(), failure.errorCode());
        assertEquals("platform-tenant.tenant_event_serialization_failed", failure.getMessage());
        assertEquals(Map.of(), failure.safeParameters());
        assertSame(cause, failure.getCause());
    }

    @Test
    void theManifestProvidesTheContractAtItsVersion() {
        // D267: renaming the stable errors is a Major change, as D99 was for the bootstrap contract. D269: two codes
        // for failures 2.0.0 already promised as this exception are a compatible extension (root BRX-RS-CAP-019).
        // D384: 3.0.0 no longer looks an invitation up without its tenant. 4.0.0 has other names for a tenant's status.
        // 5.0.0 sends no invitations after a setup, and 6.0.0 accepts none: platform-tenant's own handlers do that.
        // 6.1.0 takes a tenant out of use and puts it back, a compatible extension.
        assertEquals("6.1.0", TenantAdministration.CONTRACT_VERSION);
        assertEquals(TenantAdministration.class.getName() + "@" + TenantAdministration.CONTRACT_VERSION,
            provided().getContractType() + "@" + provided().getContractVersion());
    }

    /** The key of a call to a write that is not listed is only logged as unused, and a second call does it again. */
    @Test
    void whatIsNoReadOfTheContractIsReplayed() {
        Set<String> reads = Set.of("listTenants", "installationQuota", "latestFirstOwnerInvitation");
        Set<String> methods = Arrays.stream(TenantAdministration.class.getDeclaredMethods()).map(Method::getName)
            .collect(Collectors.toSet());
        assertTrue(methods.containsAll(reads));

        methods.removeAll(reads);
        assertEquals(methods, Set.copyOf(provided().getReplayableWrites()));
    }

    private static PluginManifest.ProvidedInternalContract provided() {
        List<PluginManifest.ProvidedInternalContract> provided = new PluginManifestLoader()
            .loadActiveFromClasspath(PlatformTenantPlugin.class).getInternalContracts().getProvides().stream()
            .filter(contract -> TenantAdministration.CONTRACT_ID.equals(contract.getContractId())).toList();
        assertEquals(1, provided.size());
        return provided.get(0);
    }
}
