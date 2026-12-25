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
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import io.infra.adapter.persistence.jpa.ConnectionReserve.Place;
import io.runtime.orchestrator.invocation.RunningCall;

/**
 * Who is let on to a pooled connection, and who waits (query design §5.8 item 6; standard-link plan queue item 43,
 * D275). Each {@link Caller} is a thread of the host, and asks as the transaction it is in does.
 */
class ConnectionReserveTest {

    private final List<Caller> callers = new ArrayList<>();

    @AfterEach
    void stop() {
        callers.forEach(caller -> caller.thread.shutdownNow());
    }

    @Test
    void oneRequestFitsTheSmallestPoolWithEverythingThatMayStartInsideIt() throws Exception {
        // A request, another owner's write, the two queries a chain of two has, and an audit record.
        ConnectionReserve reserve = reserve(ConnectionReserve.smallestPool(2), 2);
        Caller request = caller(reserve);
        Caller other = caller(reserve);

        List<Place> held = new ArrayList<>();
        for (Asks asks : List.of(Asks.WRITE, Asks.WRITE, Asks.READ, Asks.READ, Asks.AUDIT)) {
            held.add(request.gets(asks));
        }

        assertEquals(5, held.size());
        assertTrue(held.stream().noneMatch(Place::waited));
        assertTrue(other.isRefused(Asks.WRITE), "no connection is left for a second request");
        held.forEach(Place::leave);
        other.gets(Asks.WRITE);
    }

