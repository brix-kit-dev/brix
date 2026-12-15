/*
 * Copyright 2026 Brix Authors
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
package io.infra.adapter.persistence.jpa;

/**
 * Why a write of the platform's own failed: the policy audit's record ({@link JdbcPolicyAuditWriter}) and a command's
 * outbox row ({@link OwnerCommandBus}) carry it as the {@code reason} of their error, a fixed token and never the
 * failure's message (root BRX-RS-ERROR-013). An endpoint answers {@value #UNAVAILABLE} 503 and {@value #TIMEOUT} 504;
 * the others are the platform's defects, 500 (standard-link plan queue item 38, D229).
 *
 * <p>{@link PersistenceFailureTranslator} judges the failure, as it judges a repository's and a unit of work's, so a
 * database out of reach is answered 503 whichever of them met it. A list of failure types kept here missed the one a
 * unit of work's first statement gets from a pool that has no connection to give (queue item 42, D273).</p>
 */
final class WriteFailureReasons {

    /** A constraint refused the row. */
    static final String INTEGRITY = "integrity";

    /** The statement or the transaction ran out of time. */
    static final String TIMEOUT = "timeout";

    /** The database was out of reach: no connection was given, the connection broke, or no transaction could begin. */
    static final String UNAVAILABLE = "unavailable";

    /** Anything else. */
    static final String FAILURE = "failure";

    private WriteFailureReasons() {
    }

    /**
     * Returns the reason of a failed write.
     *
     * @param failure what the write threw
     * @return one of the reasons above
     */
    static String of(RuntimeException failure) {
        return switch (PersistenceFailureTranslator.codeOf(failure)) {
            case UNIQUE_CONSTRAINT_VIOLATION, DATA_INTEGRITY_VIOLATION -> INTEGRITY;
            case TIMEOUT -> TIMEOUT;
            case UNAVAILABLE -> UNAVAILABLE;
            default -> FAILURE;
        };
    }
}
