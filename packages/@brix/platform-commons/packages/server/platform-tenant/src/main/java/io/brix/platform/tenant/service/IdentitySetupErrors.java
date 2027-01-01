/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.tenant.service;

import java.util.function.Supplier;

import io.brix.platform.tenant.internal.TenantAdministrationException;
import io.brix.platform.tenant.internal.TenantAdministrationException.Code;
import io.runtime.sdk.capability.FirstOwnerInviteeIdentitySetupCapability.IdentitySetupException;

/** What the identity owner refuses, in the tenant owner's own words. */
final class IdentitySetupErrors {

    private IdentitySetupErrors() {
    }

    /** Asks the identity owner, and refuses with the tenant's code what it refuses. */
    static <T> T asTheTenants(Supplier<T> call) {
        try {
            return call.get();
        } catch (IdentitySetupException refusal) {
            throw asTheTenants(refusal);
        }
    }

    /**
     * The tenant's code for a refusal of the identity owner's invitee setup: the same reason, now the tenant's
     * (standard-link queue item 39, 39c, D263). A code this plugin does not know yet (root BRX-RS-CAP-021) is the
     * platform's own error.
     */
    static TenantAdministrationException asTheTenants(IdentitySetupException refusal) {
        return new TenantAdministrationException(switch (refusal.code()) {
            case IDENTITY_NOT_FOUND -> Code.FIRST_OWNER_IDENTITY_NOT_FOUND;
            case INVITEE_NOT_SET_UP -> Code.FIRST_OWNER_INVITEE_IDENTITY_NOT_ACTIVE;
            case INVITEE_ACCOUNT_CLOSED, INVITEE_ADMINISTERS_PLATFORM -> Code.FIRST_OWNER_INVITEE_IDENTITY_NOT_ELIGIBLE;
            case NOTIFICATION_PROVIDER_MISSING -> Code.NOTIFICATION_PROVIDER_MISSING;
            case BASE_URL_NOT_CONFIGURED -> Code.FIRST_OWNER_SETUP_BASE_URL_NOT_CONFIGURED;
            case BASE_URL_INVALID -> Code.FIRST_OWNER_SETUP_BASE_URL_INVALID;
            default -> throw new IllegalStateException(
                "The identity owner refuses for a reason the tenant does not know: " + refusal.code().wireCode(), refusal);
        }, refusal);
    }
}
