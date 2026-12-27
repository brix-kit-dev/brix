/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.runtime.sdk.capability;

import java.util.Map;

import io.runtime.sdk.annotation.Since;
import io.runtime.sdk.error.BrixException;
import io.runtime.sdk.error.ErrorCategory;
import io.runtime.sdk.error.ErrorCode;

/**
 * Persistence Capability Failure
 *
 * <p>Stable error codes for {@link PersistenceCapability} and {@link UnitOfWork} (root blueprint
 * BRX-RS-DATA-042). The persistence adapter translates ORM, JDBC and database failures into these
 * codes so that plugins never depend on vendor exception types or SQL states. Safe parameters never
 * carry entity field values, SQL text or other data that could contain personal information.</p>
 *
 * <p>Each code declares its category, which sets the status an endpoint answers and whether a command handler that
 * fails with it rejects its command (root BRX-RS-MANIFEST-022, BRX-RS-MESSAGE-030; standard-link plan L7.3, queue item
 * 35, D220-D222). A write reaches the database when the unit of work flushes, at its commit unless the handler flushes
 * first: a constraint that refuses it at the commit fails the call after the handler returned. A command handler that
 * wants a duplicate or a missing entity to reject its command flushes ({@code saveAndFlush}) or checks first; found at
 * the commit, either is tried again (D223).</p>
 *
 * @author Runtime SDK Team
 * @since 3.3.0
 */
@Since("3.3.0")
public class PersistenceCapabilityException extends BrixException {

    /**
     * Stable persistence error codes, each with its category.
     */
    public enum Code implements ErrorCode {
        /**
         * A versioned entity was modified concurrently: another write to the same row came first. Tried again, the
         * same request may succeed ({@link ErrorCategory#ABORTED}, D221).
         */
        OPTIMISTIC_LOCK_CONFLICT("persistence.optimistic_lock_conflict", ErrorCategory.ABORTED),
        /** A unique constraint rejected the write: a duplicate, refused again until the state changes. */
        UNIQUE_CONSTRAINT_VIOLATION("persistence.unique_constraint_violation", ErrorCategory.CONFLICT),
        /**
         * A foreign key, check or not-null constraint rejected the write, or a row that the platform writes for the
         * plugin was there already, such as an event published twice. The platform cannot tell a caller's mistake
         * from a plugin's that did not check its input, so it is {@link ErrorCategory#INTERNAL}: a plugin that wants
         * to tell its caller checks first and throws a code of its own (D222).
         */
        DATA_INTEGRITY_VIOLATION("persistence.data_integrity_violation", ErrorCategory.INTERNAL),
        /**
         * A pessimistic lock could not be acquired within the configured bound, or the database broke a deadlock:
         * another write held the row ({@link ErrorCategory#ABORTED}, D221).
         */
        LOCK_TIMEOUT("persistence.lock_timeout", ErrorCategory.ABORTED),
        /**
         * A statement or the unit of work exceeded its deadline, or the time of the call was up when the unit of work
         * was to begin or to commit.
         */
        TIMEOUT("persistence.timeout", ErrorCategory.DEADLINE_EXCEEDED),
        /** A referenced entity does not exist. */
        ENTITY_NOT_FOUND("persistence.entity_not_found", ErrorCategory.NOT_FOUND),
        /** The database cannot be reached or refused the connection. */
        UNAVAILABLE("persistence.unavailable", ErrorCategory.UNAVAILABLE),
        /**
         * Repository access happened outside a unit of work of the repository's owner, or a statement of the ORM
         * outside every owner's: a defect.
         */
        UNIT_OF_WORK_MISSING("persistence.unit_of_work_missing", ErrorCategory.INTERNAL),
        /** A write was attempted inside a read-only scope: a defect. */
        READ_ONLY_VIOLATION("persistence.read_only_violation", ErrorCategory.INTERNAL),
        /** Tenant data was reached without a tenant scope bound by the runtime (root BRX-RS-DATA-040): a defect. */
        TENANT_SCOPE_REQUIRED("persistence.tenant_scope_required", ErrorCategory.INTERNAL),
        /**
         * A statement or a write left the tenant scope bound to the unit of work, or reached a table that its owner
         * does not map: a defect of the statement, not a denial, which would tell the caller that the row exists.
         */
        TENANT_SCOPE_VIOLATION("persistence.tenant_scope_violation", ErrorCategory.INTERNAL),
        /** The requested repository violates the owner boundary or the persistence API whitelist: a defect. */
        REPOSITORY_REJECTED("persistence.repository_rejected", ErrorCategory.INTERNAL),
        /** Any other persistence failure. */
        FAILURE("persistence.failure", ErrorCategory.INTERNAL);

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
     * Creates a persistence failure.
     *
     * @param errorCode stable error code
     * @param safeParameters parameters approved for logs and error envelopes
     * @param cause underlying failure, kept for diagnostics only
     */
    public PersistenceCapabilityException(Code errorCode, Map<String, String> safeParameters, Throwable cause) {
        super(errorCode, safeParameters, cause);
    }

    /**
     * Creates a persistence failure without an underlying cause.
     *
     * @param errorCode stable error code
     * @param safeParameters parameters approved for logs and error envelopes
     */
    public PersistenceCapabilityException(Code errorCode, Map<String, String> safeParameters) {
        this(errorCode, safeParameters, null);
    }

    /**
     * Returns the typed persistence error code.
     *
     * @return the error code
     */
    public Code code() {
        return (Code) errorCode();
    }
}
