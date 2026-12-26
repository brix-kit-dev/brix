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
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.NavigableSet;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.runtime.orchestrator.invocation.RunningCall;
import io.runtime.orchestrator.outbox.CanonicalOutboxMessage;

/**
 * What one subscription has read on this host and not finished (waits and connections design §3.2, D387, D395).
 *
 * <p>The broker's adapter reads on a thread of its own and runs no handler. It puts what it has read in here, asks which
 * partitions it may read on and which positions to keep, and says which partitions come and go. Workers take the messages
 * out, deliver them ({@link SubscriptionDelivery}) and park what cannot be delivered. So a handler that is slow, or never
 * comes back, does not cost the host its place in the group.</p>
 *
 * <ul>
 *   <li>The messages of one key go one after another: one that failed is tried again, or parked, before the next one
 *   starts (root BRX-RS-MESSAGE-027). Messages of different keys do not wait for each other. How many are in handlers at
 *   once the host's {@link DeliveryPlaces} say.</li>
 *   <li>The position of a partition is that of its first unfinished message, so all that lie before it are done. A host
 *   that takes the partition over begins there, and the inbox recognises what was done already (MESSAGE-025). What was
 *   parked already no inbox knows: it is looked up before every try and left out. So nothing of a partition starts before
 *   this host knows what is parked.</li>
 *   <li>A partition is read on until it is full: {@value #AHEAD} records past its first unfinished message, or its share
 *   of the {@value #MEGABYTES} MB that the subscription may hold on a host. Until then a message that keeps failing does
 *   not stop the others of its partition. How soon that is depends on what comes behind it on its key: with twelve
 *   partitions four messages of the largest size fill the share, small ones may take days.</li>
 *   <li>A message whose handler does not come back is parked, its thread is given up and another one goes on. When that has
 *   happened {@value #GIVES_UP} times this host leaves the subscription's group, so that a broken handler does not take one
 *   thread after another: other hosts may go on, and the broker keeps what nobody takes. Threads of messages that were in
 *   handlers together count as one time: what they all wait for may be away for a moment only. A time counts until its
 *   threads are back and an hour has passed.</li>
 *   <li>When one message after another is not done the subscription pauses on this host: {@link SubscriptionPause}.</li>
 *   <li>What comes of a delivery whose partition has moved meanwhile does not count: the message is the next host's.</li>
 *   <li>A host that stood still for longer than the group waits for a member may have lost its partitions without knowing.
 *   It starts nothing and parks nothing until the broker has taken a position from it. A host that only does not reach
 *   the broker goes on with what is here: another host may do the same meanwhile, which the inbox recognises.</li>
 * </ul>
 */
public final class SubscriptionWindow {

    /** How long before a message is parked again that its parking place did not take. */
    public static final Duration PARK_RETRY = Duration.ofSeconds(5);
    /** How many records a partition is read past its first unfinished message. */
    static final int AHEAD = 10_000;
    /** The same without an inbox: what was done past it would be done again after a crash. */
    static final int AHEAD_WITHOUT_INBOX = 100;
    /** What the unfinished messages may hold together, as the broker counts it. The partitions share it equally. */
    static final int MEGABYTES = 12;
    /** How often threads of a subscription have been given up when this host leaves it to the others. */
    static final int GIVES_UP = 4;
    /** How long a thread that was given up counts at least, also when it is back. */
    static final Duration COUNTS_FOR = Duration.ofHours(1);
    /** How long a worker without work stays. */
    private static final Duration IDLE = Duration.ofMinutes(1);
    /** Why something that came of a message does not count on this host. */
    private static final String GONE = "its partition moved or is read again";

    private static final Comparator<Entry> BY_PLACE =
        Comparator.comparingInt((Entry entry) -> entry.record.partition()).thenComparingLong(entry -> entry.record.offset());
    private static final Comparator<Entry> OLDEST_FIRST =
        Comparator.comparingLong((Entry entry) -> entry.record.sentAt()).thenComparing(BY_PLACE);
    private static final Comparator<Entry> DUE_FIRST =
        Comparator.comparing((Entry entry) -> entry.due).thenComparing(BY_PLACE);
    private static final Comparator<Entry> FAILED_FIRST =
        Comparator.comparing((Entry entry) -> entry.failedFirst).thenComparing(BY_PLACE);

    private static final Logger log = LoggerFactory.getLogger(SubscriptionWindow.class);

