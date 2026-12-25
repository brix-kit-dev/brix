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
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.stream.Collectors;

import io.runtime.orchestrator.invocation.ConnectionQuotaException;
import io.runtime.orchestrator.invocation.RunningCall;
import io.runtime.orchestrator.invocation.RunningCall.Entry;

/**
 * Keeps one endpoint, and one plugin, from having all connections (root BRX-RS-RESILIENCE-003; waits and connections
 * design §3.4, D389). A call begins only while its endpoint has less than a quarter of the connections for new work, and
 * its plugin, with all its endpoints, messages and tasks, less than half. Before, a single endpoint that took ten seconds
 * had them all, and everybody else waited for it.
 *
 * <ul>
 *   <li>A connection counts for what the host called first ({@link RunningCall#entry()}), whichever module takes it.
 *   Work of the host's own, such as a relay's, the check of a token or an audit record, counts for nobody and has no
 *   limit.</li>
 *   <li>Only a call that holds no connection is held back. One that has begun gets its next one at once, and that counts
 *   too: if it waited for the calls of its own plugin, they could wait for it in the same way, for ever. So when calls
 *   that need several each begin together, a plugin has more than its half until they end.</li>
 *   <li>The messages and tasks of a plugin leave a quarter of its part to its endpoints. They wait for much longer than a
 *   request may, and would have all of it as soon as there are enough of them.</li>
 *   <li>First come, first served, but nobody waits for a call that a limit of its own keeps back.</li>
 *   <li>A request waits a second and is refused then; everything else waits as long as it has time. No more than
 *   {@link #REQUESTS} requests wait at once, as each keeps a thread of the web server from the others. For one more the
 *   plugin that has the most of them gives one up, the last to come: a slow plugin cannot keep the others from
 *   waiting.</li>
 * </ul>
 *
 * <p>There is no lock, for the reason that {@link ConnectionReserve} gives.</p>
 */
final class ConnectionQuotas {

    /** How long a request waits. */
    static final Duration REQUEST_WAITS = Duration.ofSeconds(1);

    /** How many requests of the host wait at once: half of the threads the web server has by default. */
    static final int REQUESTS = 100;

    private final int forPlugin;
    private final int forMessagesAndTasks;
    private final int forEndpoint;
    private final Duration requestWaits;
    private final ConcurrentMap<String, Share> shares = new ConcurrentHashMap<>();
    /** The requests that wait, the first to come first. Every change is a new list. */
    private final AtomicReference<List<Asker>> requests = new AtomicReference<>(List.of());

    /**
     * Creates the quotas of one pool.
     *
     * @param newWork how many of its connections new work may have at once
     * @param requestWaits how long a request waits, {@link #REQUEST_WAITS} but in tests
     */
    ConnectionQuotas(int newWork, Duration requestWaits) {
        this.forPlugin = forPlugin(newWork);
        this.forMessagesAndTasks = forMessagesAndTasks(newWork);
        this.forEndpoint = forEndpoint(newWork);
        this.requestWaits = requestWaits;
    }

    /** How many connections one plugin may have: half of those for new work. */
    static int forPlugin(int newWork) {
        return Math.max(1, newWork / 2);
    }

    /** How many of these its messages and tasks may have together: all but a quarter. */
    static int forMessagesAndTasks(int newWork) {
        return Math.max(1, forPlugin(newWork) - quarter(forPlugin(newWork)));
    }

    /** How many connections one endpoint may have: a quarter of those for new work. */
    static int forEndpoint(int newWork) {
        return Math.max(1, quarter(newWork));
    }

    private static int quarter(int connections) {
        return Math.round(connections / 4f);
    }

    /** How many calls wait here now. */
    int waiting() {
        return shares.values().stream().mapToInt(share -> share.line.size()).sum();
    }

