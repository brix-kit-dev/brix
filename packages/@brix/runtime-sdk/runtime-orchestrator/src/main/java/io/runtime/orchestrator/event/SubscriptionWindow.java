/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.event;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.runtime.orchestrator.invocation.RunningCall;
import io.runtime.orchestrator.outbox.CanonicalOutboxMessage;

/**
 * What one subscription has read on this host and not finished (waits and connections design §3.2, D387).
 *
 * <p>The broker's adapter reads on a thread of its own and runs no handler. It puts what it has read in here, asks which
 * partitions it may read on and which positions to keep, and says which partitions the host is losing. Workers take the
 * messages out, deliver them ({@link SubscriptionDelivery}) and park what cannot be delivered. So a handler that is slow,
 * or never comes back, does not cost the host its place in the group.</p>
 *
 * <ul>
 *   <li>The messages of a partition go one after another: one that failed is tried again, or parked, before the next one
 *   starts (root BRX-RS-MESSAGE-027). One message of the subscription is delivered at a time.</li>
 *   <li>The position of a partition is that of its first unfinished message, so all that lie before it are done. A host
 *   that takes the partition over begins there, and the inbox recognises what was done already (MESSAGE-025).</li>
 *   <li>A partition is read on until {@value #READ_AHEAD} of its messages are here, or its share of the
 *   {@value #MEGABYTES} MB that the subscription may hold on a host.</li>
 *   <li>A message whose handler does not come back is parked, its thread is given up and another one goes on. A
 *   subscription that has given up {@value #GIVES_UP} threads leaves the group on this host, so that a broken handler does
 *   not take one thread after another: other hosts may go on, and the broker keeps what nobody takes. A thread counts until
 *   it is back and an hour has passed.</li>
 *   <li>What comes of a delivery whose partition has moved meanwhile does not count: the message is the next host's.</li>
 *   <li>A host that stood still for longer than the group waits for a member may have lost its partitions without knowing.
 *   It starts nothing and parks nothing until the broker has taken a position from it. A host that only does not reach
 *   the broker goes on with what is here: another host may do the same meanwhile, which the inbox recognises.</li>
 * </ul>
 */
public final class SubscriptionWindow {

    /** How long before a message is parked again that its parking place did not take. */
    public static final Duration PARK_RETRY = Duration.ofSeconds(5);
    /** How many unfinished messages of a partition are kept here; the adapter reads it no further meanwhile. */
    static final int READ_AHEAD = 100;
    /** What the unfinished messages may hold together, as the broker counts it. The partitions share it equally. */
    static final int MEGABYTES = 12;
    /** How many threads a subscription may have given up before this host leaves it to the others. */
    static final int GIVES_UP = 4;
    /** How long a thread that was given up counts at least, also when it is back. */
    static final Duration COUNTS_FOR = Duration.ofHours(1);
    /** How long a worker without work stays. */
    private static final Duration IDLE = Duration.ofMinutes(1);

    private static final Logger log = LoggerFactory.getLogger(SubscriptionWindow.class);

    private final ConsumedSubscription subscription;
    private final SubscriptionDelivery delivery;
    private final Duration standstill;
    private final Clock clock;
    private final ExecutorService workers;

    // This object's monitor guards everything below. Nobody talks to the database or the broker while holding it.
    private final NavigableMap<Integer, Partition> partitions = new TreeMap<>();
    private final List<Turn> givenUp = new ArrayList<>();
    /** What a worker is at, or {@code null}. */
    private Turn turn;
    private int servedLast = -1;
    private boolean stopped;
    private Instant readLast;
    /** Whether the broker has to take a position before anything starts, after a standstill. */
    private boolean unproven;
    /** What escaped a delivery, for the adapter's thread. */
    private Throwable escaped;

