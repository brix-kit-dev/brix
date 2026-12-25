/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.invocation;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Gets a call's thread and database connections back when the call does not end in its time (waits and connections design
 * §2, D386).
 *
 * <ol>
 *   <li>At the deadline the thread is interrupted, which ends what waits for a result or sleeps. A thread that commits is
 *   left alone for five seconds more, after which the commit is cut off; one that writes an audit record is left alone
 *   until that is done, and the record is a call with a deadline of its own.</li>
 *   <li>Two seconds later the connections the call was lent are taken back: the statement that runs is cancelled, the
 *   database has two seconds to end it, the runtime looks where the thread is, and the connections are closed. Their row
 *   locks go, the pool fills up again, and what the thread does with them afterwards fails.</li>
 *   <li>Three seconds later the runtime gives the thread up: it logs where the thread is, counts it until it is back,
 *   and the host's alert says so. Whoever can go on without the thread does ({@link RunningCall#replaceable}). Only the
 *   plugin's repair and a restart of the host end such a thread (root BRX-RS-LIFE-006).</li>
 * </ol>
 * <p>Every step counts from when the one before it was really done, so a host that stood still for a while does not take
 * them all at once. One thread keeps the time for all calls and never waits itself: what talks to the database runs on
 * threads of its own for each call.</p>
 */
final class CallWatch {

    /** How long a thread that was told to stop has before the call's connections are taken back. */
    private static final Duration STOPS_WITHIN = Duration.ofSeconds(2);
    /** How long the database has to end a statement that was cancelled. */
    private static final Duration CANCELS_WITHIN = Duration.ofSeconds(2);
    /** How long the thread has to come back once its connections are gone. */
    private static final Duration RETURNS_WITHIN = Duration.ofSeconds(3);
    /** How long past the deadline a commit may go without an answer. */
    private static final Duration COMMITS_WITHIN = Duration.ofSeconds(5);
    /** How soon the runtime looks whether the thread has left the driver, and how often in the end: a look has its price. */
    private static final long LOOKS_FIRST_MS = 5;
    private static final long LOOKS_LAST_MS = 100;
    /** How often the runtime asks for a thread that it cannot give up yet. */
    private static final Duration ASKS_AGAIN = Duration.ofSeconds(1);

    private static final Logger log = LoggerFactory.getLogger(CallWatch.class);
    private static final AtomicReference<CallMetrics> METRICS = new AtomicReference<>(CallMetrics.NOOP);
    private static final ScheduledThreadPoolExecutor CLOCK = clock();

    private final RunningCall call;
    /** Its monitor guards everything below. */
    private final CallThread thread;
    private ScheduledFuture<?> next;
    /** The step that was due while the thread had to be left alone. */
    private Runnable due;
    private boolean ended;
    private boolean interrupted;
    private boolean givenUp;

    CallWatch(RunningCall call) {
        this.call = call;
        this.thread = call.thread();
    }

    static CallMetrics.Installation measuredBy(CallMetrics metrics) {
        Objects.requireNonNull(metrics, "metrics must not be null");
        METRICS.set(metrics);
        return () -> METRICS.compareAndSet(metrics, CallMetrics.NOOP);
    }

    /** The call begins, on its thread. */
    void begin() {
        synchronized (thread) {
            next = CLOCK.schedule(step(this::stop), call.deadline() - System.nanoTime(), TimeUnit.NANOSECONDS);
        }
    }

    /**
     * The call ended, on its thread. An interrupt that the watch sent, and that nobody has taken notice of, does not go
     * on to what the thread does next, unless a call around this one was told to stop as well.
     */
    void end() {
        boolean back;
        synchronized (thread) {
            ended = true;
            if (next != null) {
                next.cancel(false);
            }
            due = null;
            if (interrupted) {
                Thread.interrupted();
                if (call.outer() != null) {
                    call.outer().interruptAgainIfStopped();
                }
            }
            back = givenUp;
        }
        if (back) {
            log.info("event=call.thread_back {}", call.name());
            counted(metrics -> metrics.stuck(call.name().module(), call.name().kind(), call.name().entry(), -1));
        }
    }

    /** Whether the thread was told to stop. The caller holds the thread's monitor. */
    boolean hasInterrupted() {
        return interrupted && !ended;
    }

    /**
     * The thread need not be left alone any more, so the step that was due comes now. The caller holds the thread's
     * monitor.
     *
     * @param committed whether the call's own unit of work has committed: the call is done but for its answer then, and
     *     has a moment for that
     */
    void goOn(boolean committed) {
        if (due != null) {
            Runnable step = due;
            due = null;
            follow(step, committed ? STOPS_WITHIN : Duration.ZERO);
        }
    }

    private void stop() {
        synchronized (thread) {
            if (ended) {
                return;
            }
            if (thread.leftAlone()) {
                due = this::stop;
                LentConnection committing = thread.committing();
                if (committing != null) {
                    follow(() -> cutOff(committing), COMMITS_WITHIN);
                }
                return;
            }
            interrupted = true;
            thread.interrupt();
            follow(this::takeBack, STOPS_WITHIN);
        }
    }

    private void cutOff(LentConnection committing) {
        synchronized (thread) {
            if (ended || due == null) {
                return;
            }
            follow(this::giveUp, RETURNS_WITHIN);
            if (thread.committing() != committing || !thread.cutOff()) {
                // The watch of a call around this one, or inside it, has cut the same commit off.
                return;
            }
        }
        release(List.of(committing), () -> log.warn("event=call.commit_cut_off {} reason=the database did not answer, so "
            + "nobody knows what became of it", call.name()), () -> { });
    }

