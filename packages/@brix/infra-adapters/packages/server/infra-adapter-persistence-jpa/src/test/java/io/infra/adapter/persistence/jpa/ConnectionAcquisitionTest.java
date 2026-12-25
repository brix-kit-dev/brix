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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.PrintWriter;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.SQLTimeoutException;
import java.sql.SQLTransientConnectionException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.logging.Logger;

import javax.sql.DataSource;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import io.runtime.orchestrator.invocation.ConnectionQuotaException;
import io.runtime.orchestrator.invocation.RunningCall;
import io.runtime.orchestrator.invocation.RuntimeInvocation;
import io.runtime.orchestrator.invocation.RuntimeInvocations;
import io.runtime.sdk.plugin.AccessDecision;
import io.runtime.sdk.plugin.CallerIdentity;
import io.runtime.sdk.plugin.CancellationSignal;
import io.runtime.sdk.plugin.InvocationScope;

/**
 * Connection waits bounded by the current deadline, and connections taken only for the first statement (query design
 * §5.8 items 2 and 3). A wait that the deadline ends and a connection asked for only after it fail differently
 * (standard-link plan queue item 41, D272). What a wait for a connection that is not kept for work already begun looks
 * like from outside (§5.8 item 6, queue item 43, D275); who waits is {@link ConnectionReserveTest}'s.
 */
class ConnectionAcquisitionTest {

    private final ConnectionAcquisition acquisition = new ConnectionAcquisition();
    private final ExecutorService threads = Executors.newCachedThreadPool();

    @AfterEach
    void close() {
        threads.shutdownNow();
        acquisition.close();
        Thread.interrupted();
    }

    @Test
    void withoutADeadlineTheWaitIsThePoolsOwn() throws SQLException {
        FakePool pool = new FakePool();

        acquisition.bounded(pool).getConnection().close();

        assertEquals(1, pool.requests.get());
        assertEquals(1, pool.closed.get());
    }

    @Test
    void aFreeConnectionIsTakenWithinTheDeadline() throws Exception {
        FakePool pool = new FakePool();

        ConnectionAcquisition.within(Duration.ofSeconds(5), () -> take(pool)).close();

        assertEquals(1, pool.requests.get());
        assertEquals(1, pool.closed.get());
        assertFalse(Thread.currentThread().isInterrupted());
    }

    @Test
    void aWaitForAnExhaustedPoolEndsAtTheDeadline() {
        FakePool pool = new FakePool();
        pool.exhausted = true;
        long started = System.nanoTime();

        SQLException failure = failureWithin(Duration.ofMillis(500), pool);

        long waited = Duration.ofNanos(System.nanoTime() - started).toMillis();
        assertInstanceOf(SQLTransientConnectionException.class, failure);
        assertEquals("08001", failure.getSQLState());
        assertTrue(waited >= 450 && waited < 5_000, "waited " + waited + " ms");
        assertFalse(Thread.currentThread().isInterrupted(), "the interrupt that ended the wait does not outlive it");
    }

    @Test
    void aConnectionAskedForAfterTheDeadlineIsATimeoutWithoutWaiting() {
        // The pool is not asked, so nothing says that it, or the database, is to blame: not even an SQL state does.
        for (boolean exhausted : new boolean[] {false, true}) {
            FakePool pool = new FakePool();
            pool.exhausted = exhausted;

            SQLException failure = failureWithin(Duration.ZERO, pool);

            assertInstanceOf(SQLTimeoutException.class, failure);
            assertNull(failure.getSQLState());
            assertEquals(0, pool.requests.get());
        }
    }

    @Test
    void aDeadlineThatHasPassedOutsideRefusesTheConnectionInside() {
        // As another owner's unit of work, begun after the endpoint's or the delivery's deadline, asks for its first.
        FakePool pool = new FakePool();

        WrappedSqlException thrown = assertThrows(WrappedSqlException.class,
            () -> ConnectionAcquisition.within(Duration.ZERO,
                () -> ConnectionAcquisition.within(Duration.ofSeconds(30), () -> take(pool))));

        assertInstanceOf(SQLTimeoutException.class, thrown.getCause());
        assertEquals(0, pool.requests.get());
    }