    @Test
    void newWorkWaitsWhileTheConnectionsLeftAreKeptForWorkThatHasBegun() throws Exception {
        ConnectionReserve reserve = reserve(6, 0);
        List<Caller> begun = List.of(caller(reserve), caller(reserve), caller(reserve));
        List<Place> first = new ArrayList<>();
        for (Caller caller : begun) {
            first.add(caller.gets(Asks.WRITE));
        }

        Future<Place> newcomer = caller(reserve).asks(Asks.WRITE);
        awaitWaiting(reserve, 1);

        // Each of the three gets its second connection, and the audit record inside it, one after the other.
        for (Caller caller : begun) {
            Place nested = caller.gets(Asks.WRITE);
            Place audit = caller.gets(Asks.AUDIT);
            audit.leave();
            nested.leave();
        }
        assertEquals(1, reserve.waiting());

        first.get(1).leave();
        assertTrue(newcomer.get(10, TimeUnit.SECONDS).waited());
        assertEquals(0, reserve.waiting());
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1})
    void writesThatWaitForARowDoNotKeepTheRowsHolderFromWhatItReads(int queryChain) throws Exception {
        // The holder's transaction is the owner's that the others call. It holds one connection and they hold two, so
        // whoever counts only how many a thread holds gives them the connection the holder's read needs, and waits for
        // ever: they for the holder's row, the holder for a connection. It reads by a query, or, on a host where no
        // plugin consumes one, through another owner's internal contract.
        ConnectionReserve reserve = reserve(6, queryChain);
        Caller holder = caller(reserve);
        Caller first = caller(reserve);
        Caller second = caller(reserve);
        holder.gets(Asks.WRITE);
        first.gets(Asks.WRITE);
        second.gets(Asks.WRITE);

        first.gets(Asks.WRITE);
        assertTrue(second.isRefused(Asks.WRITE), "the next connection is kept for reads");

        holder.gets(Asks.READ);
        holder.gets(Asks.AUDIT);
    }

    @Test
    void whatHasBegunIsServedBeforeNewWorkThatCameFirst() throws Exception {
        ConnectionReserve reserve = reserve(6, 0);
        Caller begun = caller(reserve);
        begun.gets(Asks.WRITE);
        List<Place> audits = audits(reserve, 5);
        Future<Place> newcomer = caller(reserve).asks(Asks.WRITE);
        awaitWaiting(reserve, 1);
        Future<Place> nested = begun.asks(Asks.READ);
        awaitWaiting(reserve, 2);

        // Both fit now, one at a time: what ends soonest gives its connections back soonest.
        audits.get(0).leave();

        assertTrue(nested.get(10, TimeUnit.SECONDS).waited());
        assertEquals(1, reserve.waiting());
        audits.get(1).leave();
        assertTrue(newcomer.get(10, TimeUnit.SECONDS).waited());
    }

    @Test
    void newWorkThatWaitsGoesOnInTheOrderItCame() throws Exception {
        ConnectionReserve reserve = reserve(4, 0);
        Place first = caller(reserve).gets(Asks.WRITE);
        Future<Place> second = caller(reserve).asks(Asks.WRITE);
        awaitWaiting(reserve, 1);
        Future<Place> third = caller(reserve).asks(Asks.WRITE);
        awaitWaiting(reserve, 2);

        first.leave();

        Place goesOn = second.get(10, TimeUnit.SECONDS);
        assertEquals(1, reserve.waiting());
        goesOn.leave();
        assertNotNull(third.get(10, TimeUnit.SECONDS));
    }

    @Test
    void aThreadThatRunsMayGoBeforeNewWorkThatHasToWakeFirst() throws Exception {
        // As in the pool itself: a connection handed to a thread that sleeps is idle until that one runs. Who is woken may
        // be the faster one now and then, but not every time.
        int wentFirst = 0;
        for (int round = 0; round < 20; round++) {
            ConnectionReserve reserve = reserve(4, 0);
            Caller running = caller(reserve);
            Place held = running.gets(Asks.WRITE);
            Future<Place> waits = caller(reserve).asks(Asks.WRITE);
            awaitWaiting(reserve, 1);

            Place next = running.givesBackAndAsks(held, Asks.WRITE);

            if (next != null) {
                wentFirst++;
                next.leave();
            }
            assertNotNull(waits.get(10, TimeUnit.SECONDS), "who was overtaken goes on next");
        }
        assertTrue(wentFirst > 0);
    }

    @Test
    void newWorkNeverGoesBeforeWaitingWorkThatHasBegun() throws Exception {
        for (int round = 0; round < 20; round++) {
            ConnectionReserve reserve = reserve(6, 0);
            Caller begun = caller(reserve);
            begun.gets(Asks.WRITE);
            audits(reserve, 4);
            Caller running = caller(reserve);
            Place audit = running.gets(Asks.AUDIT);
            Future<Place> nested = begun.asks(Asks.READ);
            awaitWaiting(reserve, 1);

            // There is a connection for new work now, but also somebody who waits and leaves fewer.
            assertNull(running.givesBackAndAsks(audit, Asks.WRITE));

            assertNotNull(nested.get(10, TimeUnit.SECONDS));
        }
    }

    @Test
    void twoConnectionsThatComeBackAtOnceLetTwoGoOn() throws Exception {
        for (int round = 0; round < 20; round++) {
            ConnectionReserve reserve = reserve(5, 0);
            List<Place> held = List.of(caller(reserve).gets(Asks.WRITE), caller(reserve).gets(Asks.WRITE));
            List<Future<Place>> waits = List.of(caller(reserve).asks(Asks.WRITE), caller(reserve).asks(Asks.WRITE));
            awaitWaiting(reserve, 2);

            // The first that is woken has not gone on yet when the second connection comes back.
            held.forEach(Place::leave);

            for (Future<Place> place : waits) {
                assertNotNull(place.get(5, TimeUnit.SECONDS));
            }
        }
    }

    @Test
    void whoGoesOnWakesWhoLeavesMoreWhenThereIsRoomForBoth() throws Exception {
        for (int round = 0; round < 20; round++) {
            ConnectionReserve reserve = reserve(6, 0);
            Caller begun = caller(reserve);
            begun.gets(Asks.WRITE);
            List<Place> audits = audits(reserve, 5);
            Future<Place> nested = begun.asks(Asks.READ);
            awaitWaiting(reserve, 1);
            Future<Place> newcomer = caller(reserve).asks(Asks.WRITE);
            awaitWaiting(reserve, 2);

            // They all come back before the one that leaves fewer has gone on, and the other may not go before it.
            audits.forEach(Place::leave);

            assertNotNull(nested.get(5, TimeUnit.SECONDS));
            assertNotNull(newcomer.get(5, TimeUnit.SECONDS));
        }
    }

    @Test
    void aWakeUpThatMeetsAnInterruptedThreadGoesToTheNextOne() throws Exception {
        for (int round = 0; round < 20; round++) {
            ConnectionReserve reserve = reserve(4, 0);
            Place held = caller(reserve).gets(Asks.WRITE);
            Caller interrupted = caller(reserve);
            Future<Place> first = interrupted.asks(Asks.WRITE);
            awaitWaiting(reserve, 1);
            Future<Place> second = caller(reserve).asks(Asks.WRITE);
            awaitWaiting(reserve, 2);

            // The connection comes back before the first one has left the line, and wakes it in vain.
            interrupted.thread.shutdownNow();
            held.leave();

            ExecutionException failure = assertThrows(ExecutionException.class, () -> first.get(10, TimeUnit.SECONDS));
            assertInstanceOf(InterruptedException.class, failure.getCause());
            assertNotNull(second.get(5, TimeUnit.SECONDS));
        }
    }

    @Test
    void anAuditRecordNeedsNoMoreThanAFreeConnection() throws Exception {
        ConnectionReserve reserve = reserve(4, 0);
        caller(reserve).gets(Asks.WRITE);

        assertTrue(caller(reserve).isRefused(Asks.WRITE));
        audits(reserve, 3);
        assertTrue(caller(reserve).isRefused(Asks.AUDIT));
    }

    @Test
    void aPlaceIsGivenBackOnceHoweverOftenItsConnectionIsClosed() throws Exception {
        ConnectionReserve reserve = reserve(4, 0);
        Place place = caller(reserve).gets(Asks.WRITE);

        place.leave();
        place.leave();

        caller(reserve).gets(Asks.WRITE);
        assertTrue(caller(reserve).isRefused(Asks.WRITE));
    }

    @Test
    void aConnectionClosedOnAnotherThreadNoLongerCountsForTheOneThatTookIt() throws Exception {
        ConnectionReserve reserve = reserve(4, 0);
        Caller caller = caller(reserve);

        caller.gets(Asks.WRITE).leave();

        // The caller's next connection is new work again, and not the second of work that has begun.
        caller.gets(Asks.WRITE);
        assertTrue(caller(reserve).isRefused(Asks.WRITE));
    }

    @Test
    void whoNoLongerWaitsIsNotServed() throws Exception {
        ConnectionReserve reserve = reserve(4, 0);
        List<Place> audits = audits(reserve, 4);

        long started = System.nanoTime();
        assertNull(caller(reserve).asks(Asks.WRITE, Duration.ofMillis(300)).get(10, TimeUnit.SECONDS));
        assertTrue(System.nanoTime() - started >= Duration.ofMillis(300).toNanos());
        assertEquals(0, reserve.waiting());

        audits.forEach(Place::leave);
        caller(reserve).gets(Asks.WRITE);
    }

    @Test
    void whoIsInterruptedIsNotServed() throws Exception {
        ConnectionReserve reserve = reserve(4, 0);
        List<Place> audits = audits(reserve, 4);
        Caller interrupted = caller(reserve);
        Future<Place> waits = interrupted.asks(Asks.WRITE);
        awaitWaiting(reserve, 1);

        interrupted.thread.shutdownNow();

        ExecutionException failure = assertThrows(ExecutionException.class, () -> waits.get(10, TimeUnit.SECONDS));
        assertInstanceOf(InterruptedException.class, failure.getCause());
        assertEquals(0, reserve.waiting());
        audits.forEach(Place::leave);
        caller(reserve).gets(Asks.WRITE);
    }

    @Test
    void aThreadInterruptedBeforeGetsAConnectionThatIsFree() throws Exception {
        // As HikariCP gives it one: a delivery that is being stopped still gives back what it has claimed.
        ConnectionReserve reserve = reserve(4, 0);

        Place place = caller(reserve).thread.submit(() -> {
            Thread.currentThread().interrupt();
            try {
                return reserve.enter(0);
            } finally {
                assertTrue(Thread.interrupted());
            }
        }).get(10, TimeUnit.SECONDS);

        assertNotNull(place);
    }

    @Test
    void workNestedDeeperThanConnectionsAreKeptForIsLoggedOnce() throws Exception {
        Logger logger = (Logger) LoggerFactory.getLogger(ConnectionReserve.class);
        ListAppender<ILoggingEvent> logged = new ListAppender<>();
        logged.start();
        logger.addAppender(logged);
        try {
            ConnectionReserve reserve = reserve(8, 1);
            Caller planned = caller(reserve);
            for (Asks asks : List.of(Asks.WRITE, Asks.WRITE, Asks.READ, Asks.AUDIT)) {
                planned.gets(asks);
            }
            assertEquals(List.of(), logged.list);

            // An owner that others call to write calls a third one to write; a read inside the last one of the chain.
            for (int time = 0; time < 2; time++) {
                Caller deeper = caller(reserve);
                List<Place> held = List.of(deeper.gets(Asks.WRITE), deeper.gets(Asks.WRITE), deeper.gets(Asks.WRITE),
                    deeper.gets(Asks.READ));
                held.forEach(Place::leave);
            }

            assertEquals(List.of("brix-owner:any", "brix-owner:any:read-only"), logged.list.stream()
                .map(ILoggingEvent::getFormattedMessage)
                .filter(line -> line.startsWith("event=connection_pool.nesting_not_covered transaction="))
                .map(line -> line.split(" ")[1].substring("transaction=".length()))
                .toList());
        } finally {
            logger.detachAppender(logged);
        }
    }

    @Test
    void aPoolTooSmallForOneRequestHasNothingToKeep() {
        // A request, another owner's write, what it reads through a query or a contract, and an audit record.
        assertEquals(4, ConnectionReserve.smallestPool(0));
        assertEquals(4, ConnectionReserve.smallestPool(1));
        assertThrows(IllegalArgumentException.class, () -> reserve(3, 1));
    }

    private static ConnectionReserve reserve(int poolSize, int queryChain) {
        return new ConnectionReserve(poolSize, Duration.ofSeconds(30), queryChain);
    }

    private List<Place> audits(ConnectionReserve reserve, int records) throws Exception {
        List<Place> audits = new ArrayList<>();
        for (int record = 0; record < records; record++) {
            audits.add(caller(reserve).gets(Asks.AUDIT));
        }
        return audits;
    }

    private Caller caller(ConnectionReserve reserve) {
        Caller caller = new Caller(reserve);
        callers.add(caller);
        return caller;
    }

    /** Waits until this many sleep in the reserve: who is in line and awake still goes on without being woken. */
    private void awaitWaiting(ConnectionReserve reserve, int threads) throws InterruptedException {
        awaitThat(threads + " wait", () -> callers.stream().filter(caller -> caller.sleepsIn(reserve)).count() == threads);
        assertEquals(threads, reserve.waiting());
    }

    private static void awaitThat(String what, BooleanSupplier holds) throws InterruptedException {
        long end = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (!holds.getAsBoolean()) {
            assertTrue(System.nanoTime() < end, () -> "not in time: " + what);
            Thread.sleep(1);
        }
    }

    /** The transactions that ask for connections. */
    private enum Asks {

        WRITE("brix-owner:any", false),
        READ("brix-owner:any:read-only", true),
        AUDIT("brix-custodian:runtime.any", false);

        private final String transaction;
        private final boolean readOnly;

        Asks(String transaction, boolean readOnly) {
            this.transaction = transaction;
            this.readOnly = readOnly;
        }
    }

    /** One thread of the host. What it asks for while it holds a connection starts inside what it does with that one. */
    private static final class Caller {

        private final ExecutorService thread = Executors.newSingleThreadExecutor(task -> this.worker = new Thread(task));
        private final ConnectionReserve reserve;
        private volatile Thread worker;

        Caller(ConnectionReserve reserve) {
            this.reserve = reserve;
        }

        Place gets(Asks asks) throws Exception {
            Place place = asks(asks, Duration.ZERO).get(10, TimeUnit.SECONDS);
            assertNotNull(place, () -> "no connection for " + asks);
            return place;
        }

        boolean sleepsIn(ConnectionReserve reserve) {
            return worker != null && LockSupport.getBlocker(worker) == reserve;
        }

        boolean isRefused(Asks asks) throws Exception {
            return asks(asks, Duration.ZERO).get(10, TimeUnit.SECONDS) == null;
        }

        Future<Place> asks(Asks asks) {
            return asks(asks, Duration.ofSeconds(10));
        }

        Future<Place> asks(Asks asks, Duration wait) {
            return thread.submit(() -> enter(asks, wait));
        }

        /** Gives one back and asks for another at once, without waiting for it. */
        Place givesBackAndAsks(Place held, Asks asks) throws Exception {
            return thread.submit(() -> {
                held.leave();
                return enter(asks, Duration.ZERO);
            }).get(10, TimeUnit.SECONDS);
        }

        private Place enter(Asks asks, Duration wait) throws Exception {
            TransactionSynchronizationManager.setCurrentTransactionName(asks.transaction);
            TransactionSynchronizationManager.setCurrentTransactionReadOnly(asks.readOnly);
            Callable<Place> enters = () -> reserve.enter(wait.toNanos());
            try {
                return asks == Asks.AUDIT ? inAnAudit(enters) : enters.call();
            } finally {
                TransactionSynchronizationManager.clear();
            }
        }

        private static Place inAnAudit(Callable<Place> enters) {
            return RunningCall.audit(() -> {
                try {
                    return enters.call();
                } catch (Exception failure) {
                    throw new IllegalStateException(failure);
                }
            });
        }
    }
}