    /**
     * Counts a connection for what the host runs the current thread for, and waits before when that has as many as it may.
     *
     * @param hasBegun whether the thread holds a connection already
     * @param nanos how long the thread may wait
     * @return what is counted, or {@code null} for work of the host's own
     * @throws ConnectionQuotaException when it did not get one in time
     * @throws InterruptedException when the thread is interrupted while it waits, and not because its time is up
     */
    Use enter(boolean hasBegun, long nanos) throws ConnectionQuotaException, InterruptedException {
        Entry entry = RunningCall.entry();
        if (entry == null) {
            return null;
        }
        Share share = shares.get(entry.module());
        if (share == null) {
            share = shares.computeIfAbsent(entry.module(), plugin -> new Share());
        }
        Asker asker = new Asker(Thread.currentThread(), entry);
        if (hasBegun) {
            share.add(asker);
        } else if (!share.goesOn(asker)) {
            wait(share, asker, nanos);
            return new Use(share, asker, true);
        }
        return new Use(share, asker, false);
    }

    private void wait(Share share, Asker asker, long nanos) throws ConnectionQuotaException, InterruptedException {
        if (!asker.entry.isRequest()) {
            share.goOnWithin(nanos, asker);
            return;
        }
        letWait(asker);
        try {
            share.goOnWithin(Math.min(nanos, requestWaits.toNanos()), asker);
        } finally {
            requests.updateAndGet(now -> without(now, asker));
        }
    }

    /** Lets one more request wait. When that makes too many, one of them waits no longer. */
    private void letWait(Asker asker) {
        List<Asker> now;
        List<Asker> then;
        Asker tooMany;
        do {
            now = requests.get();
            then = with(now, asker);
            tooMany = then.size() > REQUESTS ? lastOfTheMost(then) : null;
        } while (!requests.compareAndSet(now, tooMany == null ? then : without(then, tooMany)));
        if (tooMany != null) {
            tooMany.turnedAway = true;
            LockSupport.unpark(tooMany.thread);
        }
    }

    /** The last to come of the endpoint that has the most requests waiting, in the plugin that has the most. */
    private static Asker lastOfTheMost(List<Asker> waiting) {
        Map<String, Long> ofPlugin =
            waiting.stream().collect(Collectors.groupingBy(each -> each.entry.module(), Collectors.counting()));
        Map<Entry, Long> ofEndpoint =
            waiting.stream().collect(Collectors.groupingBy(each -> each.entry, Collectors.counting()));
        Comparator<Asker> byNumber = Comparator.comparing((Asker each) -> ofPlugin.get(each.entry.module()))
            .thenComparing(each -> ofEndpoint.get(each.entry));
        return waiting.stream().reduce((one, later) -> byNumber.compare(one, later) > 0 ? one : later).orElseThrow();
    }

    private static <T> List<T> with(List<T> now, T one) {
        List<T> more = new ArrayList<>(now.size() + 1);
        more.addAll(now);
        more.add(one);
        return more;
    }

    private static <T> List<T> without(List<T> now, T one) {
        List<T> fewer = new ArrayList<>(now);
        fewer.remove(one);
        return fewer;
    }

    /** Who asks for a connection. Two of them are never the same: a thread asks again and again. */
    private static final class Asker {

        private final Thread thread;
        private final Entry entry;
        /** Set when it is one request too many. */
        private volatile boolean turnedAway;

        Asker(Thread thread, Entry entry) {
            this.thread = thread;
            this.entry = entry;
        }
    }

    /** The connections of one plugin. */
    private final class Share {

        /** For each connection, what the host called first. Every change is a new list. */
        private final AtomicReference<List<Entry>> taken = new AtomicReference<>(List.of());
        /** Who waits, the first to come first. */
        private final Queue<Asker> line = new ConcurrentLinkedQueue<>();

        void add(Asker asker) {
            taken.updateAndGet(now -> with(now, asker.entry));
        }

        void remove(Asker asker) {
            taken.updateAndGet(now -> without(now, asker.entry));
            wakeNext();
        }

