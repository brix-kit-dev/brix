/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 */
package io.runtime.sdk.capability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.runtime.sdk.capability.FirstOwnerInviteeIdentitySetupCapability.IdentitySetupException;
import io.runtime.sdk.capability.FirstOwnerInviteeIdentitySetupCapability.IdentitySetupException.Code;
import io.runtime.sdk.error.BrixException;
import io.runtime.sdk.error.ErrorCategory;

/** Root BRX-RS-ERROR-007, BRX-RS-ERROR-012 and BRX-RS-ERROR-018: a refusal of the identity owner has a stable code and a category. */
class IdentitySetupExceptionTest {

    @Test
    void everyCodeNamesItsReasonAndItsCategory() {
        Map<Code, String> codes = new EnumMap<>(Code.class);
        codes.put(Code.IDENTITY_NOT_FOUND, "invitee_setup.identity_not_found NOT_FOUND");
        codes.put(Code.INVITEE_NOT_SET_UP, "invitee_setup.invitee_not_set_up CONFLICT");
        codes.put(Code.INVITEE_ACCOUNT_CLOSED, "invitee_setup.invitee_account_closed CONFLICT");
        codes.put(Code.INVITEE_ADMINISTERS_PLATFORM, "invitee_setup.invitee_administers_platform CONFLICT");
        codes.put(Code.NOTIFICATION_PROVIDER_MISSING, "invitee_setup.notification_provider_missing UNAVAILABLE");
        codes.put(Code.BASE_URL_NOT_CONFIGURED, "invitee_setup.base_url_not_configured UNAVAILABLE");
        codes.put(Code.BASE_URL_INVALID, "invitee_setup.base_url_invalid UNAVAILABLE");
        assertEquals(EnumSet.allOf(Code.class), codes.keySet(), "every code is in the table");

        codes.forEach((code, expected) -> {
            IdentitySetupException refusal = new IdentitySetupException(code);
            ErrorCategory category = assertInstanceOf(BrixException.class, refusal).errorCode().category();
            assertEquals(expected, refusal.getMessage() + " " + category, code.name());
            assertEquals(code, refusal.code(), code.name());
        });
    }
}
