/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.sdk.query;

import java.util.Map;
import java.util.regex.Pattern;

import io.runtime.sdk.annotation.Since;
import io.runtime.sdk.error.BrixException;
import io.runtime.sdk.error.ErrorCategory;
import io.runtime.sdk.error.ErrorCode;

/**
 * A typed query could not be answered (root BRX-RS-MESSAGE-007, ERROR-008, ERROR-012).
 *
 * <p>Finding nothing is not a failure: a query that may find nothing returns {@code Optional.empty()}. Every
 * failure has its own stable code, so a missing provider, a passed deadline or an open circuit never looks like
 * an empty result (ERROR-009).</p>
 *
 * <p>A provider throws one itself only for a request it cannot answer, through {@link #invalidRequest(String)};
 * every other failure is classified by the runtime.</p>
 *
 * <p>Each code declares its category, which sets the status an endpoint answers and whether a command handler that
 * fails with it rejects its own command (root BRX-RS-MANIFEST-022, BRX-RS-MESSAGE-030; standard-link plan queue item
 * 38, D225-D228). An endpoint answers {@link Code#PROVIDER_FAILED} at its category's status with
 * {@code platform.unknown}, never the code: the provider's failure is its own (ERROR-010). Only when the reason is
 * {@code transient}, the provider's database out of reach or a lock not free in time, does it answer 503 with the
 * code, so the caller knows it may try again (D229). A request the provider
 * cannot answer is the calling plugin's defect, which the end caller cannot fix ({@link ErrorCategory#INTERNAL},
 * D226); a command handler that is refused access rejects its command (D228).</p>
 *
 * @author Runtime SDK Team
 * @since 3.3.0
 */
@Since("3.3.0")
public final class BrixQueryException extends BrixException {

    private static final long serialVersionUID = 1L;

    private static final Pattern REASON = Pattern.compile("[a-z][a-z0-9-]{0,63}");

    /** Stable query error codes, each with its category. */
    public enum Code implements ErrorCode {
        /**
         * No plugin on this host provides the query, or its provider has stopped ({@code PROVIDER_MISSING};
         * {@link ErrorCategory#UNAVAILABLE}).
         */
        PROVIDER_MISSING("query.provider_missing", ErrorCategory.UNAVAILABLE),
        /** The provider's access policy refused the caller, its user or its scope ({@link ErrorCategory#DENIED}). */
        ACCESS_DENIED("query.access_denied", ErrorCategory.DENIED),
        /**
         * The request does not satisfy the query's contract: the calling plugin's defect
         * ({@link ErrorCategory#INTERNAL}, D226).
         */
        INVALID_REQUEST("query.invalid_request", ErrorCategory.INTERNAL),
        /** The deadline passed before or while the provider answered ({@link ErrorCategory#DEADLINE_EXCEEDED}). */
        DEADLINE_EXCEEDED("query.deadline_exceeded", ErrorCategory.DEADLINE_EXCEEDED),
        /**
         * The call was not admitted: no capacity, the host is draining, no admitted call, or nested too deep
         * ({@link ErrorCategory#UNAVAILABLE}).
         */
        REJECTED("query.rejected", ErrorCategory.UNAVAILABLE),
        /** The circuit breaker of this caller and query is open ({@link ErrorCategory#UNAVAILABLE}). */
        CIRCUIT_OPEN("query.circuit_open", ErrorCategory.UNAVAILABLE),
        /**
         * The provider answered with something other than the contract's result type
         * ({@link ErrorCategory#INTERNAL}).
         */
        SERIALIZATION_FAILED("query.serialization_failed", ErrorCategory.INTERNAL),
        /**
         * The provider failed, or could not reach its data for now ({@link ErrorCategory#INTERNAL}); the reason is
         * {@code transient} for the latter, which an endpoint answers 503, and {@code provider} otherwise.
         */
        PROVIDER_FAILED("query.provider_failed", ErrorCategory.INTERNAL);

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
     * Creates the failure.
     *
     * @param code stable code
     * @param safeParameters non-sensitive parameters: the query type and a reason from a fixed set
     * @param cause internal cause, kept for logs only
     */
    public BrixQueryException(Code code, Map<String, String> safeParameters, Throwable cause) {
        super(code, safeParameters, cause);
        this.code = code;
    }

    /**
     * Creates the failure a provider throws for a request it cannot answer.
     *
     * @param reason a fixed, non-sensitive token such as {@code order-id-malformed}; never a value from the request
     * @return the failure, with code {@link Code#INVALID_REQUEST}
     */
    public static BrixQueryException invalidRequest(String reason) {
        if (reason == null || !REASON.matcher(reason).matches()) {
            throw new IllegalArgumentException("reason must be a short lower-case token: " + reason);
        }
        return new BrixQueryException(Code.INVALID_REQUEST, Map.of("reason", reason), null);
    }

    /**
     * Returns the stable code.
     *
     * @return the code
     */
    public Code code() {
        return code;
    }

    /**
     * Returns whether this failure has the given code.
     *
     * @param expected the code to compare with
     * @return {@code true} when the codes are the same
     */
    public boolean is(Code expected) {
        return code == expected;
    }
}
