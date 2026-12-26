/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.event;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;

import io.runtime.orchestrator.outbox.CanonicalOutboxMessage;
import io.runtime.orchestrator.outbox.OutboxTransport;
import io.runtime.orchestrator.outbox.OutboxTransportException;

/**
 * Sends the host's BEST_EFFORT events from a queue, through the transport the relay uses for the outbox's events: with
 * Kafka an event goes to its event type's topic and the same consumers deliver it (Kafka design §14 K21). The call
 * that publishes one only puts it in the queue, so a broker that does not answer keeps neither the call's thread nor
 * its database connection (root BRX-RS-RESILIENCE-001; waits and connections design §3.3, D388).
 *
 * <p>One thread hands the events to the transport in the order they came, and the next one goes before the last one's
 * answer is there. An event is held until its answer is there, and the host holds at most {@link #MAX_EVENTS} of them
 * and {@link #MAX_BYTES} of their payloads and keys. Dropped are:</p>
 * <ul>
 *   <li>an event that comes while the host holds that much ({@link #QUEUE_FULL});</li>
 *   <li>an event the transport does not take: nobody sends it again (root BRX-RS-MESSAGE-019);</li>
 *   <li>the next events of its type, when the transport can take none of the type now, for as long as it needed to say
 *       so: finding that out can take the thread a timeout, and the other types' events wait meanwhile;</li>
 *   <li>what a stopping host still holds after {@link #STOP_TIMEOUT}, and what comes once it stops
 *       ({@link #HOST_STOPPING}).</li>
 * </ul>
 * <p>Every dropped event is counted with its reason. The broker may still take one it has in hand: the count says that
 * the host has no confirmation. The log names the first one of each reason, and then one every {@link #LOG_INTERVAL} at
 * most.</p>
 *
 * @author Runtime SDK Team
 * @since 3.3.0
 */
public final class QueuedBestEffortSender implements BestEffortEventSender, SmartLifecycle {

    /** The most events the host holds, those whose answer is not there yet among them. */
    public static final int MAX_EVENTS = 1_000;
    /** The most UTF-8 bytes their payloads and keys take: half of what the Kafka producer buffers unless configured. */
    public static final long MAX_BYTES = 16L * 1024 * 1024;
    /** How long a stopping host goes on sending what it holds. */
    public static final Duration STOP_TIMEOUT = Duration.ofSeconds(5);
    /** How often the log names a dropped event of one reason at most. */
    public static final Duration LOG_INTERVAL = Duration.ofSeconds(10);

    /** The host held as many events, or as many bytes, as it may. */
    public static final String QUEUE_FULL = "BEST_EFFORT_QUEUE_FULL";
    /** The host was stopping. */
    public static final String HOST_STOPPING = "BEST_EFFORT_HOST_STOPPING";
    /** The transport failed and gave no code of its own. */
    public static final String SEND_FAILED = "BEST_EFFORT_SEND_FAILED";

    /** After the relay, the consumers and the tasks, and after the web server: what they still run may publish. */
    static final int PHASE = DEFAULT_PHASE - 4096;

    private static final Logger log = LoggerFactory.getLogger(QueuedBestEffortSender.class);

    private final Supplier<OutboxTransport> transport;
    private final BestEffortEventMetrics metrics;
    private final Duration stopTimeout;

    private final ReentrantLock lock = new ReentrantLock();
    private final Condition arrived = lock.newCondition();
    private final Condition answered = lock.newCondition();
    /** Every event the host holds: those that wait, and those handed over whose answer is not there yet. */
    private final Set<Held> held = new LinkedHashSet<>();
    private final Queue<Held> waiting = new ArrayDeque<>();
    private final Map<String, Tally> tallies = new HashMap<>();
    /** The event types the transport could take none of. */
    private final Map<String, Pause> pauses = new ConcurrentHashMap<>();
    private long heldBytes;
    private boolean closed;
    private volatile Thread thread;

    /**
     * Creates the queue. It takes events from now on and sends them once it is started.
     *
     * @param transport the relay's transport, without which the relay does not start
     * @param metrics where the dropped events are counted
     */
    public QueuedBestEffortSender(Supplier<OutboxTransport> transport, BestEffortEventMetrics metrics) {
        this(transport, metrics, STOP_TIMEOUT);
    }

    QueuedBestEffortSender(Supplier<OutboxTransport> transport, BestEffortEventMetrics metrics, Duration stopTimeout) {
        this.transport = Objects.requireNonNull(transport, "transport must not be null");
        this.metrics = Objects.requireNonNull(metrics, "metrics must not be null");
        this.stopTimeout = Objects.requireNonNull(stopTimeout, "stopTimeout must not be null");
    }

    @Override
    public void send(CanonicalOutboxMessage message) {
        Held event = new Held(message);
        String refused = null;
        lock.lock();
        try {
            if (closed) {
                refused = HOST_STOPPING;
            } else if (held.size() >= MAX_EVENTS || heldBytes + event.bytes > MAX_BYTES) {
                refused = QUEUE_FULL;
            } else {
                held.add(event);
                heldBytes += event.bytes;
                waiting.add(event);
                arrived.signal();
            }
        } finally {
            lock.unlock();
        }
        if (refused != null) {
            dropped(message, refused, null);
        }
    }

    @Override
    public void start() {
        lock.lock();
        try {
            if (thread != null) {
                return;
            }
            closed = false;
            thread = new Thread(this::handOverAll, "brix-best-effort-events");
            thread.setDaemon(true);
            thread.start();
        } finally {
            lock.unlock();
        }
        metrics.watch(this::oldestAge);
    }

