/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.identity.internal;

import java.util.Map;

import io.runtime.sdk.error.BrixException;
import io.runtime.sdk.error.ErrorCategory;
import io.runtime.sdk.error.ErrorCode;

/**
 * An expected refusal of the platform identity administration contract (root BRX-RS-ERROR-007, ERROR-012, ERROR-018).
 * Each code declares its category, and an endpoint answers with that category's status.
 *
 * @since 3.4.0
 */
public final class PlatformIdentityAdministrationException extends BrixException {

    private static final long serialVersionUID = 1L;

    /** The contract's stable codes. */
    public enum Code implements ErrorCode {

        /**
         * Somebody's account has this mail address already, whether or not it is an administrator's: a new
         * administrator always gets a new account (super-admin BRX-SA-TENANT-002).
         */
        EMAIL_REGISTERED("platform-identity.email_registered", ErrorCategory.CONFLICT),
        /**
         * Whoever asks does not administer the platform any more, although their token still says so for some minutes:
         * their grant or their account has ended, or they have no passkey left.
         */
        ACTOR_NOT_ACTIVE("platform-identity.actor_not_active", ErrorCategory.DENIED),
        /** Nobody ever had this grant. */
        ADMINISTRATOR_NOT_FOUND("platform-identity.administrator_not_found", ErrorCategory.NOT_FOUND),
        /**
         * The grant has been revoked already. For a reset, also: an operator has closed the account, which another
         * administrator does not open again.
         */
        ADMINISTRATOR_NOT_ACTIVE("platform-identity.administrator_not_active", ErrorCategory.CONFLICT),
        /** Nobody resets or revokes themselves (super-admin BRX-SA-SEC-006). */
        OWN_ACCOUNT("platform-identity.own_account", ErrorCategory.DENIED),
        /** Nor does the only administrator who is left, whom nobody else can revoke, either. */
        LAST_ADMINISTRATOR("platform-identity.last_administrator", ErrorCategory.CONFLICT),
        /** This host has no module that sends mail, so nobody would get the setup link. */
        NOTIFICATION_PROVIDER_MISSING("platform-identity.notification_provider_missing", ErrorCategory.UNAVAILABLE),
        /** This host does not name the page that a setup link opens. */
        SETUP_BASE_URL_NOT_CONFIGURED("platform-identity.setup_base_url_not_configured", ErrorCategory.UNAVAILABLE);

        private final String wireCode;
        private final ErrorCategory category;

        Code(String wireCode, ErrorCategory category) {
            this.wireCode = wireCode;
            this.category = category;
        }

        @Override
        public String wireCode() {
            return wireCode;
        }

        @Override
        public ErrorCategory category() {
            return category;
        }
    }

    /**
     * Creates the refusal.
     *
     * @param code the stable code
     */
    public PlatformIdentityAdministrationException(Code code) {
        this(code, null);
    }

    /**
     * Creates the refusal.
     *
     * @param code the stable code
     * @param cause what showed it, for whoever debugs it: the database quotes the mail address there, so nothing
     *              answers or logs it (root BRX-RS-ERROR-013, BRX-RS-OTEL-007)
     */
    public PlatformIdentityAdministrationException(Code code, Throwable cause) {
        super(code, Map.of(), cause);
    }

    /**
     * Returns the stable code.
     *
     * @return the code
     */
    public Code code() {
        return (Code) errorCode();
    }
}