    @Test
    void theEarlierOfTwoDeadlinesBoundsTheWait() {
        FakePool pool = new FakePool();
        pool.exhausted = true;
        long started = System.nanoTime();

        WrappedSqlException thrown = assertThrows(WrappedSqlException.class,
            () -> ConnectionAcquisition.within(Duration.ofMillis(500),
                () -> ConnectionAcquisition.within(Duration.ofSeconds(30), () -> take(pool))));

        assertInstanceOf(SQLTransientConnectionException.class, thrown.getCause());
        assertTrue(Duration.ofNanos(System.nanoTime() - started).toMillis() < 5_000);
    }

    @Test
    void aFailureThePoolReportsItselfIsPassedOn() {
        FakePool pool = new FakePool();
        pool.failure = new SQLException("connection refused", "08006");

        assertSame(pool.failure, failureWithin(Duration.ofSeconds(5), pool));
    }

    @Test
    void theLazyDataSourceTakesAPooledConnectionOnlyForTheFirstStatement() throws SQLException {
        FakePool pool = new FakePool();
        DataSource lazy = acquisition.lazy(pool);
        // The first connection the proxy hands out reads the pool's default auto-commit and isolation, once.
        lazy.getConnection().close();
        int before = pool.requests.get();

        try (Connection connection = lazy.getConnection()) {
            connection.setAutoCommit(false);
            connection.setReadOnly(true);
            assertEquals(before, pool.requests.get(), "no pooled connection before a statement");

            connection.createStatement();
            assertEquals(before + 1, pool.requests.get());
        }
    }

    @Test
    void newWorkWaitsForAConnectionThatIsNotKeptOnlyUntilItsDeadline() throws Exception {
        FakePool pool = new FakePool();
        acquisition.keep(new ConnectionReserve(4, Duration.ofSeconds(30), 0));
        Connection taken = onAnotherThread(() -> take(pool));
        long started = System.nanoTime();

        SQLException failure = failureWithin(Duration.ofMillis(500), pool);

        long waited = Duration.ofNanos(System.nanoTime() - started).toMillis();
        assertInstanceOf(SQLTransientConnectionException.class, failure);
        assertEquals("08001", failure.getSQLState());
        assertTrue(waited >= 450 && waited < 5_000, "waited " + waited + " ms");
        assertEquals(1, pool.requests.get(), "the pool is asked only once there is a connection to take");

        taken.close();
        ConnectionAcquisition.within(Duration.ofSeconds(5), () -> take(pool));
    }

    @Test
    void withoutADeadlineThePoolsOwnTimeoutBoundsBothWaits() throws Exception {
        // The place comes after 300 ms, and then the pool has no connection: 600 ms in all, not 300 and 600 more.
        FakePool pool = new FakePool();
        acquisition.keep(new ConnectionReserve(4, Duration.ofMillis(600), 0));
        Connection taken = onAnotherThread(() -> take(pool));
        pool.exhausted = true;
        Thread closing = new Thread(() -> {
            try {
                Thread.sleep(300);
                taken.close();
            } catch (InterruptedException | SQLException unexpected) {
                throw new IllegalStateException(unexpected);
            }
        });
        long started = System.nanoTime();
        closing.start();

        WrappedSqlException thrown = assertThrows(WrappedSqlException.class, () -> take(pool));

        long waited = Duration.ofNanos(System.nanoTime() - started).toMillis();
        assertInstanceOf(SQLTransientConnectionException.class, thrown.getCause());
        assertEquals(2, pool.requests.get());
        assertTrue(waited >= 550 && waited < 5_000, "waited " + waited + " ms");
        assertFalse(Thread.currentThread().isInterrupted());
        closing.join();
    }

    @Test
    void aConnectionThePoolDoesNotGiveKeepsNobodyWaiting() throws Exception {
        FakePool pool = new FakePool();
        acquisition.keep(new ConnectionReserve(4, Duration.ofSeconds(30), 0));
        pool.failure = new SQLException("connection refused", "08006");

        assertSame(pool.failure, failureWithin(Duration.ofSeconds(5), pool));

        pool.failure = null;
        onAnotherThread(() -> ConnectionAcquisition.within(Duration.ofSeconds(5), () -> take(pool)));
    }

