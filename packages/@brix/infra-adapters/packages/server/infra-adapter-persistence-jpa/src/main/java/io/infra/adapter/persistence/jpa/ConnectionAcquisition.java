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

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.sql.SQLTransientConnectionException;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Supplier;

import javax.sql.DataSource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.jdbc.datasource.LazyConnectionDataSourceProxy;

import io.runtime.orchestrator.invocation.ConnectionQuotaException;
import io.runtime.orchestrator.invocation.RunningCall;
import io.runtime.orchestrator.invocation.RunningCall.Entry;

/**
 * How the owner persistence units' Hibernate takes connections from the Host's pool (query design §5.8).
 *
 * <ul>
 *   <li>A connection is taken only when a statement first needs one, so a unit of work that has not touched the
 *   database yet holds none. A handler that calls a query before it writes does not keep a connection idle while the
 *   query's provider takes its own.</li>
 *   <li>A connection is waited for only until the deadline of the unit of work, which is no later than that of the
 *   call it runs in, such as a query's. A pool that stays exhausted fails the call within its deadline, not after the
 *   pool's own timeout.</li>
 *   <li>New work waits while the connections left are needed by work that has already begun, so that callers which
 *   need more than one at once never wait for each other's for ever ({@link ConnectionReserve}).</li>
 *   <li>One endpoint, and one plugin, has only a part of them at once, so that a slow one does not hold up everybody
 *   else ({@link ConnectionQuotas}).</li>
 *   <li>A connection is lent to the call that needs it, and taken back when the call does not end in its time
 *   ({@link CallConnection}).</li>
 * </ul>
 *
 * <p>The unit of work sets the deadline ({@link #within}); Hibernate and the transaction manager do not see it. A
 * wait that the deadline ends is interrupted and fails with {@link SQLTransientConnectionException} (SQL state
 * 08001), which the persistence layer reports as unavailable. A connection asked for only after the deadline is not
 * waited for and fails with {@link SQLTimeoutException}, which the persistence layer reports as a timeout: the time
 * went to something else, and nothing says that the pool or the database is to blame (standard-link plan queue item
 * 41, D272).</p>
 */
public final class ConnectionAcquisition implements AutoCloseable {

    /**
     * Gauge of the threads that wait until their endpoint or their plugin may have one more connection, or until one
     * becomes free that is not kept for work already begun. They have not asked the pool yet, so
     * {@code hikaricp.connections.pending} does not count them.
     */
    public static final String WAITING = "brix.persistence.connections.waiting";

    /** Counter of the calls that got no connection because their endpoint or their plugin had as many as it may. */
    public static final String REFUSED = "brix.persistence.connections.refused";

    /** How often the log says of one endpoint, or another entry, that it was refused. */
    private static final Duration LOG_INTERVAL = Duration.ofSeconds(10);

    private static final Logger log = LoggerFactory.getLogger(ConnectionAcquisition.class);

    private static final String CONNECTION_FAILURE = "08001";

    /** The deadline of the current thread's connection waits, as a {@link System#nanoTime()} value. */
    private static final ThreadLocal<Long> DEADLINE = new ThreadLocal<>();

    private final ScheduledThreadPoolExecutor alarms;
    private final ConcurrentMap<Entry, AtomicLong> refusalLogged = new ConcurrentHashMap<>();
    private volatile ConnectionReserve reserve;
    private volatile Consumer<Entry> refusals = entry -> { };

    /**
     * Creates the acquisition, with one daemon thread that ends waits at their deadline.
     */
    public ConnectionAcquisition() {
        this.alarms = new ScheduledThreadPoolExecutor(1, task -> {
            Thread thread = new Thread(task, "brix-connection-deadline");
            thread.setDaemon(true);
            return thread;
        });
        this.alarms.setRemoveOnCancelPolicy(true);
    }

