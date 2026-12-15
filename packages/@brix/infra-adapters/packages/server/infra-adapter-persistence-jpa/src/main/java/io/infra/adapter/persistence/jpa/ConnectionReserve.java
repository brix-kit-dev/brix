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
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Keeps connections of the pool for work that starts inside other work, so that callers never wait for each other's
 * connections for ever (query design §5.8 item 6; standard-link plan queue item 43, D275).
 *
 * <p>A unit of work keeps its connection while it calls another owner, whose unit of work needs one of its own (root
 * BRX-RS-MESSAGE-008, DATA-029). When as many callers as the pool has connections each hold one and ask for a second,
 * nobody gets one and nobody gives one back, which the database cannot see. So every connection is asked for with a
 * number: how many connections it leaves for work that may start inside the asker's.</p>
 * <ul>
 *   <li>Work of a thread that holds none yet, such as a request, a delivery or a relay's round, leaves one for
 *   another owner's write, one for each of the reads that can be open inside each other, and one for an audit record.
 *   The reads are the longest chain of queries the active manifests declare, or one where there is none: an owner also
 *   reads through internal contracts, which no manifest counts.</li>
 *   <li>Another owner's write inside it leaves one fewer, and another owner's read only what the reads inside it and
 *   an audit record need, always fewer than a write.</li>
 *   <li>An audit record that a custodian of the runtime inserts leaves none: nothing starts inside it.</li>
 * </ul>
 * <p>Who leaves fewer goes first: what has begun ends before more begins. Of two that leave as many, a thread that runs
 * may go before one that waits and has to wake first, as in the pool itself. A connection handed to a thread that sleeps
 * is idle until that one runs, which cost a third of the answers when 60 callers came to 20 connections.</p>
 *
 * <p>The numbers fall from one connection of a thread to its next, and of the connections that leave {@code n} or more,
 * never more than the pool's size less {@code n} are in use. So of the threads that hold one, the one whose last leaves
 * the fewest always gets its next, and all it can still wait for is a row that another transaction of the same owner
 * has locked. What that one starts leaves fewer still, so it gets its connections too or waits for a row itself, and a
 * cycle of such waits the database sees and ends. This holds while an owner that others call to write does not itself
 * call a third owner to write; a unit of work that is nested deeper than the numbers cover is logged once.</p>
 *
 * <p>There is no lock. Every connection comes by here twice, and with more threads than processors a lock's holder is
 * taken off its processor now and then while all the others queue up behind it: with one, 150 callers got a fifth fewer
 * answers.</p>
 */
final class ConnectionReserve {

    /**
     * How the names of the transactions start in which a custodian of the runtime inserts an audit record (root
     * BRX-RS-DATA-045).
     */
    static final String CUSTODIAN = "brix-custodian:";

    private static final Logger log = LoggerFactory.getLogger(ConnectionReserve.class);
    private static final int NONE_HELD = Integer.MAX_VALUE;

    private final int poolSize;
    private final int leftByNewWork;
    private final Duration poolTimeout;
    /** By number {@code n}: the connections in use that leave {@code n} or more. Every change is a new array. */
    private final AtomicReference<int[]> inUse;
    /** By number: the threads that wait for a connection that leaves it, the first to come first. */
    private final List<Queue<Thread>> waiting = new ArrayList<>();
    private final ThreadLocal<Held> held = ThreadLocal.withInitial(Held::new);
    private final Set<String> notCovered = ConcurrentHashMap.newKeySet();

    /**
     * Creates the reserve of one pool.
     *
     * @param poolSize the most connections the pool opens, at least {@link #smallestPool}
     * @param poolTimeout how long the pool lets a thread wait for a connection
     * @param queryChain the longest chain of queries the active manifests declare, 0 when no plugin consumes one
     */
    ConnectionReserve(int poolSize, Duration poolTimeout, int queryChain) {
        if (poolSize < smallestPool(queryChain)) {
            throw new IllegalArgumentException("a pool of " + poolSize + " has no connection to keep");
        }
        this.poolSize = poolSize;
        this.leftByNewWork = leftByNewWork(queryChain);
        this.poolTimeout = poolTimeout;
        this.inUse = new AtomicReference<>(new int[leftByNewWork + 1]);
        for (int left = 0; left <= leftByNewWork; left++) {
            waiting.add(new ConcurrentLinkedQueue<>());
        }
    }

    /**
     * How many connections new work leaves: one for another owner's write, the reads inside it (the chain of queries, or
     * one through a contract) and one for an audit record.
     */
    static int leftByNewWork(int queryChain) {
        return Math.max(1, queryChain) + 2;
    }

    /** The smallest pool in which one request fits with everything that may start inside it. */
    static int smallestPool(int queryChain) {
        return leftByNewWork(queryChain) + 1;
    }

    /** How long the pool itself lets a thread wait for a connection. */
    Duration poolTimeout() {
        return poolTimeout;
    }

    /** How many threads wait here for a connection now. */
    int waiting() {
        return waiting.stream().mapToInt(Queue::size).sum();
    }

    /**
     * Waits until the current thread may ask the pool for a connection. A thread that was interrupted before still gets
     * one that is free.
     *
     * @param nanos how long to wait
     * @return the connection's place, or {@code null} when there was none in that time
     * @throws InterruptedException when the thread is interrupted while it waits
     */
    Place enter(long nanos) throws InterruptedException {
        Held holder = held.get();
        int left = left(holder.lowest());
        boolean waited = !goesOn(left);
        if (waited && !goesOnWithin(nanos, left)) {
            return null;
        }
        holder.add(left);
        return new Place(holder, left, waited);
    }