    @Test
    void anInterruptedWaitFailsAndStaysInterrupted() throws Exception {
        FakePool pool = new FakePool();
        acquisition.keep(new ConnectionReserve(4, Duration.ofSeconds(30), 0));
        onAnotherThread(() -> take(pool));
        Thread.currentThread().interrupt();

        SQLException failure = failureWithin(Duration.ofSeconds(5), pool);

        assertTrue(Thread.interrupted());
        assertInstanceOf(InterruptedException.class, failure.getCause());
        assertEquals(1, pool.requests.get());
    }

    @Test
    void aWaitThatTheRuntimeInterruptsFirstEndsLikeOneThatEndsByItself() throws Exception {
        // A call's time is up, and that of its wait for a connection as well. Whichever is noticed first, there was none to
        // be had. Here the wait has a while longer.
        for (boolean reserved : new boolean[] {false, true}) {
            FakePool pool = new FakePool();
            pool.exhausted = !reserved;
            if (reserved) {
                acquisition.keep(new ConnectionReserve(4, Duration.ofSeconds(30), 0));
                onAnotherThread(() -> take(pool));
            }
            AtomicReference<SQLException> failure = new AtomicReference<>();

            inACall(() -> failure.set(failureWithin(Duration.ofSeconds(5), pool)));

            assertInstanceOf(SQLTransientConnectionException.class, failure.get());
            assertEquals("08001", failure.get().getSQLState());
            assertFalse(ConnectionQuotaException.caused(failure.get()));
            assertFalse(Thread.currentThread().isInterrupted());
        }
    }

    @Test
    void whoWaitsForItsQuotaIsCountedAndLoggedAlsoWhenTheRuntimeStopsItFirst() throws Exception {
        FakePool pool = new FakePool();
        // One of the four connections is for new work, so one is all that a plugin may have.
        acquisition.keep(new ConnectionReserve(4, Duration.ofSeconds(30), 0));
        List<RunningCall.Entry> refused = new ArrayList<>();
        acquisition.countRefusals(refused::add);
        CountDownLatch taken = new CountDownLatch(1);
        CountDownLatch enough = new CountDownLatch(1);
        Future<?> other = threads.submit(() ->
            inACall(RuntimeInvocation.Kind.EVENT, "slow.v1", Duration.ofSeconds(20), () -> {
                take(pool);
                taken.countDown();
                await(enough);
            }));
        await(taken);
        ch.qos.logback.classic.Logger logger =
            (ch.qos.logback.classic.Logger) LoggerFactory.getLogger(ConnectionAcquisition.class);
        ListAppender<ILoggingEvent> logged = new ListAppender<>();
        logged.start();
        logger.addAppender(logged);
        List<SQLException> failures = new ArrayList<>();
        try {
            for (String entry : List.of("slow.v1", "slow.v1", "other.v1")) {
                // It may wait for five seconds, and its time is up long before.
                inACall(RuntimeInvocation.Kind.EVENT, entry, Duration.ofMillis(200),
                    () -> failures.add(failureWithin(Duration.ofSeconds(5), pool)));
            }
        } finally {
            logger.detachAppender(logged);
            enough.countDown();
        }

        assertTrue(failures.stream().allMatch(ConnectionQuotaException::caused), failures::toString);
        assertTrue(failures.stream().allMatch(failure -> "08001".equals(failure.getSQLState())), failures::toString);
        assertEquals(List.of("slow.v1", "slow.v1", "other.v1"), refused.stream().map(RunningCall.Entry::id).toList());
        // Once in ten seconds for each entry.
        assertEquals(List.of("event=connection_pool.quota_used_up module=owner-a kind=event entry=slow.v1 "
                + "limited=messages-and-tasks limit=1", "event=connection_pool.quota_used_up module=owner-a kind=event "
                + "entry=other.v1 limited=messages-and-tasks limit=1"),
            logged.list.stream().map(ILoggingEvent::getFormattedMessage).toList());
        other.get(10, TimeUnit.SECONDS);
        assertFalse(Thread.currentThread().isInterrupted());
    }