    private final ConsumedSubscription subscription;
    private final SubscriptionDelivery delivery;
    private final DeliveryPlaces places;
    private final DeliveryPlaces.Line line = this::next;
    private final int ahead;
    private final Duration standstill;
    private final Clock clock;
    private final ExecutorService workers;

    // This object's monitor guards everything below. Nobody talks to the database or the broker while holding it, and
    // nobody asks for a place: the places take their own monitor before this one.
    private final NavigableMap<Integer, Partition> partitions = new TreeMap<>();
    /** The deliveries under way, the first to begin first. */
    private final Set<Turn> turns = new LinkedHashSet<>();
    /** What is to be parked, and what a worker is parking now, if one is. */
    private final NavigableSet<Entry> toPark = new TreeSet<>(DUE_FIRST);
    private Entry parking;
    /** The unfinished messages that have failed. */
    private final NavigableSet<Entry> failing = new TreeSet<>(FAILED_FIRST);
    /** The deliveries whose threads were given up and count, and how often that has happened so far, counted or not. */
    private final List<Turn> givenUp = new ArrayList<>();
    private int timesGivenUp;
    private final SubscriptionPause pause;
    /** Whether the last message that started had failed before. */
    private boolean lastAgain;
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
     * @param places the host's places for deliveries
     * @param keepsInbox whether the subscriber recognises a message it has handled
     * @param standstill how long the broker's group waits for a member it does not hear from
     * @param clock the host's clock
     */
    SubscriptionWindow(ConsumedSubscription subscription, SubscriptionDelivery delivery, DeliveryPlaces places,
            boolean keepsInbox, Duration standstill, Clock clock) {
        this(subscription, delivery, places, keepsInbox, standstill, clock, workers(subscription));
    }