        /** Takes a connection for {@code asker}, unless it has to wait. */
        boolean goesOn(Asker asker) {
            List<Entry> now = taken.get();
            while (hasRoom(line.isEmpty() ? now : withThoseBefore(asker, now), asker.entry)) {
                if (taken.compareAndSet(now, with(now, asker.entry))) {
                    return true;
                }
                now = taken.get();
            }
            return false;
        }

        /** Waits in line until {@code asker} goes on, which it has to in time. */
        void goOnWithin(long nanos, Asker asker) throws ConnectionQuotaException, InterruptedException {
            long end = System.nanoTime() + nanos;
            line.add(asker);
            try {
                // Asks again before it sleeps: who gave a connection back before it was in line did not wake it.
                while (!goesOn(asker)) {
                    long remaining = end - System.nanoTime();
                    if (remaining <= 0 || asker.turnedAway) {
                        throw refused(asker);
                    }
                    LockSupport.parkNanos(this, remaining);
                    if (Thread.interrupted()) {
                        if (!RunningCall.over()) {
                            throw new InterruptedException();
                        }
                        // The runtime stops a call whose time is up, which may come before this wait ends by itself.
                        Thread.currentThread().interrupt();
                        throw refused(asker);
                    }
                }
            } finally {
                line.remove(asker);
                wakeNext();
            }
        }

        private ConnectionQuotaException refused(Asker asker) {
            Entry entry = asker.entry;
            if (asker.turnedAway) {
                return new ConnectionQuotaException(REQUESTS + " requests of the host waited for a connection already",
                    entry, "host", REQUESTS);
            }
            boolean own = ofItsKind(taken.get(), entry) >= forItsKind(entry);
            String limited = !own ? "plugin" : entry.isRequest() ? "endpoint" : "messages-and-tasks";
            int limit = own ? forItsKind(entry) : forPlugin;
            return new ConnectionQuotaException("no connection in time: limited=" + limited + " limit=" + limit, entry,
                limited, limit);
        }

        /** Wakes those who go on next: whoever gives a connection back does so, and whoever leaves the line. */
        private void wakeNext() {
            List<Entry> then = new ArrayList<>(taken.get());
            for (Asker asker : line) {
                if (hasRoom(then, asker.entry)) {
                    then.add(asker.entry);
                    LockSupport.unpark(asker.thread);
                }
            }
        }

        /** The connections taken once those in line before {@code asker} have gone on who can. */
        private List<Entry> withThoseBefore(Asker asker, List<Entry> now) {
            List<Entry> then = new ArrayList<>(now);
            for (Asker before : line) {
                if (before == asker) {
                    break;
                }
                if (hasRoom(then, before.entry)) {
                    then.add(before.entry);
                }
            }
            return then;
        }

        private boolean hasRoom(List<Entry> now, Entry entry) {
            return now.size() < forPlugin && ofItsKind(now, entry) < forItsKind(entry);
        }

        /** How many of the connections the endpoint has, or all messages and tasks together when it is one of them. */
        private static long ofItsKind(List<Entry> now, Entry entry) {
            return now.stream().filter(each -> entry.isRequest() ? each.equals(entry) : !each.isRequest()).count();
        }

        private int forItsKind(Entry entry) {
            return entry.isRequest() ? forEndpoint : forMessagesAndTasks;
        }
    }

    /** One connection that is counted, from before it is taken until it is given back. */
    static final class Use {

        private final Share share;
        private final Asker asker;
        private final boolean waited;

        private Use(Share share, Asker asker, boolean waited) {
            this.share = share;
            this.asker = asker;
            this.waited = waited;
        }

        /** Whether the thread had to wait for it. */
        boolean waited() {
            return waited;
        }

        /** Counts it no more. The caller sees to it that this happens once. */
        void leave() {
            share.remove(asker);
        }
    }
}