    @Test
    void whoGetsNoConnectionLeavesItsQuotaToTheNext() throws Exception {
        FakePool pool = new FakePool();
        acquisition.keep(new ConnectionReserve(4, Duration.ofSeconds(30), 0));
        Connection relay = onAnotherThread(() -> take(pool));
        for (int each = 0; each < 3; each++) {
            // It has its quota, and waits for the connection that the relay has.
            inACall(() -> assertFalse(ConnectionQuotaException.caused(failureWithin(Duration.ofSeconds(5), pool))));
        }
        relay.close();

        inACall(() -> take(pool));
    }

    @Test
    void aConnectionThatComesTooLateAndIsBrokenGivesItsPlaceBackAllTheSame() throws Exception {
        FakePool pool = new FakePool();
        acquisition.keep(new ConnectionReserve(4, Duration.ofSeconds(30), 0));
        pool.late = true;
        pool.refusesClose = true;

        inACall(() -> assertSame(pool.refusal, failureWithin(Duration.ofSeconds(5), pool)));

        pool.late = false;
        onAnotherThread(() -> ConnectionAcquisition.within(Duration.ofSeconds(5), () -> take(pool)));
    }

    @Test
    void aLateCallsConnectionThatCannotBeEndedGivesItsPlaceBackAllTheSame() throws Exception {
        FakePool pool = new FakePool();
        acquisition.keep(new ConnectionReserve(4, Duration.ofSeconds(30), 0));
        pool.refusesClose = true;

        inACall(() -> {
            take(pool);
            // The interrupt at the deadline does not end this wait: only the connection does, when it is taken back.
            CompletableFuture.supplyAsync(() -> take(pool), threads).orTimeout(10, TimeUnit.SECONDS).join();
        });

        assertEquals(1, pool.brokenOff.get());
        assertEquals(0, acquisition.waiting());
    }

    @Test
    void aConnectionGivesItsPlaceBackOnceThePoolHasItAgain() throws Exception {
        FakePool pool = new FakePool();
        acquisition.keep(new ConnectionReserve(4, Duration.ofSeconds(30), 0));
        DataSource lazy = acquisition.lazy(pool);
        Connection first = lazy.getConnection();
        first.createStatement();
        assertEquals(1, pool.closed.get(), "the lazy proxy has read the pool's defaults");

        Future<Connection> next = threads.submit(() -> {
            Connection second = lazy.getConnection();
            second.createStatement();
            assertEquals(2, pool.closed.get(), "closed before the next one is let on");
            return second;
        });
        awaitWaiting(1);
        first.close();

        next.get(10, TimeUnit.SECONDS).close();
        assertEquals(0, acquisition.waiting());
        assertEquals(3, pool.closed.get());
    }

    @Test
    void aConnectionThatKeepsAPlaceIsOtherwiseThePools() throws Exception {
        FakePool pool = new FakePool();
        acquisition.keep(new ConnectionReserve(4, Duration.ofSeconds(30), 0));

        Connection connection = acquisition.bounded(pool).getConnection();

        assertTrue(connection.getAutoCommit());
        assertEquals(Connection.TRANSACTION_READ_COMMITTED, connection.getTransactionIsolation());
        assertEquals(connection, connection);
        assertNotEquals(connection, pool.connection);
        pool.refusesClose = true;
        assertSame(pool.refusal, assertThrows(SQLException.class, connection::close), "the driver's exception itself");
        onAnotherThread(() -> ConnectionAcquisition.within(Duration.ofSeconds(5), () -> take(pool)));
    }

    private void awaitWaiting(int waiting) throws InterruptedException {
        long end = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (acquisition.waiting() != waiting) {
            assertTrue(System.nanoTime() < end, "waiting: " + acquisition.waiting());
            Thread.sleep(5);
        }
    }

