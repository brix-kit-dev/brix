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

import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.TransactionTimedOutException;

/**
 * Why a write of the platform's own failed: the policy audit's record ({@link JdbcPolicyAuditWriter}) and a command's
 * outbox row ({@link OwnerCommandBus}) carry it as the {@code reason} of their error, a fixed token and never the
 * failure's message (root BRX-RS-ERROR-013). An endpoint answers {@value #UNAVAILABLE} 503 and {@value #TIMEOUT} 504;
 * the others are the platform's defects, 500 (standard-link plan queue item 38, D229).
 */
final class WriteFailureReasons {

    /** A constraint refused the row. */
    static final String INTEGRITY = "integrity";

    /** The statement or the transaction ran out of time. */
    static final String TIMEOUT = "timeout";

    /** The database could not be reached, or no transaction could be begun on it. */
    static final String UNAVAILABLE = "unavailable";

    /** Anything else. */
    static final String FAILURE = "failure";

    private WriteFailureReasons() {
    }

    /**
     * Returns the reason of a failed write, from the first cause that tells.
     *
     * @param failure what the write threw
     * @return one of the reasons above
     */
    static String of(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof DataIntegrityViolationException) {
                return INTEGRITY;
            }
            if (cause instanceof QueryTimeoutException || cause instanceof TransactionTimedOutException) {
                return TIMEOUT;
            }
            if (cause instanceof DataAccessResourceFailureException || cause instanceof CannotCreateTransactionException) {
                return UNAVAILABLE;
            }
        }
        return FAILURE;
    }
}
