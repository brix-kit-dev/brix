/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 */
package io.runtime.sdk.capability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import io.runtime.sdk.capability.FirstOwnerInviteeIdentitySetupCapability.IdentitySetupException;
import io.runtime.sdk.capability.FirstOwnerInviteeIdentitySetupCapability.IdentitySetupException.Code;

/** Root BRX-RS-CAP-019: an implementation from before the tenant owner asked who is in a tenant goes on working. */
class FirstOwnerInviteeIdentitySetupCapabilityTest {

    @Test
    void anOlderImplementationIsAskedForOneAddressAfterTheOtherAndKnowsNobodyByTheirs() {
        FirstOwnerInviteeIdentitySetupCapability older = new FirstOwnerInviteeIdentitySetupCapability() {
            @Override
            public boolean sendSetupIfRequired(Long tenantId, String inviteeEmail, String operator, String locale) {
                throw new UnsupportedOperationException();
            }

            @Override
            public String requireIdentityEmail(Long identityId) {
                if (identityId == 404) {
                    throw new IdentitySetupException(Code.IDENTITY_NOT_FOUND);
                }
                if (identityId == 9) {
                    throw new IdentitySetupException(Code.INVITEE_ADMINISTERS_PLATFORM);
                }
                return identityId + "@example.test";
            }

            @Override
            public String requireActiveIdentityEmail(Long identityId) {
                throw new UnsupportedOperationException();
            }
        };

        assertEquals(Map.of(7L, "7@example.test", 8L, "8@example.test"),
            older.findIdentityEmails(List.of(7L, 404L, 8L, 9L)), "whomever it refuses is left out");
        assertEquals(Optional.empty(), older.findIdentityId("7@example.test"));
        assertFalse(older.sendMemberSetupIfRequired(1, "Acme", "7@example.test"),
            "the tenant owner sends its invitation at once, as before");
    }
}
