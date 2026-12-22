/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.sdk.capability;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

import io.runtime.sdk.capability.AuthFlowCapability.LoginResult;
import io.runtime.sdk.capability.AuthFlowCapability.LoginStatus;

/** What is left of the login that takes a password (convergence list point 45q-2). */
class AuthFlowCapabilityContractTest {

    /** Identity-auth BRX-IA-FLOW-006: nobody signs in to a tenant by handing in a password and getting tokens. */
    @Test
    void onlyTheTwoStepsOfThePlatformConsolesOwnLoginAreLeft() {
        assertEquals(Set.of("loginPlatformAdmin", "mfaVerify"),
            Arrays.stream(AuthFlowCapability.class.getDeclaredMethods())
                .filter(method -> !method.isSynthetic())
                .map(Method::getName)
                .collect(Collectors.toSet()));
    }

    @Test
    void aLoginLeavesNoTenantToChooseAndNoRefreshToken() {
        assertEquals(List.of("COMPLETE", "PASSWORD_MUST_CHANGE", "MFA_REQUIRED"),
            Arrays.stream(LoginStatus.values()).map(Enum::name).toList());
        assertEquals(List.of("status", "accessToken", "expiresIn", "identityToken", "identityId", "displayName",
                "email", "primaryRole", "roles", "permissions", "mustChangePassword", "mfaRequired"),
            Arrays.stream(LoginResult.class.getRecordComponents()).map(RecordComponent::getName).toList());
    }
}
