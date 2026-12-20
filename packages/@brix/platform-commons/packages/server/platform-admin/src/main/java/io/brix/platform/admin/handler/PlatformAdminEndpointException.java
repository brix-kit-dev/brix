/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 */
package io.brix.platform.admin.handler;

import java.util.Map;

import io.runtime.sdk.error.BrixException;
import io.runtime.sdk.error.ErrorCategory;
import io.runtime.sdk.error.ErrorCode;

/**
 * An expected failure of a platform-admin endpoint itself, answered with its category's status and its code (root
 * BRX-RS-MANIFEST-022, ERROR-012, ERROR-018, ERROR-019). Each code is the module and the old code's reason in
 * lowercase, and its category gives it the status the old code had; the changelog lists the old names (standard-link
 * queue item 39, 39d, D263). The tenant owner's failures are its own {@code TenantAdministrationException}s (39c), and
 * the bootstrap owner's its own {@code PlatformBootstrapAdministrationException}s (39g, D269); the old platform login,
 * TOTP login and setup endpoints still go through {@link PlatformEndpointErrors} (D262), but for the check of a setup
 * link and the start of the enrollment, which used to answer 500 (D289, convergence list point 45k-1). A request that
 * breaks its schema never reaches a handler: the runtime answers it {@code endpoint.invalid_request} (45k-1).
 */
final class PlatformAdminEndpointException extends BrixException {

    private static final long serialVersionUID = 1L;

    /** The endpoints' own stable codes. */
    enum Code implements ErrorCode {

        /**
         * The console's audit query names a time that cannot be read, or a range that does not end after it starts,
         * which the platform audit refuses.
         */
        AUDIT_QUERY_INVALID("platform-admin.audit_query_invalid", ErrorCategory.INVALID),
        /**
         * The operation completed, but its platform audit record could not be written. The target owner's change
         * stays; the same call again, under its key, gets the owner's result without a second write and records it.
         */
        AUDIT_WRITE_FAILED("platform-admin.audit_write_failed", ErrorCategory.UNAVAILABLE),
        /** A setup link is wrong, run out or used up: at its check, or when an authenticator's enrollment starts. */
        SETUP_LINK_INVALID("platform-admin.setup_link_invalid", ErrorCategory.INVALID);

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

    PlatformAdminEndpointException(Code code) {
        this(code, null);
    }

    /**
     * Creates the failure.
     *
     * @param code the stable code
     * @param cause what refused the request, kept for the log and never answered (root BRX-RS-ERROR-013)
     */
    PlatformAdminEndpointException(Code code, Throwable cause) {
        super(code, Map.of(), cause);
    }

    /**
     * Returns the code.
     *
     * @return the stable code
     */
    Code code() {
        return (Code) errorCode();
    }
}
