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
 * An expected refusal of the bootstrap administration contract (root BRX-RS-ERROR-007, ERROR-012, ERROR-018). Each code
 * declares its category: the bootstrap endpoints answer with the category's status and the code, and pass it on as the
 * owner raised it. So does the identity protocol surface when it opens a session of the bootstrap. Contract 3.0.0 made
 * them this exception; before, they were {@code IllegalArgumentException}s and
 * {@code IllegalStateException}s, from which platform-admin guessed a status: 400 for the first, 409 for the second,
 * whether the caller or the installation's configuration was wrong (standard-link queue item 39, 39g, D263, D266,
 * D269).
 *
 * @author Brix Platform Team
 * @since 3.3.0
 */
public final class PlatformBootstrapAdministrationException extends BrixException {

    private static final long serialVersionUID = 1L;

    /** The contract's stable codes. */
    public enum Code implements ErrorCode {

        /**
         * The setup code is missing, or is not the one the installation configured, or the installation configured
         * none. The answer does not tell these apart.
         */
        BOOTSTRAP_SETUP_CODE_INVALID("platform-identity.bootstrap_setup_code_invalid", ErrorCategory.INVALID),
        /** The time in which the setup code opens a session is over: it begins again when the host starts again. */
        BOOTSTRAP_SETUP_CODE_EXPIRED("platform-identity.bootstrap_setup_code_expired", ErrorCategory.CONFLICT),
        /**
         * The bootstrap session is not the one opened last, or it is spent or expired: the caller opens a new one.
         */
        BOOTSTRAP_SESSION_INVALID("platform-identity.bootstrap_session_invalid", ErrorCategory.INVALID),
        /** The bootstrap has completed, or a platform super administrator has completed the setup. */
        BOOTSTRAP_CLOSED("platform-identity.bootstrap_closed", ErrorCategory.CONFLICT),
        /** The installation does not enable the bootstrap. */
        BOOTSTRAP_DISABLED("platform-identity.bootstrap_disabled", ErrorCategory.CONFLICT),
        /** An identity already has the first administrator's email. */
        BOOTSTRAP_EMAIL_REGISTERED("platform-identity.bootstrap_email_registered", ErrorCategory.CONFLICT),
        /** No notification provider is installed to send the first administrator's setup link. */
        NOTIFICATION_PROVIDER_MISSING("platform-identity.notification_provider_missing", ErrorCategory.UNAVAILABLE),
        /** The platform setup base URL, which the setup link names, is not configured. */
        SETUP_BASE_URL_NOT_CONFIGURED("platform-identity.setup_base_url_not_configured", ErrorCategory.UNAVAILABLE),
        /** No JWT issuer is installed to sign the bootstrap session. */
        JWT_ISSUER_MISSING("platform-identity.jwt_issuer_missing", ErrorCategory.UNAVAILABLE);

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
    public PlatformBootstrapAdministrationException(Code code) {
        super(code, Map.of(), null);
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