    private void takeBack() {
        List<LentConnection> taken;
        synchronized (thread) {
            if (ended) {
                return;
            }
            if (thread.leftAlone()) {
                due = this::takeBack;
                return;
            }
            taken = thread.takeBack(call);
            if (taken.isEmpty()) {
                // It has none, or the watch of a call around this one was here first.
                follow(this::giveUp, RETURNS_WITHIN);
                return;
            }
        }
        release(taken, () -> look(taken), this::awaitTheThread);
    }

    /** The thread has a moment to come back once its connections are closed. */
    private void awaitTheThread() {
        synchronized (thread) {
            if (!ended) {
                follow(this::giveUp, RETURNS_WITHIN);
            }
        }
    }

    /** Ends the statement that runs, and looks whose doing it is that the thread is not back. */
    private void look(List<LentConnection> taken) {
        boolean silent = staysInDriver(taken.get(0));
        synchronized (thread) {
            if (silent && !ended) {
                thread.databaseSilent();
            }
        }
        counted(metrics -> metrics.takenBack(call.name().module(), call.name().kind(), call.name().entry()));
        log.warn("event=call.taken_back {} connections={} database_silent={}", call.name(), taken.size(), silent);
    }

    /**
     * Cancels the statement that runs on a connection that was taken, and waits until the thread has left the driver.
     *
     * @return whether it is still there when the database's time to end the statement is up. An answer to the cancel says
     *     nothing: when a single session hangs, the server answers everybody else.
     */
    private boolean staysInDriver(LentConnection connection) {
        if (hasEnded() || !thread.inDriver()) {
            return false;
        }
        long end = System.nanoTime() + CANCELS_WITHIN.toNanos();
        // It takes another connection to the server, for which the driver may wait longer than the statement is given here.
        if (!started("brix-call-cancel", step(connection::cancelStatement))) {
            connection.cancelStatement();
        }
        long millis = LOOKS_FIRST_MS;
        while (!hasEnded() && thread.inDriver()) {
            if (end - System.nanoTime() <= 0) {
                return true;
            }
            pause(millis);
            millis = Math.min(2 * millis, LOOKS_LAST_MS);
        }
        return false;
    }

    private boolean hasEnded() {
        synchronized (thread) {
            return ended;
        }
    }

    private void giveUp() {
        StackTraceElement[] where;
        synchronized (thread) {
            if (ended || givenUp) {
                // It was given up in a commit that was cut off, came back from that and is stuck elsewhere now.
                return;
            }
            if (thread.leftAlone() || call.isWaiting()) {
                // A wait for a connection, a commit and an audit record all have an end.
                follow(this::giveUp, ASKS_AGAIN);
                return;
            }
            givenUp = !thread.isLateInside(call);
            where = thread.stack();
            if (!givenUp) {
                // It is stuck in a call inside this one: it is reported once, as that one's.
                follow(this::giveUp, ASKS_AGAIN);
            }
        }
        if (!givenUp) {
            call.threadGivenUp();
            return;
        }
        counted(metrics -> metrics.stuck(call.name().module(), call.name().kind(), call.name().entry(), 1));
        Throwable stack = new Throwable("where the thread is");
        stack.setStackTrace(where);
        log.error("event=call.thread_stuck {} reason=what it runs ignores the interrupt and keeps the thread until it "
            + "returns: repair the plugin and restart the host", call.name(), stack);
        call.threadGivenUp();
    }

    /** The step that comes next, in place of any other. The caller holds the thread's monitor. */
    private void follow(Runnable step, Duration in) {
        next.cancel(false);
        next = CLOCK.schedule(step(step), in.toNanos(), TimeUnit.NANOSECONDS);
    }

    /**
     * Closes the connections that were taken, on a thread of its own because {@code first} talks to the database before.
     * When there is no thread to be had they are closed at once.
     */
    private void release(List<LentConnection> taken, Runnable first, Runnable then) {
        if (started("brix-call-release", step(() -> {
            try {
                first.run();
            } finally {
                close(taken, then);
            }
        }))) {
            return;
        }
        close(taken, then);
        log.error("event=call.release_without_thread {} connections={}", call.name(), taken.size());
    }

    /**
     * Closes every connection that was taken, whatever becomes of the others: the call's thread has lost them, so nobody
     * else would.
     */
    private void close(List<LentConnection> taken, Runnable then) {
        Throwable failed = null;
        for (LentConnection connection : taken) {
            try {
                connection.end();
            } catch (RuntimeException | Error failure) {
                failed = failure;
            }
        }
        then.run();
        if (failed != null) {
            log.error("event=call.connection_not_ended {}", call.name(), failed);
        }
    }

    /** Runs {@code work} on a thread of its own, unless the host can start no more of them. */
    private static boolean started(String name, Runnable work) {
        try {
            Thread thread = new Thread(work, name);
            thread.setDaemon(true);
            thread.start();
            return true;
        } catch (OutOfMemoryError noThread) {
            return false;
        }
    }

    private static void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException nobodyDoes) {
            Thread.currentThread().interrupt();
        }
    }

    private static Runnable step(Runnable step) {
        return () -> {
            try {
                step.run();
            } catch (RuntimeException | Error failure) {
                log.error("event=call.watch_failed", failure);
            }
        };
    }

    private static void counted(Consumer<CallMetrics> count) {
        try {
            count.accept(METRICS.get());
        } catch (RuntimeException failure) {
            log.debug("A call past its deadline was not counted", failure);
        }
    }

    private static ScheduledThreadPoolExecutor clock() {
        ScheduledThreadPoolExecutor clock = new ScheduledThreadPoolExecutor(1, task -> {
            Thread thread = new Thread(task, "brix-call-watch");
            thread.setDaemon(true);
            return thread;
        });
        clock.setRemoveOnCancelPolicy(true);
        return clock;
    }
}