    /** Another request: it holds its connection while this thread asks for one. */
    private <T> T onAnotherThread(Callable<T> work) throws Exception {
        return threads.submit(work).get(10, TimeUnit.SECONDS);
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(10, TimeUnit.SECONDS));
        } catch (InterruptedException interrupted) {
            throw new IllegalStateException(interrupted);
        }
    }

    /** Runs {@code handler} in a call that has 300 ms. */
    private static void inACall(Runnable handler) {
        inACall(RuntimeInvocation.Kind.HTTP, "test.late.v1", Duration.ofMillis(300), handler);
    }

    private static void inACall(RuntimeInvocation.Kind kind, String entry, Duration time, Runnable handler) {
        RuntimeInvocation call = new RuntimeInvocation(CallerIdentity.service("owner-a"), kind, Set.of(),
            InvocationScope.platform(), AccessDecision.none(), Optional.empty(), Instant.now().plus(time),
            CancellationSignal.none(), 1);
        RuntimeInvocations.watched(call, entry, time, IllegalStateException::new, () -> RunningCall.handle(() -> {
            handler.run();
            return null;
        }));
    }

    private SQLException failureWithin(Duration timeout, FakePool pool) {
        WrappedSqlException thrown = assertThrows(WrappedSqlException.class,
            () -> ConnectionAcquisition.within(timeout, () -> take(pool)));
        return (SQLException) thrown.getCause();
    }

    private Connection take(FakePool pool) {
        try {
            return acquisition.bounded(pool).getConnection();
        } catch (SQLException failure) {
            throw new WrappedSqlException(failure);
        }
    }

    /** Lets a supplier carry the SQL exception, so that the test sees it unwrapped. */
    private static final class WrappedSqlException extends RuntimeException {

        WrappedSqlException(SQLException cause) {
            super(cause);
        }
    }

    /**
     * A pool that hands out one connection, or, when exhausted, waits as HikariCP does until it is interrupted or its
     * own timeout, long after every deadline here, ends the wait.
     */
    private static final class FakePool implements DataSource {

        final AtomicInteger requests = new AtomicInteger();
        final AtomicInteger closed = new AtomicInteger();
        final AtomicInteger brokenOff = new AtomicInteger();
        final SQLException refusal = new SQLException("the connection is broken");
        final Connection connection = connection();
        volatile boolean exhausted;
        /** Whether a connection comes only when the call's time is up. */
        volatile boolean late;
        volatile boolean refusesClose;
        volatile SQLException failure;

        @Override
        public Connection getConnection() throws SQLException {
            requests.incrementAndGet();
            if (failure != null) {
                throw failure;
            }
            if (exhausted) {
                try {
                    new CountDownLatch(1).await(10, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new SQLException("Interrupted during connection acquisition", interrupted);
                }
                throw new SQLTransientConnectionException("the pool's own timeout");
            }
            while (late && !RunningCall.over()) {
                LockSupport.parkNanos(Duration.ofMillis(1).toNanos());
            }
            return connection;
        }

        @Override
        public Connection getConnection(String username, String password) throws SQLException {
            return getConnection();
        }

        @Override
        public PrintWriter getLogWriter() {
            return null;
        }

        @Override
        public void setLogWriter(PrintWriter out) {
        }

        @Override
        public void setLoginTimeout(int seconds) {
        }

        @Override
        public int getLoginTimeout() {
            return 0;
        }

        @Override
        public Logger getParentLogger() throws SQLFeatureNotSupportedException {
            throw new SQLFeatureNotSupportedException();
        }

        @Override
        public <T> T unwrap(Class<T> type) throws SQLException {
            throw new SQLException("not a wrapper");
        }

        @Override
        public boolean isWrapperFor(Class<?> type) {
            return false;
        }

        private Connection connection() {
            Statement statement = (Statement) Proxy.newProxyInstance(Statement.class.getClassLoader(),
                new Class<?>[] {Statement.class}, (proxy, method, args) -> defaultValue(method.getReturnType()));
            return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
                new Class<?>[] {Connection.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getAutoCommit" -> true;
                    case "getTransactionIsolation" -> Connection.TRANSACTION_READ_COMMITTED;
                    case "createStatement" -> statement;
                    case "abort" -> {
                        brokenOff.incrementAndGet();
                        throw refusal;
                    }
                    case "close" -> {
                        if (refusesClose) {
                            throw refusal;
                        }
                        closed.incrementAndGet();
                        yield null;
                    }
                    default -> defaultValue(method.getReturnType());
                });
        }

        private static Object defaultValue(Class<?> type) {
            if (type == boolean.class) {
                return false;
            }
            if (type == int.class) {
                return 0;
            }
            return null;
        }
    }
}