    /** With workers of its own, for a test that has to know when they are done. */
    SubscriptionWindow(ConsumedSubscription subscription, SubscriptionDelivery delivery, DeliveryPlaces places,
            boolean keepsInbox, Duration standstill, Clock clock, ExecutorService workers) {
        this.subscription = Objects.requireNonNull(subscription, "subscription must not be null");
        this.delivery = Objects.requireNonNull(delivery, "delivery must not be null");
        this.places = Objects.requireNonNull(places, "places must not be null");
        this.ahead = keepsInbox ? AHEAD : AHEAD_WITHOUT_INBOX;
        this.standstill = Objects.requireNonNull(standstill, "standstill must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.workers = Objects.requireNonNull(workers, "workers must not be null");
        this.pause = new SubscriptionPause(subscription, delivery);
        this.readLast = clock.instant();
        places.join(subscription.pluginId(), line);
    }

    private static ExecutorService workers(ConsumedSubscription subscription) {
        AtomicInteger number = new AtomicInteger();
        return new ThreadPoolExecutor(0, Integer.MAX_VALUE, IDLE.toSeconds(), TimeUnit.SECONDS, new SynchronousQueue<>(),
            work -> {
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
     * Partitions are this host's from now on. They are read, but nothing of them starts before {@link #parkedKnown}.
     *
     * @param numbers the partitions' numbers
     */
    public synchronized void assigned(Collection<Integer> numbers) {
        drop(numbers);
        numbers.forEach(number -> partitions.put(number, new Partition()));
    }

    /**
     * This host knows now what of these partitions was parked before it got them, so their messages may start.
     *
     * @param numbers the partitions' numbers
     */
    public void parkedKnown(Collection<Integer> numbers) {
        synchronized (this) {
            numbers.stream().map(partitions::get).filter(Objects::nonNull).forEach(partition -> partition.starts = true);
        }
        goOn();
    }

    /**
     * Takes in what the adapter has read. The adapter calls this each time it has asked the broker, also when nothing
     * came: messages whose next try has come start here too.
     *
     * @param records the records, those of a partition in the order of their offsets
     * @throws RuntimeException or an Error, what has escaped a delivery since: the adapter begins again
     */
    public void read(Collection<? extends ReceivedRecord> records) {
        synchronized (this) {
            throwWhatEscaped();
            unproven |= stoodStill();
            readLast = clock.instant();
            records.forEach(this::add);
            // Without a position here there is nothing to start, and nothing that could prove anything.
            unproven &= partitions.values().stream().anyMatch(partition -> partition.position() != Partition.UNREAD);
        }
        goOn();
    }

    /**
     * Whether the adapter may read a partition on: not while it is full.
     *
     * @param partition the partition's number
     * @return whether to read it
     */
    public synchronized boolean reads(int partition) {
        Partition read = partitions.get(partition);
        return read == null || !isFull(read);
    }

    /**
     * Whether a partition is full, so there may be room again at any moment.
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
            long position = partition.position();
            if (position != Partition.UNREAD && (unproven || position != partition.kept)) {
                positions.put(number, position);
            }
        });
        return positions;
    }

    /**
     * The broker keeps these positions.
     *
     * @param positions what {@link #positions()} returned
     */
    public void kept(Map<Integer, Long> positions) {
        synchronized (this) {
            positions.forEach((number, position) -> {
                Partition partition = partitions.get(number);
                if (partition != null) {
                    partition.kept = position;
                }
            });
            unproven = false;
        }
        goOn();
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
        leaving.stream().map(partitions::get).filter(Objects::nonNull).forEach(partition -> partition.starts = false);
        long end = System.nanoTime() + atMost.toNanos();
        try {
            long left = atMost.toNanos();
            while (left > 0 && (isDelivering(leaving) || isParking(leaving))) {
                TimeUnit.NANOSECONDS.timedWait(this, left);
                left = end - System.nanoTime();
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        leaving.stream().map(partitions::get).filter(Objects::nonNull).forEach(partition -> {
            partition.left = true;
            partition.unfinished.values().forEach(toPark::remove);
        });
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
                partition.unfinished.values().forEach(entry -> {
                    entry.dropped = true;
                    toPark.remove(entry);
                    if (entry.failedFirst != null) {
                        failing.remove(entry);
                    }
                });
                partition.clear();
            }
        }
    }

    /** Starts no further message; what is under way ends. */
    public synchronized void stop() {
        stopped = true;
    }

    /** Lets the workers go once they are done. The window is not used again. */
    public void close() {
        places.leave(line);
        workers.shutdown();
    }

    /**
     * Whether a worker is at a message, also one of a partition that is not this host's any more, or is about to be.
     *
     * @return whether one is
     */
    public synchronized boolean isAtWork() {
        return !turns.isEmpty() || parking != null || isParking(partitions.keySet());
    }

    /**
     * Whether this host has given up threads of the subscription too often to go on, and is done with what it began: the
     * adapter leaves the group until {@link #mayJoin()}. What its parking place does not take is left to the next host.
     *
     * @return whether to leave now
     */
    public synchronized boolean isToLeave() {
        return !mayJoin() && turns.isEmpty() && parking == null && toPark.stream().allMatch(entry -> entry.refused);
    }

    /**
     * Whether threads were given up so rarely that the subscription can be consumed on this host.
     *
     * @return whether it can
     */
    public synchronized boolean mayJoin() {
        Instant now = clock.instant();
        givenUp.removeIf(lost -> lost.back && !now.isBefore(lost.givenUpAt.plus(COUNTS_FOR)));
        return timesStuck() < GIVES_UP;
    }

    /** How often threads were given up that still count. */
    private int timesStuck() {
        return (int) givenUp.stream().mapToInt(lost -> lost.givenUpBefore).distinct().count();
    }

    /**
     * What the subscription is at on this host, for its meters and the host's health.
     *
     * @return the state now
     */
    public synchronized State state() {
        Instant now = clock.instant();
        return new State(partitions.values().stream().mapToInt(partition -> partition.unfinished.size()).sum(), turns.size(),
            turns.isEmpty() ? Duration.ZERO : Duration.between(turns.iterator().next().since, now),
            failing.isEmpty() ? Duration.ZERO : Duration.between(failing.first().failedFirst, now), timesStuck(),
            pause.isUnsolved());
    }

    /**
     * What a subscription is at on this host.
     *
     * @param unfinished messages read and neither done nor parked
     * @param handling messages in a handler
     * @param handlingFor how long the one that has been there longest has been in its handler
     * @param failingFor how long ago the message failed first that has been failing longest
     * @param timesStuck how often threads were given up that count against the subscription
     * @param paused whether the subscription pauses, since one message after another was not done, or has paused for as
     *     long as it may and none was done since
     */
    public record State(int unfinished, int handling, Duration handlingFor, Duration failingFor, int timesStuck,
            boolean paused) {
    }

    private void add(ReceivedRecord record) {
        Partition partition = partitions.get(record.partition());
        if (partition == null) {
            throw new IllegalStateException("a record of partition " + record.partition() + ", which this host does not have");
        }
        if (record.offset() < partition.next) {
            // The broker has lost records, also some this host has read, and goes on from an earlier position.
            assigned(List.of(record.partition()));
            Partition again = partitions.get(record.partition());
            again.starts = partition.starts;
            partition = again;
        }
        partition.add(record);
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

    /** Whether anything may start or be parked: not after a standstill, nor before the adapter knows what has escaped. */
    private boolean isSteady() {
        return escaped == null && !unproven && !stoodStill();
    }

    private boolean isFull(Partition partition) {
        long share = MEGABYTES * 1024L * 1024L / partitions.size();
        return !partition.unfinished.isEmpty()
            && (partition.next - partition.position() >= ahead || partition.bytes >= share);
    }

    /** Whether a message of these partitions is in a handler. */
    private boolean isDelivering(Collection<Integer> numbers) {
        return turns.stream().anyMatch(turn -> isOf(turn.entry, numbers));
    }

    /** Whether a message of these partitions is being parked, or is as soon as a worker is free. */
    private boolean isParking(Collection<Integer> numbers) {
        Instant now = clock.instant();
        return parking != null && isOf(parking, numbers) || isSteady() && toPark.stream()
            .takeWhile(entry -> !now.isBefore(entry.due)).anyMatch(entry -> isOf(entry, numbers));
    }

    private static boolean isOf(Entry entry, Collection<Integer> numbers) {
        return !entry.dropped && numbers.contains(entry.record.partition());
    }

    /** Has what can start now start, and what is to be parked parked. Called without this object's monitor. */
    private void goOn() {
        startParking();
        places.giveOut();
    }

    /**
     * Takes out the message that is next, if one may start now; the places ask for it. In a pause, where one at a time is
     * tried, those not tried yet and those that have failed take turns here: whose turn it is among all of the plugin's
     * says nothing about this subscription's own.
     */
    private synchronized Turn next(boolean again) {
        Instant now = clock.instant();
        if (stopped || !isSteady() || !mayJoin() || !pause.lets(!turns.isEmpty(), now)) {
            return null;
        }
        Entry first = first(again, now);
        if (first == null || pause.isOn() && again == lastAgain && first(!again, now) != null) {
            return null;
        }
        first.partition.waiting(again).remove(first);
        lastAgain = again;
        Turn turn = new Turn(first, now, timesGivenUp, pause.isOn());
        turns.add(turn);
        return turn;
    }

    /** The one that may start first now: of those not tried yet the oldest, of those that have failed the longest due. */
    private Entry first(boolean again, Instant now) {
        return partitions.values().stream().filter(partition -> partition.starts)
            .map(partition -> partition.first(again)).filter(Objects::nonNull)
            .min(again ? DUE_FIRST : OLDEST_FIRST).filter(entry -> !now.isBefore(entry.due)).orElse(null);
    }

    /** Delivers a message, unless it is parked already. */
    private void deliver(Turn now) {
        SubscriptionDelivery.Outcome outcome;
        try {
            CanonicalOutboxMessage message = now.entry.record.message();
            if (now.entry.record.isParked(message)) {
                log.info("event=event.skipped subscription={} partition={} offset={} reason=it is parked", subscription.name(),
                    now.entry.record.partition(), now.entry.record.offset());
                ended(now, () -> finished(now.entry));
                return;
            }
            outcome = message == null ? SubscriptionDelivery.Outcome.park(SubscriptionDelivery.ENVELOPE_INVALID)
                : RunningCall.replaceable(() -> giveUp(now), () -> delivery.receive(message, now.attempt, now.waited));
        } catch (RuntimeException | Error failure) {
            log.error("event=event.delivery_broken subscription={} partition={} offset={}", subscription.name(),
                now.entry.record.partition(), now.entry.record.offset(), failure);
            ended(now, () -> escaped = failure);
            return;
        }
        ended(now, () -> settle(now, outcome));
    }

    private void settle(Turn turn, SubscriptionDelivery.Outcome outcome) {
        Entry entry = turn.entry;
        switch (outcome.kind()) {
            case DELIVERED -> finished(entry);
            case PARK -> parkAs(entry, outcome.errorCode());
            case RETRY -> {
                entry.attempt++;
                failed(entry, outcome.delay());
                entry.partition.failed.add(entry);
            }
            case WAIT -> {
                entry.waits++;
                failed(entry, outcome.delay());
                entry.partition.failed.add(entry);
            }
        }
        Instant now = clock.instant();
        if (outcome.kind() == SubscriptionDelivery.Kind.DELIVERED) {
            pause.done(now);
        } else if (turn.inPause) {
            pause.triedInVain(now);
        } else if (outcome.kind() != SubscriptionDelivery.Kind.PARK) {
            pause.notDone(entry.record, outcome.errorCode(), now);
        }
    }

    /** The message is done, or parked: the next one of its key may start. */
    private void finished(Entry entry) {
        entry.partition.remove(entry);
        if (entry.failedFirst != null) {
            failing.remove(entry);
        }
    }

    /** The message goes on failing: it is due again after this time. */
    private void failed(Entry entry, Duration delay) {
        Instant now = clock.instant();
        if (entry.failedFirst == null) {
            entry.failedFirst = now;
            failing.add(entry);
        }
        entry.due = now.plus(delay);
    }

    private void parkAs(Entry entry, String errorCode) {
        entry.parksAs = errorCode;
        entry.due = clock.instant();
        awaitParking(entry);
    }

    private void awaitParking(Entry entry) {
        // The next host has the position before it, and handles it again.
        if (!entry.partition.left) {
            toPark.add(entry);
        }
    }

    /**
     * A delivery is over. What came of it counts, unless the message is not this host's any more or its thread was given
     * up. Its place goes to whoever is next.
     */
    private void ended(Turn now, Runnable counts) {
        synchronized (this) {
            if (!turns.remove(now)) {
                // Its place has gone to another one long ago.
                now.back = true;
                ignored(now.entry, "its thread was given up, and another one has gone on");
                return;
            }
            settled(now.entry, GONE, counts);
        }
        startParking();
        now.place.giveBack();
    }

    private void settled(Entry entry, String ifGone, Runnable counts) {
        if (entry.dropped) {
            ignored(entry, ifGone);
        } else {
            counts.run();
        }
        notifyAll();
    }

    private void ignored(Entry entry, String reason) {
        log.info("event=event.outcome_ignored subscription={} partition={} offset={} reason={}", subscription.name(),
            entry.record.partition(), entry.record.offset(), reason);
    }

    /**
     * The runtime does not wait for a delivery's thread any more: the message is parked, and its place goes to whoever is
     * next. The runtime's clock calls this, so it waits for nothing.
     */
    private void giveUp(Turn stuck) {
        synchronized (this) {
            if (!turns.remove(stuck)) {
                return;
            }
            stuck.givenUpAt = clock.instant();
            givenUp.add(stuck);
            if (stuck.givenUpBefore == timesGivenUp) {
                // The first of those that were in handlers together. What begins from now on is the next time.
                timesGivenUp++;
            }
            if (!stuck.entry.dropped) {
                parkAs(stuck.entry, SubscriptionDelivery.stuck(subscription));
                if (stuck.inPause) {
                    pause.triedInVain(stuck.givenUpAt);
                }
            }
            notifyAll();
        }
        startParking();
        stuck.place.giveBack();
    }

    /** Has a worker park what is to be parked, one message after another, unless one is at it. */
    private void startParking() {
        Entry first;
        synchronized (this) {
            if (parking != null) {
                return;
            }
            first = nextToPark();
        }
        if (first == null) {
            return;
        }
        try {
            workers.execute(() -> parkAll(first));
        } catch (RuntimeException | Error noThread) {
            synchronized (this) {
                parking = null;
                escaped = noThread;
                notifyAll();
            }
        }
    }

    private void parkAll(Entry first) {
        Entry now = first;
        while (now != null) {
            now = park(now);
        }
    }

    private Entry nextToPark() {
        parking = !isSteady() || toPark.isEmpty() || clock.instant().isBefore(toPark.first().due) ? null : toPark.pollFirst();
        return parking;
    }

    /** Parks a message; returns the one to park next. Nobody's place is taken for it, and only its own key waits. */
    private Entry park(Entry now) {
        CanonicalOutboxMessage message;
        String id;
        try {
            message = now.record.message();
            id = now.record.park(message, now.parksAs, now.attempt);
        } catch (RuntimeException failure) {
            log.warn("event=event.park_failed subscription={} partition={} offset={} code={}", subscription.name(),
                now.record.partition(), now.record.offset(), now.parksAs, failure);
            return parked(now, GONE, () -> {
                now.refused = true;
                failed(now, PARK_RETRY);
                awaitParking(now);
            });
        } catch (Error failure) {
            return parked(now, GONE, () -> escaped = failure);
        }
        return parked(now, "it is parked as " + id + ", but " + GONE, () -> {
            finished(now);
            delivery.parked(message == null ? null : message.messageType(), id, now.parksAs, now.attempt);
        });
    }

    private Entry parked(Entry now, String ifGone, Runnable counts) {
        Entry next;
        synchronized (this) {
            parking = null;
            settled(now, ifGone, counts);
            next = nextToPark();
        }
        // The next message of its key may start now.
        places.giveOut();
        return next;
    }

    /** What was read of a partition and is not finished. */
    private static final class Partition {

        /** The position of a partition of which nothing was read yet. */
        private static final long UNREAD = -1;

        /** By offset. */
        private final NavigableMap<Long, Entry> unfinished = new TreeMap<>();
        /** By key: its last message, to which the next one is tied. */
        private final Map<Object, Entry> lastOfKey = new HashMap<>();
        /** Those that are first of their key and wait: for their first try, or for the next one after a failure. */
        private final NavigableSet<Entry> untried = new TreeSet<>(OLDEST_FIRST);
        private final NavigableSet<Entry> failed = new TreeSet<>(DUE_FIRST);
        /** The offset after the last one read. */
        private long next = UNREAD;
        /** The position the broker keeps, as far as this host knows. */
        private long kept = UNREAD;
        /** What the unfinished ones hold. */
        private long bytes;
        /** Whether its messages may start: not before it is known what is parked, nor once it goes to another host. */
        private boolean starts;
        /** Whether its position is the next host's by now, so that nothing of it is parked here either. */
        private boolean left;

        void add(ReceivedRecord record) {
            if (next == UNREAD) {
                kept = record.offset();
            }
            next = record.offset() + 1;
            Entry entry = new Entry(this, record);
            unfinished.put(record.offset(), entry);
            bytes += record.size();
            Entry before = lastOfKey.put(entry.key(), entry);
            if (before == null) {
                untried.add(entry);
            } else {
                before.after = entry;
            }
        }

        /** Takes out one that is done or parked. */
        void remove(Entry entry) {
            unfinished.remove(entry.record.offset());
            bytes -= entry.record.size();
            if (entry.after == null) {
                lastOfKey.remove(entry.key());
            } else {
                untried.add(entry.after);
                // A thread that does not come back keeps its message for ever, and must not keep the later ones with it.
                entry.after = null;
            }
        }

        void clear() {
            unfinished.values().forEach(entry -> entry.after = null);
            unfinished.clear();
            lastOfKey.clear();
            untried.clear();
            failed.clear();
        }

        /** Those that wait and have failed before, or those that wait and have not been tried yet. */
        NavigableSet<Entry> waiting(boolean again) {
            return again ? failed : untried;
        }

        Entry first(boolean again) {
            return waiting(again).isEmpty() ? null : waiting(again).first();
        }

        long position() {
            return unfinished.isEmpty() ? next : unfinished.firstKey();
        }
    }

    /** One message that is not finished. */
    private static final class Entry {

        private final Partition partition;
        private final ReceivedRecord record;
        /** The next message of its key, which waits for this one. */
        private Entry after;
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

        /** A record without a key waits for no other. */
        Object key() {
            return record.key() == null ? (Object) record.offset() : record.key();
        }
    }

    /** One delivery of a message. */
    private final class Turn implements DeliveryPlaces.Delivery {

        private final Entry entry;
        private final int attempt;
        private final SubscriptionDelivery.Waited waited;
        private final Instant since;
        /** How often threads had been given up when it began: those with the same number were in handlers together. */
        private final int givenUpBefore;
        /** Whether the subscription paused when it began, so that it is the one message that is tried. */
        private final boolean inPause;
        private DeliveryPlaces.Place place;
        private Instant givenUpAt;
        /** Whether the thread is back after it was given up. */
        private boolean back;

        Turn(Entry entry, Instant now, int givenUpBefore, boolean inPause) {
            this.entry = entry;
            this.attempt = entry.attempt;
            this.waited = entry.failedFirst == null ? SubscriptionDelivery.Waited.NOT_YET
                : new SubscriptionDelivery.Waited(entry.waits, Duration.between(entry.failedFirst, now));
            this.since = now;
            this.givenUpBefore = givenUpBefore;
            this.inPause = inPause;
        }

        @Override
        public void begin(DeliveryPlaces.Place given) {
            place = given;
            try {
                workers.execute(() -> deliver(this));
            } catch (RuntimeException | Error noThread) {
                ended(this, () -> escaped = noThread);
            }
        }
    }
}