    /**
     * Returns the data source to give Hibernate in place of the pool.
     *
     * @param pool the Host's connection pool
     * @return a data source that takes a pooled connection for the first statement only, and waits for it no longer
     *     than the current deadline
     */
    public DataSource lazy(DataSource pool) {
        return new LazyConnectionDataSourceProxy(bounded(pool));
    }

    /**
     * Returns the pool with each wait bounded by the current thread's deadline, without the lazy proxy.
     */
    DataSource bounded(DataSource pool) {
        return new Bounded(Objects.requireNonNull(pool, "pool must not be null"));
    }

    /**
     * Keeps connections of the pool for work that starts inside other work, from now on. Set once at startup, before
     * the relays, the consumers and the endpoints begin.
     */
    void keep(ConnectionReserve connections) {
        this.reserve = Objects.requireNonNull(connections, "connections must not be null");
    }

    /**
     * Tells {@code refusals} from now on what asked for each connection that {@link #REFUSED} counts.
     *
     * @param refusals counts them
     */
    public void countRefusals(Consumer<Entry> refusals) {
        this.refusals = Objects.requireNonNull(refusals, "refusals must not be null");
    }

    /**
     * Returns how many threads wait now, as {@link #WAITING} shows it.
     *
     * @return the waiting threads
     */
    public int waiting() {
        ConnectionReserve connections = reserve;
        return connections == null ? 0 : connections.waiting();
    }

    /**
     * Runs {@code work} with connection waits that end {@code timeout} from now, or at an earlier deadline already
     * in force on this thread. What an audit record waits for is bounded by its own time only, not by what is left of
     * the work it tells about.
     *
     * @param timeout how long connections may be waited for
     * @param work the work
     * @param <T> result type
     * @return the work's result
     */
    static <T> T within(Duration timeout, Supplier<T> work) {
        Objects.requireNonNull(timeout, "timeout must not be null");
        Objects.requireNonNull(work, "work must not be null");
        Long outer = DEADLINE.get();
        long deadline = System.nanoTime() + timeout.toNanos();
        DEADLINE.set(outer != null && outer - deadline < 0 && !RunningCall.inAudit() ? outer : deadline);
        try {
            return work.get();
        } finally {
            if (outer == null) {
                DEADLINE.remove();
            } else {
                DEADLINE.set(outer);
            }
        }
    }

    @Override
    public void close() {
        alarms.shutdownNow();
    }

    private Connection acquire(ConnectionSource source) throws SQLException {
        Long deadline = DEADLINE.get();
        long asked = System.nanoTime();
        if (deadline != null && deadline - asked <= 0) {
            throw new SQLTimeoutException("the deadline passed before a connection was asked for");
        }
        boolean given = false;
        RunningCall.waits();
        try {
            Connection connection = lent(source, deadline, asked);
            given = true;
            return connection;
        } finally {
            RunningCall.waited(given);
        }
    }

    /** Waits for a connection and lends it to the call that needs it, with its place in the reserve when there is one. */
    private Connection lent(ConnectionSource source, Long deadline, long asked) throws SQLException {
        ConnectionReserve connections = reserve;
        ConnectionReserve.Place place = null;
        Long end = deadline;
        if (connections != null) {
            long last = deadline != null ? deadline : asked + connections.poolTimeout().toNanos();
            place = enter(connections, last - asked);
            // Without a deadline the pool ends the wait itself, unless part of its time went to waiting for the place.
            end = deadline != null || place.waited() ? Long.valueOf(last) : null;
        }
        Connection pooled = null;
        Connection lent = null;
        try {
            pooled = pooled(source, end);
            lent = CallConnection.lend(source.pool(), pooled, place);
            if (lent == null) {
                throw new SQLTimeoutException("a pooled connection became free only after the deadline of the call");
            }
            return lent;
        } finally {
            if (lent == null) {
                giveBack(pooled, place);
            }
        }
    }

    /** Gives back what was not lent. The place comes back also when the connection turns out to be broken. */
    private static void giveBack(Connection pooled, ConnectionReserve.Place place) throws SQLException {
        try {
            if (pooled != null) {
                pooled.close();
            }
        } finally {
            if (place != null) {
                place.leave();
            }
        }
    }