    /** How many connections the one the current transaction asks for leaves to others. */
    private int left(int leftByTheLast) {
        String transaction = TransactionSynchronizationManager.getCurrentTransactionName();
        if (transaction != null && transaction.startsWith(CUSTODIAN)) {
            return 0;
        }
        if (leftByTheLast == NONE_HELD) {
            return leftByNewWork;
        }
        boolean read = TransactionSynchronizationManager.isCurrentTransactionReadOnly();
        boolean covered = read ? leftByTheLast > 1 : leftByTheLast == leftByNewWork;
        if (!covered && notCovered.add(String.valueOf(transaction))) {
            log.warn("event=connection_pool.nesting_not_covered transaction={} reason=a unit of work started deeper inside "
                + "others than connections are kept for, so callers can wait for each other until their deadlines",
                transaction);
        }
        // A read never leaves as many as a write: the writes that wait for a row must not take what its holder reads on.
        return Math.max(1, Math.min(read ? leftByNewWork - 2 : leftByNewWork - 1, leftByTheLast - 1));
    }

    /** Takes one that leaves this many, unless too few would be left to whoever needs fewer, or one of those waits. */
    private boolean goesOn(int left) {
        int[] now = inUse.get();
        while (room(now, left) > 0 && waiting.subList(0, left).stream().allMatch(Queue::isEmpty)) {
            if (inUse.compareAndSet(now, changed(now, left, 1))) {
                return true;
            }
            now = inUse.get();
        }
        return false;
    }

    /** Waits in line until the thread goes on, and says whether it was in time. */
    private boolean goesOnWithin(long nanos, int left) throws InterruptedException {
        long end = System.nanoTime() + nanos;
        Queue<Thread> line = waiting.get(left);
        line.add(Thread.currentThread());
        try {
            // Asks again before it sleeps: who gave a connection back before the thread was in line did not wake it.
            while (!goesOn(left)) {
                long remaining = end - System.nanoTime();
                if (remaining <= 0) {
                    return false;
                }
                LockSupport.parkNanos(this, remaining);
                if (Thread.interrupted()) {
                    throw new InterruptedException();
                }
            }
            return true;
        } finally {
            line.remove(Thread.currentThread());
            wakeNext();
        }
    }

    /**
     * Wakes as many of those who go on next as there is room for. Whoever gives a connection back does so, and whoever
     * leaves a line, also who was woken and gave up, so nobody sleeps while there is a connection for them.
     */
    private void wakeNext() {
        for (int left = 0; left <= leftByNewWork; left++) {
            Queue<Thread> line = waiting.get(left);
            if (!line.isEmpty()) {
                line.stream().limit(Math.max(0, room(inUse.get(), left))).forEach(LockSupport::unpark);
                return;
            }
        }
    }

    /** How many more connections that leave this many there is room for, 0 or less when there is none. */
    private int room(int[] now, int left) {
        int room = poolSize;
        for (int fewer = 0; fewer <= left; fewer++) {
            room = Math.min(room, poolSize - fewer - now[fewer]);
        }
        return room;
    }

    private static int[] changed(int[] now, int left, int change) {
        int[] changed = now.clone();
        for (int fewer = 0; fewer <= left; fewer++) {
            changed[fewer] += change;
        }
        return changed;
    }

    /** What one connection holds of the reserve, from before the pool is asked for it until it is closed. */
    final class Place {

        private final Held holder;
        private final int left;
        private final boolean waited;
        private final AtomicBoolean given = new AtomicBoolean(true);

        private Place(Held holder, int left, boolean waited) {
            this.holder = holder;
            this.left = left;
            this.waited = waited;
        }

        /** Whether the thread had to wait for it. */
        boolean waited() {
            return waited;
        }

        /** Returns {@code pooled} as a connection that gives this place back once the pool has it again. */
        Connection keptUntilClosed(Connection pooled) {
            return (Connection) Proxy.newProxyInstance(ConnectionReserve.class.getClassLoader(),
                new Class<?>[] {Connection.class}, new Kept(pooled, this));
        }

        /** Gives the place back, once. */
        void leave() {
            if (given.compareAndSet(true, false)) {
                holder.remove(left);
                inUse.updateAndGet(now -> changed(now, left, -1));
                wakeNext();
            }
        }
    }

    /** The numbers of the connections one thread holds. Another thread may close a connection. */
    private static final class Held {

        private final List<Integer> numbers = new ArrayList<>();

        synchronized int lowest() {
            return numbers.stream().mapToInt(Integer::intValue).min().orElse(NONE_HELD);
        }

        synchronized void add(int left) {
            numbers.add(left);
        }

        synchronized void remove(int left) {
            numbers.remove(Integer.valueOf(left));
        }
    }

    /** A pooled connection that gives its place back when it is closed. */
    private record Kept(Connection pooled, Place place) implements InvocationHandler {

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            if ("equals".equals(method.getName())) {
                return proxy == args[0];
            }
            try {
                return method.invoke(pooled, args);
            } catch (InvocationTargetException failure) {
                throw failure.getTargetException();
            } finally {
                if ("close".equals(method.getName())) {
                    place.leave();
                }
            }
        }
    }
}
