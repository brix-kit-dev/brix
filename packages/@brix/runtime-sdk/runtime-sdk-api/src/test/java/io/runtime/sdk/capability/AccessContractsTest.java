/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 */
package io.runtime.sdk.capability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

import io.runtime.sdk.capability.TenantAccessCapability.DiscoveryContext;
import io.runtime.sdk.capability.TenantAccessCapability.DiscoveryContext.Purpose;

/**
 * What the identity protocol surface may ask the tenant and the identity module (multi-tenant §6.3, §6.4; convergence
 * list point 45v-9). One more lookup is a decision: each names its tenant, or is registered across tenants.
 */
class AccessContractsTest {

    @Test
    void everyTenantLookupNamesItsTenantOrIsRegisteredAcrossTenants() {
        assertEquals(List.of("findMembership(Long, Long)", "findMembershipByContext(Long, String)",
            "findPendingFirstOwnerInvitation(String)", "findPrincipalshipByContext(Long, String)",
            "getActiveMemberships(Long, DiscoveryContext)"), signatures(TenantAccessCapability.class));
    }

    /** Each discovery is in the platform audit with why and through which entry it was made (multi-tenant §6.3). */
    @Test
    void aDiscoverySaysWhyAndThroughWhichEntry() {
        assertThrows(NullPointerException.class, () -> new DiscoveryContext("203.0.113.9", null, "bff"));
        assertThrows(NullPointerException.class, () -> new DiscoveryContext("203.0.113.9", Purpose.LOGIN, null));
        for (String odd : List.of("", " ", "BFF", "hosted login", "bff\n", "b".repeat(33))) {
            assertThrows(IllegalArgumentException.class,
                () -> new DiscoveryContext("203.0.113.9", Purpose.LOGIN, odd), odd);
        }
        assertEquals("bff", new DiscoveryContext(null, Purpose.SWITCH, "bff").client(), "the address can be missing");
    }

    @Test
    void theIdentityModuleTakesNoPasswordOutsideACredentialSetup() {
        assertEquals(List.of("beginTotpEnrollment(String)", "completeCredentialSetup(String, String, String)",
            "completePlatformLogin(Long, String, int, int, String)",
            "decidePlatformLogin(Long, boolean, int, int, String)", "findActivePlatformAdmin(Long)",
            "findCredentialSetup(String)", "findIdentityByEmail(String)", "findIdentityById(Long)",
            "getTokenVersion(Long)", "isTotpEnabled(Long)", "platformLoginLockedUntil(Long)",
            "rejectNewPassword(Long, String)", "verifyTotp(Long, String)"),
            signatures(IdentityAccountCapability.class));
    }

    private static List<String> signatures(Class<?> contract) {
        return Arrays.stream(contract.getDeclaredMethods()).filter(method -> !method.isSynthetic())
            .map(AccessContractsTest::signature).sorted().toList();
    }

    private static String signature(Method method) {
        return method.getName() + Arrays.stream(method.getParameterTypes()).map(Class::getSimpleName)
            .collect(Collectors.joining(", ", "(", ")"));
    }
}
