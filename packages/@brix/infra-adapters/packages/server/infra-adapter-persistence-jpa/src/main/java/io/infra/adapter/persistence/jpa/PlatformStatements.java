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

import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

import javax.sql.DataSource;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.TransactionTimedOutException;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import io.runtime.orchestrator.invocation.RunningCall;
import io.runtime.sdk.capability.PersistenceCapabilityException;

/**
 * Runs the platform's own statements in a short transaction of their own: an audit record always, and a command or a
 * command's status when the plugin asks for it outside any unit of work.
 *
 * <p>As a unit of work does, the transaction lasts no longer than the running call has left, and once the call's time is
 * up none begins and none that wrote commits. A statement sent straight to the pool would wait for a connection as long
 * as the pool lets it, and then still write for a caller that has given up (waits and connections design §3.5,
 * D390).</p>
 */
final class PlatformStatements {

    private static final int SECONDS_ALONE = 30;

    private final PlatformTransactionManager transactionManager;
    private final Duration timeout;
    private final String name;

    /**
     * Creates the runner.
     *
     * @param transactionManager the Host's transaction manager, of the data source the statements use
     * @param timeout the longest a transaction may last
     * @param name the transactions' name
     */
    PlatformStatements(PlatformTransactionManager transactionManager, Duration timeout, String name) {
        this.transactionManager = Objects.requireNonNull(transactionManager, "transactionManager must not be null");
        this.timeout = Objects.requireNonNull(timeout, "timeout must not be null");
        this.name = Objects.requireNonNull(name, "name must not be null");
    }

    /**
     * Returns what the platform's own statements run on. In a transaction that has a timeout they have what is left of it.
     * Outside one, as a clean-up and a task's claim are, the database ends a statement after 30 seconds. It could wait for a
     * locked table longer than the host waits for an answer, and the database would go on with it after the host had given
     * the connection up, and with one more after every new try.
     */
    static JdbcTemplate on(DataSource dataSource) {
        JdbcTemplate jdbc = new JdbcTemplate(Objects.requireNonNull(dataSource, "dataSource must not be null"));
        jdbc.setQueryTimeout(SECONDS_ALONE);
        return jdbc;
    }

    /** Runs {@code statements} in a transaction of their own, which suspends the current one. */
    <T> T alone(Supplier<T> statements) {
        return inNewTransaction(false, statements);
    }

    /** Writes in the current transaction, or in one of their own when there is none. */
    <T> T joined(Supplier<T> statements) {
        return joined(false, statements);
    }

    /**
     * Reads for a plugin in the current transaction, or in one of their own when there is none. Then no unit of work
     * translates a failure on its way to the plugin, so this does.
     *
     * @param ownerId the owner of the rows, which the failure names
     */
    <T> T read(String ownerId, Supplier<T> statements) {
        try {
            return joined(true, statements);
        } catch (DataAccessException | TransactionException failure) {
            throw new PersistenceCapabilityException(PersistenceFailureTranslator.codeOf(failure),
                Map.of("owner", ownerId), failure);
        }
    }

    private <T> T joined(boolean readOnly, Supplier<T> statements) {
        return TransactionSynchronizationManager.isActualTransactionActive()
            ? statements.get()
            : inNewTransaction(readOnly, statements);
    }

    private <T> T inNewTransaction(boolean readOnly, Supplier<T> statements) {
        Duration left = RunningCall.timeFor(timeout);
        if (left.isZero()) {
            throw timeIsUp();
        }
        return ConnectionAcquisition.within(left, () -> OwnerUnitOfWork
            .newTransactions(transactionManager, left, readOnly, name).execute(status -> {
                T result = statements.get();
                if (!readOnly && RunningCall.over()) {
                    throw timeIsUp();
                }
                return result;
            }));
    }

    private TransactionTimedOutException timeIsUp() {
        return new TransactionTimedOutException(name + ": the time of the call is up");
    }
}
