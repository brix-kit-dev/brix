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

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.util.concurrent.atomic.AtomicReference;

import javax.sql.DataSource;

import org.postgresql.PGConnection;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.ClassUtils;

import com.zaxxer.hikari.HikariDataSource;

import io.runtime.orchestrator.invocation.LentConnection;
import io.runtime.orchestrator.invocation.Loan;
import io.runtime.orchestrator.invocation.RunningCall;

/**
 * A pooled connection as Hibernate has it: lent to the call that runs, which the runtime takes it back from when the call
 * does not end in its time (waits and connections design §2, D386), and with its place in the {@link ConnectionReserve}.
 *
 * <p>Until then every method goes to the pooled connection. Once it is taken back it is closed for whoever still has it:
 * its transaction rolls back with it, nothing more is read, written or committed on it, and closing it does nothing. The
 * thread that has it may be blocked in one of its statements then, so nothing here waits for that thread.</p>
 */
final class CallConnection implements InvocationHandler, LentConnection {

    private static final Logger log = LoggerFactory.getLogger(CallConnection.class);

    private static final boolean HIKARI_PRESENT =
        ClassUtils.isPresent("com.zaxxer.hikari.HikariDataSource", CallConnection.class.getClassLoader());
    private static final boolean POSTGRESQL_PRESENT =
        ClassUtils.isPresent("org.postgresql.PGConnection", CallConnection.class.getClassLoader());

    /** How long the runtime waits for a connection to be broken off, which takes no time unless something holds it. */
    private static final long BREAKS_WITHIN_MS = 1000;

    private enum State { LENT, GIVEN_BACK, TAKEN_BACK }

    private final AtomicReference<State> state = new AtomicReference<>(State.LENT);
    private final DataSource pool;
    private final Connection pooled;
    /** What it holds of the reserve, or {@code null} without one. */
    private final ConnectionReserve.Place place;
    private Loan loan;

    private CallConnection(DataSource pool, Connection pooled, ConnectionReserve.Place place) {
        this.pool = pool;
        this.pooled = pooled;
        this.place = place;
    }

    /**
     * Lends {@code pooled} to the call the current transaction runs for.
     *
     * @param pool the pool it is from
     * @param pooled the connection
     * @param place its place in the reserve, which goes back with it, or {@code null}
     * @return the connection for the call, or {@code null} when the call's time is up
     */
    static Connection lend(DataSource pool, Connection pooled, ConnectionReserve.Place place) {
        CallConnection lent = new CallConnection(pool, pooled, place);
        OwnerTransactionScope transaction = OwnerTransactionScope.current();
        lent.loan = RunningCall.lend(transaction == null ? RunningCall.borrower() : transaction.borrower(), lent);
        return lent.loan == null ? null : (Connection) Proxy.newProxyInstance(CallConnection.class.getClassLoader(),
            new Class<?>[] {Connection.class}, lent);
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] arguments) throws Throwable {
        boolean plain = arguments == null;
        switch (method.getName()) {
            case "equals":
                return proxy == arguments[0];
            case "hashCode":
                return System.identityHashCode(proxy);
            case "toString":
                return "lent " + pooled;
            case "close":
                giveBack();
                return null;
            case "isClosed":
                return isTakenBack() || pooled.isClosed();
            case "commit":
                commit();
                return null;
            case "rollback":
                if (plain && isTakenBack()) {
                    return null;
                }
                break;
            default:
                break;
        }
        if (isTakenBack()) {
            throw tooLate();
        }
        try {
            return method.invoke(pooled, arguments);
        } catch (InvocationTargetException failure) {
            throw failure.getTargetException();
        }
    }

    /**
     * Commits, unless the call's time is up. The transaction is rolled back here then, and not left to the caller:
     * switching the connection back to auto-commit would commit it.
     */
    private void commit() throws SQLException {
        if (!loan.commits()) {
            if (!isTakenBack()) {
                pooled.rollback();
            }
            throw tooLate();
        }
        boolean succeeded = false;
        try {
            pooled.commit();
            succeeded = true;
        } finally {
            loan.committed(succeeded);
        }
    }

    private void giveBack() throws SQLException {
        if (state.compareAndSet(State.LENT, State.GIVEN_BACK)) {
            loan.returned();
            try {
                pooled.close();
            } finally {
                leavePlace();
            }
        }
    }

    @Override
    public boolean takeBack() {
        return state.compareAndSet(State.LENT, State.TAKEN_BACK);
    }

    @Override
    public void cancelStatement() {
        if (POSTGRESQL_PRESENT) {
            PostgresqlStatements.cancel(pooled);
        }
    }

    @Override
    public void end() {
        try {
            // This ends what the thread is at in the driver, whatever it is, and the transaction with it. The pool alone
            // would say goodbye to the database first, to one connection after the other, and never get past one that the
            // database reads nothing from any more.
            pooled.abort(CallConnection::breakOff);
        } catch (SQLException failure) {
            log.warn("event=connection.not_broken_off reason={}", failure.toString());
        } finally {
            leavePool();
        }
    }

    /**
     * Runs what breaks a connection off, on a thread of its own: a TLS connection waits for what is being sent on it first,
     * for ever on a socket that the host's own factory made, and the pool must not. When there is no thread to be had it
     * runs here.
     */
    private static void breakOff(Runnable breaking) {
        Thread thread = new Thread(breaking, "brix-call-break-off");
        thread.setDaemon(true);
        try {
            thread.start();
            thread.join(BREAKS_WITHIN_MS);
        } catch (OutOfMemoryError noThread) {
            breaking.run();
        } catch (InterruptedException nobodyDoes) {
            Thread.currentThread().interrupt();
        }
    }

    private void leavePool() {
        try {
            if (!HIKARI_PRESENT || !HikariPools.evict(pool, pooled)) {
                pooled.close();
            }
        } catch (SQLException failure) {
            log.warn("event=connection.not_ended reason={}", failure.toString());
        } finally {
            leavePlace();
        }
    }

    private boolean isTakenBack() {
        return state.get() == State.TAKEN_BACK;
    }

    private void leavePlace() {
        if (place != null) {
            place.leave();
        }
    }

    private static SQLTimeoutException tooLate() {
        return new SQLTimeoutException("the deadline of the call passed, so its database connection was taken back");
    }

    /** Kept apart so that this class loads without the PostgreSQL driver on the class path. */
    private static final class PostgresqlStatements {

        /** Cancels what the connection runs, over another connection to the server: the driver allows that while it runs. */
        static void cancel(Connection pooled) {
            try {
                if (pooled.isWrapperFor(PGConnection.class)) {
                    pooled.unwrap(PGConnection.class).cancelQuery();
                }
            } catch (SQLException failure) {
                log.warn("event=connection.statement_not_cancelled reason={}", failure.toString());
            }
        }
    }

    /** Kept apart so that this class loads without HikariCP on the class path. */
    private static final class HikariPools {

        /** Has the pool do without the connection, which another thread may be using, and open a new one in its place. */
        static boolean evict(DataSource pool, Connection pooled) throws SQLException {
            if (!pooled.getClass().getName().startsWith("com.zaxxer.hikari.")
                    || !pool.isWrapperFor(HikariDataSource.class)) {
                return false;
            }
            pool.unwrap(HikariDataSource.class).evictConnection(pooled);
            return true;
        }
    }
}
