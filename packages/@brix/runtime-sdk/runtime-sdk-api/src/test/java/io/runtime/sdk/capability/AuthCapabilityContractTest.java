/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package io.runtime.sdk.capability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.lang.reflect.Method;
import java.security.Principal;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

/**
 * The capability has one name and answers for permissions only: no older contract behind it, no check of a role name
 * and no data scopes of its own (super-admin BRX-SA-AUTH-006, multi-tenant T-29 and BRX-TENANT-CONTRACT-007;
 * convergence list point 45v-8).
 */
class AuthCapabilityContractTest {

    @Test
    void itHasTheseMethodsAndNoContractBehindIt() {
        assertEquals(List.of(), Arrays.asList(AuthCapability.class.getInterfaces()));
        assertEquals(Set.of("getCurrentPrincipal", "hasPermission", "hasAllPermissions", "hasAnyPermission",
            "isAuthenticated", "getTenantId"), Arrays.stream(AuthCapability.class.getDeclaredMethods())
                .filter(method -> !method.isSynthetic()).map(Method::getName).collect(Collectors.toSet()));
        assertEquals(List.of(Principal.class), Arrays.asList(AuthenticatedPrincipal.class.getInterfaces()));
    }

    @Test
    void theTenantIsTheAuthenticatedCallersOwn() {
        assertEquals("42", callerIs(new Caller("7", "42")).getTenantId());
        assertNull(callerIs(new Caller("7", null)).getTenantId());
        assertNull(callerIs(() -> "somebody the host did not verify").getTenantId());
        assertNull(callerIs(null).getTenantId());
    }

    private static AuthCapability callerIs(Principal caller) {
        return new AuthCapability() {
            @Override
            public Principal getCurrentPrincipal() {
                return caller;
            }

            @Override
            public boolean hasPermission(String permission) {
                return false;
            }
        };
    }

    private record Caller(String getUserId, String getTenantId) implements AuthenticatedPrincipal {
        @Override
        public String getName() {
            return getUserId;
        }

        @Override
        public String getEmail() {
            return null;
        }

        @Override
        public String getTokenRole() {
            return "actor";
        }

        @Override
        public String getTokenType() {
            return "access";
        }
    }
}