    /**
     * How long the host has held its oldest event, whose answer is not there yet.
     *
     * @return its age, zero while the host holds none
     */
    public Duration oldestAge() {
        lock.lock();
        try {
            return held.isEmpty() ? Duration.ZERO : Duration.ofNanos(System.nanoTime() - held.iterator().next().since);
        } finally {
            lock.unlock();
        }
    }

    /** Takes no more events, waits for the answers to those it holds, and drops the ones left over. */
    @Override
    public void stop() {
        Thread sending;
        List<Held> left;
        boolean interrupted = false;
        lock.lock();
        try {
            closed = true;
            long nanos = thread == null ? 0 : stopTimeout.toNanos();
            while (!held.isEmpty() && nanos > 0) {
                try {
                    nanos = answered.awaitNanos(nanos);
                } catch (InterruptedException hurried) {
                    interrupted = true;
                    nanos = 0;
                }
            }
            left = List.copyOf(held);
            held.clear();
            waiting.clear();
            heldBytes = 0;
            sending = thread;
            thread = null;
            // It stops waiting here and not when it next runs: until then it would take the signal of the first event
            // that comes after another start, and the new thread would sleep on.
            arrived.signalAll();
        } finally {
            lock.unlock();
        }
        if (sending != null) {
            // It may still wait for the broker before it can hand over the event it took last.
            sending.interrupt();
        }
        left.forEach(event -> dropped(event.message, HOST_STOPPING, null));
        if (!left.isEmpty()) {
            log.warn("event=event.best_effort_stopped dropped={}", left.size());
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public boolean isRunning() {
        return thread != null;
    }

    @Override
    public int getPhase() {
        return PHASE;
    }

    private void handOverAll() {
        for (Held event = next(); event != null; event = next()) {
            handOver(event);
        }
    }

    /** Waits for the next event; {@code null} once this thread is no longer the one that sends. */
    private Held next() {
        lock.lock();
        try {
            while (thread == Thread.currentThread()) {
                // Only stop() ends this thread, and it takes the thread's place away before it interrupts it. Any other
                // interrupt is what a send left behind, and the next one must not suffer from it.
                Thread.interrupted();
                Held event = waiting.poll();
                if (event != null) {
                    return event;
                }
                try {
                    arrived.await();
                } catch (InterruptedException stopped) {
                    // The loop's condition says whether it was stop().
                }
            }
            return null;
        } finally {
            lock.unlock();
        }
    }

    private void handOver(Held event) {
        String type = event.message.messageType();
        long began = System.nanoTime();
        Pause pause = pauses.get(type);
        if (pause != null && began - pause.until < 0) {
            answered(event, pause.why);
            return;
        }
        try {
            transport.get().publishAsync(event.message).whenComplete((taken, failure) -> answered(event, failure));
            pauses.remove(type);
        } catch (RuntimeException | Error failure) {
            // Whatever one event runs into, the thread goes on with the next.
            if (failure instanceof OutboxTransportException refused && refused.wholeType()) {
                // The other types' events now have this thread for as long as this one kept them waiting.
                long now = System.nanoTime();
                pauses.put(type, new Pause(now + (now - began), refused));
            }
            answered(event, failure);
        }
    }

    /** Gives the event's place back, on whatever thread the answer comes, and counts the event if it was not taken. */
    private void answered(Held event, Throwable failure) {
        lock.lock();
        try {
            if (!held.remove(event)) {
                return; // The host stopped and has dropped it.
            }
            heldBytes -= event.bytes;
            answered.signalAll();
        } finally {
            lock.unlock();
        }
        if (failure != null) {
            Throwable cause = failure instanceof CompletionException && failure.getCause() != null
                ? failure.getCause() : failure;
            dropped(event.message, cause instanceof OutboxTransportException refused ? refused.errorCode() : SEND_FAILED,
                cause);
        }
    }

    private void dropped(CanonicalOutboxMessage message, String code, Throwable failure) {
        try {
            metrics.dropped(message.messageType(), code);
        } catch (RuntimeException uncounted) {
            // Neither the call that published the event, which has committed, nor this queue's thread ends for a meter.
            log.warn("event=event.best_effort_uncounted type={} code={}", message.messageType(), code, uncounted);
        }
        long total;
        lock.lock();
        try {
            Tally tally = tallies.computeIfAbsent(code, reason -> new Tally());
            total = ++tally.dropped;
            long now = System.nanoTime();
            if (total > 1 && now - tally.toldAt < LOG_INTERVAL.toNanos()) {
                return;
            }
            tally.toldAt = now;
        } finally {
            lock.unlock();
        }
        log.warn("event=event.best_effort_dropped type={} event_id={} code={} total={}", message.messageType(),
            message.eventId(), code, total, failure);
    }

    /** An event of the queue. Two of them are never the same, whatever they say. */
    private static final class Held {

        private final CanonicalOutboxMessage message;
        private final long bytes;
        private final long since = System.nanoTime();

        private Held(CanonicalOutboxMessage message) {
            this.message = message;
            this.bytes = (long) PayloadLimit.utf8Bytes(message.payload()) + PayloadLimit.utf8Bytes(message.partitionKey());
        }
    }

    /**
     * An event type the transport could take none of.
     *
     * @param until when it is tried again, as a value of {@link System#nanoTime()}
     * @param why what the transport said
     */
    private record Pause(long until, OutboxTransportException why) {
    }

    /** What was dropped for one reason since the host started, and when the log last said so. */
    private static final class Tally {

        private long dropped;
        private long toldAt;
    }
}
