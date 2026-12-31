/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.identity.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

import io.runtime.sdk.error.ErrorCategory;

/**
 * The refusals of the platform identity administration contract (root BRX-RS-ERROR-012, ERROR-018; identity-auth M1
 * slice 4, point 22): the category of each code is the status that its endpoint answers.
 */
class PlatformIdentityAdministrationExceptionTest {

    @Test
    void eachCodeDeclaresItsCategory() {
        assertEquals(Map.of(
            "platform-identity.email_registered", ErrorCategory.CONFLICT,
            "platform-identity.actor_not_active", ErrorCategory.DENIED,
            "platform-identity.administrator_not_found", ErrorCategory.NOT_FOUND,
            "platform-identity.administrator_not_active", ErrorCategory.CONFLICT,
            "platform-identity.own_account", ErrorCategory.DENIED,
            "platform-identity.last_administrator", ErrorCategory.CONFLICT,
            "platform-identity.notification_provider_missing", ErrorCategory.UNAVAILABLE,
            "platform-identity.setup_base_url_not_configured", ErrorCategory.UNAVAILABLE),
            Arrays.stream(PlatformIdentityAdministrationException.Code.values()).collect(Collectors.toMap(
                PlatformIdentityAdministrationException.Code::wireCode,
                PlatformIdentityAdministrationException.Code::category)));
    }

    @Test
    void eachCodeIsTheModuleWithItsReasonInLowerCase() {
        // D263: {module id}.{reason}; the constant is the reason.
        for (var code : PlatformIdentityAdministrationException.Code.values()) {
            assertEquals("platform-identity." + code.name().toLowerCase(Locale.ROOT), code.wireCode(), code.name());
            assertTrue(code.wireCode().matches("[a-z][a-z0-9_.-]{0,63}"), "the audit keeps " + code.wireCode());
        }
    }

    @Test
    void itAnswersOnlyItsCode() {
        // Root BRX-RS-ERROR-013: the address that somebody else has is in what showed it, and in nothing of this.
        IllegalStateException shown = new IllegalStateException("Key (email)=(somebody@example.invalid) already exists");
        var refused = new PlatformIdentityAdministrationException(
            PlatformIdentityAdministrationException.Code.EMAIL_REGISTERED, shown);

        assertEquals(PlatformIdentityAdministrationException.Code.EMAIL_REGISTERED, refused.code());
        assertEquals("platform-identity.email_registered", refused.getMessage());
        assertEquals(Map.of(), refused.safeParameters());
        assertEquals(shown, refused.getCause());
    }
}