    private ConnectionReserve.Place enter(ConnectionReserve connections, long nanos) throws SQLException {
        try {
            ConnectionReserve.Place place = connections.enter(nanos);
            if (place == null) {
                throw unavailable(null);
            }
            return place;
        } catch (ConnectionQuotaException refused) {
            tell(refused);
            throw new SQLTransientConnectionException(refused.getMessage(), CONNECTION_FAILURE, refused);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            // The runtime interrupts a call whose time is up, which may come before this wait ends by itself.
            throw RunningCall.over() ? unavailable(interrupted)
                : new SQLException("interrupted while waiting for a pooled connection", interrupted);
        }
    }

    private void tell(ConnectionQuotaException refused) {
        Entry entry = refused.entry();
        refusals.accept(entry);
        long now = System.nanoTime();
        AtomicLong logged = refusalLogged.computeIfAbsent(entry, first -> new AtomicLong(now - LOG_INTERVAL.toNanos()));
        long last = logged.get();
        if (now - last >= LOG_INTERVAL.toNanos() && logged.compareAndSet(last, now)) {
            log.warn("event=connection_pool.quota_used_up module={} kind={} entry={} limited={} limit={}", entry.module(),
                entry.kind(), entry.id(), refused.limited(), refused.limit());
        }
    }

    /** Takes a connection from the pool, waiting until {@code end} at most, or as long as the pool itself waits. */
    private Connection pooled(ConnectionSource source, Long end) throws SQLException {
        if (end == null) {
            return source.connection();
        }
        Wait wait = new Wait(Thread.currentThread());
        ScheduledFuture<?> alarm = alarms.schedule(wait::end, end - System.nanoTime(), TimeUnit.NANOSECONDS);
        try {
            return source.connection();
        } catch (SQLException failure) {
            if (wait.ended() || RunningCall.over()) {
                throw unavailable(failure);
            }
            throw failure;
        } finally {
            alarm.cancel(false);
            wait.finish();
        }
    }

    private static SQLTransientConnectionException unavailable(Exception cause) {
        return new SQLTransientConnectionException(
            "no pooled connection became free before the deadline", CONNECTION_FAILURE, cause);
    }

    /** Where a connection comes from: a pool, and how it is asked. */
    private record ConnectionSource(DataSource pool, SqlSupplier asked) {

        Connection connection() throws SQLException {
            return asked.get();
        }
    }

    @FunctionalInterface
    private interface SqlSupplier {

        Connection get() throws SQLException;
    }

    /** The pool, with each wait bounded by the current thread's deadline. */
    private final class Bounded extends DelegatingDataSource {

        Bounded(DataSource pool) {
            super(pool);
        }

        @Override
        public Connection getConnection() throws SQLException {
            DataSource pool = obtainTargetDataSource();
            return acquire(new ConnectionSource(pool, pool::getConnection));
        }

        @Override
        public Connection getConnection(String username, String password) throws SQLException {
            DataSource pool = obtainTargetDataSource();
            return acquire(new ConnectionSource(pool, () -> pool.getConnection(username, password)));
        }
    }

    /**
     * One wait for a connection. The alarm interrupts the waiting thread only while it still waits, and the thread
     * clears an interrupt the alarm caused once it stops waiting, so the interrupt never outlives the wait. The runtime
     * may have interrupted the thread too, because its call's time is up: that interrupt stays.
     */
    private static final class Wait {

        private final Thread waiter;
        private boolean waiting = true;
        private boolean ended;

        Wait(Thread waiter) {
            this.waiter = waiter;
        }

        synchronized void end() {
            if (waiting) {
                ended = true;
                waiter.interrupt();
            }
        }

        synchronized boolean ended() {
            return ended;
        }

        synchronized void finish() {
            waiting = false;
            if (ended) {
                Thread.interrupted();
                RunningCall.interruptAgain();
            }
        }
    }
}
