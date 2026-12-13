/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.samples.e2e;

import java.util.Map;

import io.runtime.sdk.error.BrixException;
import io.runtime.sdk.error.ErrorCategory;
import io.runtime.sdk.error.ErrorCode;

/**
 * The sample operational module's expected failures: a {@code BrixException} whose code names the module and declares
 * its category, so that the runtime answers each by its category, as it answers a plugin's (root BRX-RS-MANIFEST-021,
 * BRX-RS-ERROR-018, BRX-RS-ERROR-019; standard-link plan queue item 39, 39f). The caller gets the code; what refused
 * stays the cause, for the log.
 */
final class SampleOperationsEndpointException extends BrixException {

    private static final long serialVersionUID = 1L;

    /** The module's stable codes. */
    enum Code implements ErrorCode {
        /** sample-orders has no such order for the tenant. */
        ORDER_NOT_FOUND("sample-operations.order_not_found", ErrorCategory.NOT_FOUND),
        /** sample-orders refused the change: it would leave the order outside the quantities it may have. */
        ORDER_QUANTITY_INVALID("sample-operations.order_quantity_invalid", ErrorCategory.CONFLICT),
        /**
         * sample-orders committed the change, but the module could not record it. The change stays; the same call
         * again, under its key, gets the owner's result without a second write.
         */
        AUDIT_WRITE_FAILED("sample-operations.audit_write_failed", ErrorCategory.UNAVAILABLE);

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

    SampleOperationsEndpointException(Code code) {
        this(code, null);
    }

    /**
     * Creates the failure.
     *
     * @param code the stable code
     * @param cause what refused the request, kept for the log and never answered (root BRX-RS-ERROR-013)
     */
    SampleOperationsEndpointException(Code code, Throwable cause) {
        super(code, Map.of(), cause);
    }
}
