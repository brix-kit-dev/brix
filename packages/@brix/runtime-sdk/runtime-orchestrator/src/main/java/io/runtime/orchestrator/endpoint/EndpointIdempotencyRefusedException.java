/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.endpoint;

import java.util.Map;

import io.runtime.sdk.error.BrixException;
import io.runtime.sdk.error.ErrorCategory;
import io.runtime.sdk.error.ErrorCode;

/**
 * The Dispatcher refused a call to an endpoint that replays its results because of its {@code Idempotency-Key} (root
 * BRX-RS-MANIFEST-018, MANIFEST-022; idempotency design §5.4, D75): it names no usable key, another call with the key
 * has not finished, or an earlier call holds the key with other content.
 *
 * <p>The refusal is the Dispatcher's own, so it answers at its own status, 400, 409 and 422, not at that of its
 * category (root BRX-RS-ERROR-019 item 3). It is a {@link BrixException} whose codes declare their categories because
 * a refusal of a write that goes through an internal contract ({@link ContractWrites}) comes out through the handler,
 * and what the handler's plugin records of it, such as an audit row, reads the code there (standard-link plan queue
 * item 39, 39b, D264). The codes and statuses are those of 3.2.0.</p>
 *
 * @author Runtime SDK Team
 * @since 3.3.0
 */
public final class EndpointIdempotencyRefusedException extends BrixException {

    private static final long serialVersionUID = 1L;

    /** The refusals, each with its category. */
    public enum Code implements ErrorCode {
        /**
         * The call names no key, or a key that is not 1 to 128 visible ASCII characters ({@link ErrorCategory#INVALID};
         * answered 400).
         */
        KEY_REQUIRED("endpoint.idempotency_key_required", ErrorCategory.INVALID),
        /** Another call with the key has not finished ({@link ErrorCategory#ABORTED}; answered 409). */
        IN_PROGRESS("endpoint.idempotency_in_progress", ErrorCategory.ABORTED),
        /** An earlier call holds the key with other content ({@link ErrorCategory#CONFLICT}; answered 422). */
        CONFLICT("endpoint.idempotency_conflict", ErrorCategory.CONFLICT);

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

    private final Code code;

    /**
     * Creates the refusal.
     *
     * @param code why the call was refused
     */
    public EndpointIdempotencyRefusedException(Code code) {
        super(code, Map.of(), null);
        this.code = code;
    }

    /**
     * Returns why the call was refused.
     *
     * @return the code
     */
    public Code code() {
        return code;
    }
}