    /**
     * Creates the window of a subscription.
     *
     * @param subscription the subscription
     * @param delivery delivers its messages
     * @param standstill how long the broker's group waits for a member it does not hear from
     * @param clock the host's clock
     */
    public SubscriptionWindow(ConsumedSubscription subscription, SubscriptionDelivery delivery, Duration standstill,
            Clock clock) {
        this.subscription = Objects.requireNonNull(subscription, "subscription must not be null");
        this.delivery = Objects.requireNonNull(delivery, "delivery must not be null");
        this.standstill = Objects.requireNonNull(standstill, "standstill must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.readLast = clock.instant();
        AtomicInteger number = new AtomicInteger();
        this.workers = new ThreadPoolExecutor(0, Integer.MAX_VALUE, IDLE.toSeconds(), TimeUnit.SECONDS,
            new SynchronousQueue<>(), work -> {
                Thread worker = new Thread(work, "brix-event-" + subscription.name() + "-" + number.incrementAndGet());
                worker.setDaemon(true);
                return worker;
            });
    }

    /** The adapter begins to read, or begins again: what is here comes again from the positions kept. */
    public synchronized void begin() {
        drop(List.copyOf(partitions.keySet()));
        escaped = null;
        unproven = false;
        readLast = clock.instant();
    }

    /**
     * Takes in what the adapter has read. The adapter calls this each time it has asked the broker, also when nothing
     * came: messages whose next try has come start here too.
     *
     * @param records the records, those of a partition in the order of their offsets
     * @throws RuntimeException or an Error, what has escaped a delivery since: the adapter begins again
     */
    public synchronized void read(Collection<? extends ReceivedRecord> records) {
        throwWhatEscaped();
        unproven |= stoodStill();
        readLast = clock.instant();
        for (ReceivedRecord record : records) {
            partitions.computeIfAbsent(record.partition(), partition -> new Partition(record.offset())).add(record);
        }
        // Without a message here there is nothing to start, and no position that could prove anything.
        unproven &= !partitions.isEmpty();
        start();
    }

    /**
     * Whether the adapter may read a partition on: not while its first message is failing, nor while it is full.
     *
     * @param partition the partition's number
     * @return whether to read it
     */
    public synchronized boolean reads(int partition) {
        Partition read = partitions.get(partition);
        Entry first = read == null ? null : read.unfinished.peekFirst();
        return first == null || first.failedFirst == null && !isFull(read);
    }

    /**
     * Whether a partition is not read on only because it is full, so there may be room again at any moment.
     *
     * @return whether one is
     */
    public synchronized boolean isFull() {
        return partitions.values().stream().anyMatch(this::isFull);
    }

    /**
     * The positions for the broker to keep: those that have moved, or all of them after a standstill, when one it takes
     * proves that the partitions are still this host's.
     *
     * @return the position of each partition, by its number
     */
    public synchronized Map<Integer, Long> positions() {
        Map<Integer, Long> positions = new TreeMap<>();
        partitions.forEach((number, partition) -> {
            if (unproven || partition.position() != partition.kept) {
                positions.put(number, partition.position());
            }
        });
        return positions;
    }

    /**
     * The broker keeps these positions.
     *
     * @param positions what {@link #positions()} returned
     */
    public synchronized void kept(Map<Integer, Long> positions) {
        positions.forEach((number, position) -> {
            Partition partition = partitions.get(number);
            if (partition != null) {
                partition.kept = position;
            }
        });
        unproven = false;
        start();
    }

    /**
     * Partitions are about to go to another host: no more of their messages starts here, and what is under way has a
     * moment to end, so that the position kept now covers it. What does not end by then the next host finds done or does
     * itself, so from then on nothing of them is parked here either.
     *
     * @param leaving the partitions' numbers
     * @param atMost how long to wait for what is under way
     */
    public synchronized void handOver(Collection<Integer> leaving, Duration atMost) {
        leaving.stream().map(partitions::get).filter(Objects::nonNull).forEach(partition -> partition.leaving = true);
        long end = System.nanoTime() + atMost.toNanos();
        try {
            for (long left = atMost.toNanos(); left > 0 && (isAt(leaving) || parks(leaving));
                    left = end - System.nanoTime()) {
                TimeUnit.NANOSECONDS.timedWait(this, left);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        leaving.stream().map(partitions::get).filter(Objects::nonNull).forEach(partition -> partition.left = true);
    }

    /**
     * Forgets partitions that are not this host's any more. What still comes of their messages does not count.
     *
     * @param gone the partitions' numbers
     */
    public synchronized void drop(Collection<Integer> gone) {
        for (Integer number : gone) {
            Partition partition = partitions.remove(number);
            if (partition != null) {
                partition.unfinished.forEach(entry -> entry.dropped = true);
                // A thread that does not come back keeps its message for ever, and the partition with it.
                partition.unfinished.clear();
            }
        }
    }

    /** Starts no further message; what is under way ends. */
    public synchronized void stop() {
        stopped = true;
    }

    /** Lets the workers go once they are done. The window is not used again. */
    public void close() {
        workers.shutdown();
    }

    /**
     * Whether a worker is at a message, also one of a partition that is not this host's any more, or is about to be.
     *
     * @return whether one is
     */
    public synchronized boolean isAtWork() {
        return turn != null || parks(partitions.keySet());
    }

    /**
     * Whether this host has given up too many threads of the subscription to go on, and is done with what it began: the
     * adapter leaves the group until {@link #mayJoin()}. What its parking place does not take is left to the next host.
     *
     * @return whether to leave now
     */
    public synchronized boolean isToLeave() {
        return !mayJoin() && turn == null && partitions.values().stream()
            .flatMap(partition -> partition.unfinished.stream()).allMatch(entry -> entry.parksAs == null || entry.refused);
    }

    /**
     * Whether so few threads are given up that the subscription can be consumed on this host.
     *
     * @return whether it can
     */
    public synchronized boolean mayJoin() {
        Instant now = clock.instant();
        givenUp.removeIf(lost -> lost.back && !now.isBefore(lost.givenUpAt.plus(COUNTS_FOR)));
        return givenUp.size() < GIVES_UP;
    }

    /**
     * What the subscription is at on this host, for its meters and the host's health.
     *
     * @return the state now
     */
    public synchronized State state() {
        Instant now = clock.instant();
        List<Entry> unfinished = partitions.values().stream().flatMap(partition -> partition.unfinished.stream()).toList();
        Duration failing = unfinished.stream().map(entry -> entry.failedFirst).filter(Objects::nonNull)
            .min(Comparator.naturalOrder()).map(since -> Duration.between(since, now)).orElse(Duration.ZERO);
        boolean handling = turn != null && turn.parksAs == null;
        return new State(unfinished.size(), handling ? 1 : 0, handling ? Duration.between(turn.since, now) : Duration.ZERO,
            failing, givenUp.size());
    }

    /**
     * What a subscription is at on this host.
     *
     * @param unfinished messages read and neither done nor parked
     * @param handling messages in a handler
     * @param handlingFor how long the one that has been there longest has been in its handler
     * @param failingFor how long ago the message failed first that has been failing longest
     * @param givenUp threads given up that count against the subscription
     */
    public record State(int unfinished, int handling, Duration handlingFor, Duration failingFor, int givenUp) {
    }

    private void throwWhatEscaped() {
        Throwable failure = escaped;
        escaped = null;
        if (failure instanceof Error error) {
            throw error;
        }
        if (failure != null) {
            throw (RuntimeException) failure;
        }
    }

    private boolean stoodStill() {
        return Duration.between(readLast, clock.instant()).compareTo(standstill) > 0;
    }

    /** Whether a worker is at a message of these partitions. */
    private boolean isAt(Collection<Integer> numbers) {
        return turn != null && !turn.entry.dropped && numbers.contains(turn.entry.record.partition());
    }

    /** Whether a message of these partitions is parked as soon as a worker is free. */
    private boolean parks(Collection<Integer> numbers) {
        Instant now = clock.instant();
        return escaped == null && !unproven && !stoodStill() && numbers.stream().map(partitions::get)
            .filter(Objects::nonNull).filter(partition -> !partition.left)
            .map(partition -> partition.unfinished.peekFirst()).filter(Objects::nonNull)
            .anyMatch(first -> first.isToParkAtOnce() && !now.isBefore(first.due));
    }

    private boolean isFull(Partition partition) {
        return partition.unfinished.size() >= READ_AHEAD
            || partition.bytes >= MEGABYTES * 1024L * 1024L / partitions.size();
    }

    /** Has a worker take the next turn, when there is one and no other worker is at one. */
    private void start() {
        Turn next = next();
        if (next == null) {
            return;
        }
        try {
            workers.execute(() -> work(next));
        } catch (RuntimeException | Error noThread) {
            turn = null;
            escaped = noThread;
        }
    }

    /** The next turn, which is the caller's then; {@code null} when nothing may start, or another turn is under way. */
    private Turn next() {
        if (turn != null || escaped != null || unproven || stoodStill()) {
            return null;
        }
        Instant now = clock.instant();
        // What is to be parked goes first: an operator is to see it at once, not after the deliveries of other partitions.
        // When its parking place does not take it, it waits for its turn as they do, so they go on however long that lasts.
        Entry next = firstDue(now, Entry::isToParkAtOnce);
        if (next == null && !stopped && mayJoin()) {
            next = firstDue(now, first -> !first.partition.leaving);
        }
        if (next != null) {
            servedLast = next.record.partition();
            turn = new Turn(next, now);
        }
        return turn;
    }

    private Entry firstDue(Instant now, Predicate<Entry> wanted) {
        return inTurn().stream().filter(partition -> !partition.left)
            .map(partition -> partition.unfinished.peekFirst()).filter(Objects::nonNull)
            .filter(first -> !now.isBefore(first.due)).filter(wanted).findFirst().orElse(null);
    }

    /** The partitions, the one served last at the end, so that each has its turn. */
    private List<Partition> inTurn() {
        List<Partition> order = new ArrayList<>(partitions.tailMap(servedLast, false).values());
        order.addAll(partitions.headMap(servedLast, true).values());
        return order;
    }

    private void work(Turn first) {
        Turn now = first;
        while (now != null) {
            // The handler before may have left the thread interrupted. That is not the next message's doing.
            Thread.interrupted();
            now = now.parksAs == null ? deliver(now) : park(now);
        }
    }

    /** Delivers a message; returns the worker's next turn. */
    private Turn deliver(Turn now) {
        SubscriptionDelivery.Outcome outcome;
        try {
            CanonicalOutboxMessage message = now.entry.record.message();
            outcome = message == null ? SubscriptionDelivery.Outcome.park(SubscriptionDelivery.ENVELOPE_INVALID)
                : RunningCall.replaceable(() -> giveUp(now), () -> delivery.receive(message, now.attempt, now.waited));
        } catch (RuntimeException | Error failure) {
            return ended(now, () -> escaped = failure);
        }
        return ended(now, () -> now.entry.settle(outcome, clock.instant()));
    }

    /** Parks a message; returns the worker's next turn. */
    private Turn park(Turn now) {
        CanonicalOutboxMessage message;
        String id;
        try {
            message = now.entry.record.message();
            id = now.entry.record.park(message, now.parksAs, now.attempt);
        } catch (RuntimeException failure) {
            log.warn("event=event.park_failed subscription={} partition={} offset={} code={}", subscription.name(),
                now.entry.record.partition(), now.entry.record.offset(), now.parksAs, failure);
            return ended(now, () -> now.entry.refused(clock.instant()));
        } catch (Error failure) {
            return ended(now, () -> escaped = failure);
        }
        return ended(now, () -> {
            now.entry.done();
            delivery.parked(message == null ? null : message.messageType(), id, now.parksAs, now.attempt);
        });
    }

    /**
     * A turn is over. What came of it counts, unless the message is not this host's any more or was given up.
     *
     * @return the worker's next turn, or {@code null} when it has none
     */
    private synchronized Turn ended(Turn now, Runnable counts) {
        if (now != turn) {
            now.back = true;
            ignored(now, "its thread was given up, and another one has gone on");
            return null;
        }
        turn = null;
        if (now.entry.dropped) {
            ignored(now, "its partition moved or is read again");
        } else {
            counts.run();
        }
        notifyAll();
        return next();
    }

    private void ignored(Turn over, String reason) {
        log.info("event=event.outcome_ignored subscription={} partition={} offset={} reason={}", subscription.name(),
            over.entry.record.partition(), over.entry.record.offset(), reason);
    }

    /**
     * The runtime does not wait for a turn's thread any more: the message is parked, and another thread goes on. The
     * runtime's clock calls this, so it waits for nothing.
     */
    private synchronized void giveUp(Turn stuck) {
        if (stuck != turn) {
            return;
        }
        stuck.givenUpAt = clock.instant();
        givenUp.add(stuck);
        turn = null;
        if (!stuck.entry.dropped) {
            stuck.entry.parksAs = SubscriptionDelivery.stuck(subscription);
        }
        notifyAll();
        start();
    }

    /** What was read of a partition and is not finished, in the order of the offsets. */
    private static final class Partition {

        private final Deque<Entry> unfinished = new ArrayDeque<>();
        /** The offset after the last one read. */
        private long next;
        /** The position the broker keeps, as far as this host knows. */
        private long kept;
        /** What the unfinished ones hold. */
        private long bytes;
        /** Whether it goes to another host now, so that nothing more of it is delivered here. */
        private boolean leaving;
        /** Whether its position is the next host's by now, so that nothing of it is parked here either. */
        private boolean left;

        Partition(long first) {
            next = first;
            kept = first;
        }

        void add(ReceivedRecord record) {
            unfinished.addLast(new Entry(this, record));
            bytes += record.size();
            next = record.offset() + 1;
        }

        void remove(Entry entry) {
            unfinished.remove(entry);
            bytes -= entry.record.size();
        }

        long position() {
            Entry first = unfinished.peekFirst();
            return first == null ? next : first.record.offset();
        }
    }

    /** One message that is not finished. */
    private static final class Entry {

        private final Partition partition;
        private final ReceivedRecord record;
        /** The attempt that is next, or under way. */
        private int attempt = 1;
        /** How often it has waited for its subscriber. */
        private int waits;
        private Instant failedFirst;
        /** When it may be tried again, or parked again. */
        private Instant due = Instant.MIN;
        /** Why it is to be parked; {@code null} while it is to be delivered. */
        private String parksAs;
        /** Whether its parking place did not take it. */
        private boolean refused;
        /** Whether its partition is not this host's any more. */
        private boolean dropped;

        Entry(Partition partition, ReceivedRecord record) {
            this.partition = partition;
            this.record = record;
        }

        void settle(SubscriptionDelivery.Outcome outcome, Instant now) {
            switch (outcome.kind()) {
                case DELIVERED -> done();
                case PARK -> parksAs = outcome.errorCode();
                case RETRY -> {
                    attempt++;
                    failed(outcome.delay(), now);
                }
                case WAIT -> {
                    waits++;
                    failed(outcome.delay(), now);
                }
            }
        }

        void failed(Duration delay, Instant now) {
            failedFirst = failedFirst == null ? now : failedFirst;
            due = now.plus(delay);
        }

        void refused(Instant now) {
            refused = true;
            failed(PARK_RETRY, now);
        }

        boolean isToParkAtOnce() {
            return parksAs != null && !refused;
        }

        void done() {
            partition.remove(this);
        }
    }

    /** What one worker is at: the delivery of a message, or parking it. */
    private static final class Turn {

        private final Entry entry;
        private final int attempt;
        private final SubscriptionDelivery.Waited waited;
        private final String parksAs;
        private final Instant since;
        private Instant givenUpAt;
        /** Whether the thread is back after it was given up. */
        private boolean back;

        Turn(Entry entry, Instant now) {
            this.entry = entry;
            this.attempt = entry.attempt;
            this.waited = entry.failedFirst == null ? SubscriptionDelivery.Waited.NOT_YET
                : new SubscriptionDelivery.Waited(entry.waits, Duration.between(entry.failedFirst, now));
            this.parksAs = entry.parksAs;
            this.since = now;
        }
    }
}
