/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.invocation;

import java.lang.reflect.UndeclaredThrowableException;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.runtime.sdk.capability.PersistenceCapabilityException;

/**
 * The call the current thread works for: how long it may still take, what it holds of the database, and whose doing it
 * is when it does not end in its time (waits and connections design §2, §3.1 and §3.5, D386, D387 and D390).
 *
 * <p>{@link RuntimeInvocations} binds one for each call the runtime admits. Every write inside the call keeps to its
 * deadline, whichever module makes it. A call inside another one, such as a query's provider, ends no later than the
 * outer one. Work outside any call, such as the relay's or a cleanup's, has no deadline here.</p>
 *
 * <p>The runtime watches the calls it admits ({@link CallWatch}): from its deadline on a call's thread is told to stop,
 * then its database connections are taken back, and what its handler returns or throws counts no more. The runtime says
 * why the time ran out, by the first of these that holds:</p>
 * <ol>
 *   <li>the call's own commit was answered: the commit counts, and a commit that got no answer at all has an unknown
 *   outcome, for which the database answers;</li>
 *   <li>the handler had not begun, its last wait for a connection got none, or its thread was still in the database's
 *   driver when the statement had been cancelled for two seconds: the database did not answer;</li>
 *   <li>anything else: the handler took too long.</li>
 * </ol>
 * <p>What a handler threw before the deadline is what the call ends with, however long the rollback takes.</p>
 *
 * <p>An audit record is a call of its own. It has {@link #AUDIT} from when its writing begins, whatever is left of the
 * call it tells about: a call that ran out of time, or found no free connection, is just the one to write down. While it
 * is being written the call it tells about is left alone. Only the runtime begins one, for its own audit writers and for
 * the platform audit's write contract; a plugin has no way to ask for it.</p>
 *
 * <p>What a request reads before its endpoint is called, such as to check its token, is watched too ({@link #admission}).
 * It has {@link #ADMISSION} in all.</p>
 *
 * @author Runtime SDK Team
 * @since 3.3.0
 */
public final class RunningCall {

    /** How long an audit record may take. */
    public static final Duration AUDIT = Duration.ofSeconds(2);

    /** How long the database work of a request may take in all before its endpoint is called. */
    public static final Duration ADMISSION = Duration.ofSeconds(5);

    /** Farther than any call's deadline: {@link System#nanoTime()} values compare only while they are close enough. */
    private static final long FAR = Duration.ofDays(365).toNanos();

    private static final Logger log = LoggerFactory.getLogger(RunningCall.class);

    private static final ThreadLocal<RunningCall> CURRENT = new ThreadLocal<>();
    private static final ThreadLocal<Admission> ADMITTING = new ThreadLocal<>();
    private static final ThreadLocal<Runnable> GOES_ON = new ThreadLocal<>();

    /** What a call is to the runtime. One that is only {@code BOUNDED} has a deadline and is not watched past it. */
    private enum Purpose { BOUNDED, HANDLER, ADMISSION, AUDIT }

    /** What the call is at: its handler, or a step of the runtime's own before or after it. */
    private enum Step { BEFORE_HANDLER, HANDLER, AFTER_HANDLER }

    /** What became of the commit of the call's own unit of work. */
    private enum Commit { NONE, UNDER_WAY, ANSWERED, CUT_OFF }

    /** What a watched call is named in logs and meters. */
    record Name(String module, String kind, String entry, String traceId) {

        @Override
        public String toString() {
            return "module=" + module + " kind=" + kind + " entry=" + entry + " traceId=" + traceId;
        }
    }

    private final Name name;
    /** The call around this one, which ends no earlier; {@code null} for the outermost one and for an audit record. */
    private final RunningCall outer;
    /** What this call shares with those around it and inside it. Its monitor guards what is said to be. */
    private final CallThread thread;
    /** When the call's time is up, as a {@link System#nanoTime()} value. */
    private final long deadline;
    private final Purpose purpose;
    /** What the caller gets when the handler took too long; {@code null} when the runtime does not judge the call. */
    private final Function<Throwable, RuntimeException> late;
    /** Follows the call past its deadline; {@code null} when it is not watched. */
    private final CallWatch watch;
    /** Goes on without the thread once it is given up; {@code null} when nobody does, or did already. */
    private Runnable goesOn;

    /** Only the call's own thread uses it, as the next one. */
    private Step step = Step.BEFORE_HANDLER;
    private boolean failedInTime;
    /** Whether the thread waits for a connection now, and whether its last wait got none. */
    private volatile boolean waiting;
    private volatile boolean gotNone;
    /** Guarded by {@link #thread}, as is the next one. */
    private Commit commit = Commit.NONE;
    private boolean databaseSilent;

    private RunningCall(Name name, RunningCall outer, long deadline, Purpose purpose,
            Function<Throwable, RuntimeException> late) {
        this.name = name;
        this.outer = outer;
        this.thread = outer == null ? new CallThread() : outer.thread;
        this.deadline = deadline;
        this.purpose = purpose;
        this.late = late;
        this.watch = purpose == Purpose.BOUNDED ? null : new CallWatch(this);
    }

    /**
     * Runs work as a call that ends at a deadline, or with the call around it when that ends earlier. Nobody watches
     * it: what it does asks {@link #over} by itself.
     *
     * @param deadline the deadline
     * @param work the work
     * @param <T> result type
     * @return what {@code work} returns
     */
    public static <T> T until(Instant deadline, Supplier<T> work) {
        RunningCall outer = CURRENT.get();
        return run(new RunningCall(null, outer, end(outer, Duration.between(Instant.now(), deadline)), Purpose.BOUNDED,
            null), work);
    }

    /**
     * Runs {@code work} as a call that the runtime watches past its deadline.
     *
     * @param name what the call is named in logs and meters
     * @param timeout how long it may take, or as long as the call around it when that has less left
     * @param late what the caller gets when the handler took too long, given what the work threw
     * @param work the work, which runs the handler through {@link #handle}
     */
    static <T> T watched(Name name, Duration timeout, Function<Throwable, RuntimeException> late, Supplier<T> work) {
        RunningCall outer = CURRENT.get();
        ADMITTING.remove();
        RunningCall call = new RunningCall(name, outer, end(outer, timeout), Purpose.HANDLER, late);
        call.goesOn = outer == null ? GOES_ON.get() : null;
        return run(call, work);
    }

    /**
     * Runs work for somebody who goes on without the current thread once the runtime has given it up: a subscription
     * whose handler does not return parks the message and takes another thread for the next one.
     *
     * @param goesOn what happens then, before the thread is back if it ever is. The runtime's clock runs it, so it must
     *     not wait for anything
     * @param work the work, which has the runtime watch each call it makes
     * @param <T> result type
     * @return what {@code work} returns
     */
    public static <T> T replaceable(Runnable goesOn, Supplier<T> work) {
        Objects.requireNonNull(goesOn, "goesOn must not be null");
        GOES_ON.set(goesOn);
        try {
            return work.get();
        } finally {
            GOES_ON.remove();
        }
    }

    /**
     * Writes an audit record, as a call of its own. An interrupt from before asked the call around it to stop, not the
     * record: the thread has it back afterwards.
     *
     * @param record writes the record
     * @param <T> result type
     * @return what {@code record} returns
     */
    public static <T> T audit(Supplier<T> record) {
        Objects.requireNonNull(record, "record must not be null");
        RunningCall told = CURRENT.get();
        if (told != null) {
            told.thread.auditBegins();
        }
        boolean interrupted = Thread.interrupted();
        Name name = new Name(told == null || told.name == null ? "host" : told.name.module(), "audit", "audit", null);
        RunningCall written = new RunningCall(name, null, end(null, AUDIT), Purpose.AUDIT, null);
        try {
            return run(written, record);
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
            if (told != null) {
                told.thread.auditEnds(told, written.isKeptByDatabase());
            }
        }
    }

    /**
     * Gives the database work of the current thread {@link #ADMISSION} in all, from when it first begins until an
     * endpoint is called or the returned handle is closed.
     *
     * @return ends it
     */
    public static Admission admission() {
        Admission admission = new Admission();
        ADMITTING.set(admission);
        return admission;
    }

    /**
     * Runs a unit of work: as part of the current call, or, outside any call, as the request's admission when the
     * thread is at that. Then the runtime watches it, and what does not end in time was the database's doing.
     *
     * @param work the unit of work
     * @param <T> result type
     * @return what {@code work} returns
     */
    public static <T> T admitted(Supplier<T> work) {
        Admission admission = ADMITTING.get();
        if (admission == null || CURRENT.get() != null) {
            return work.get();
        }
        Name name = new Name("host", "admission", "admission", null);
        return run(new RunningCall(name, null, admission.end(), Purpose.ADMISSION, failure -> unavailable(name, failure)),
            work);
    }

    /**
     * Runs the handler of the current call. What it throws before the deadline is what the call ends with.
     *
     * @param handler runs the handler and waits for its answer
     * @param <T> result type
     * @return what {@code handler} returns
     */
    public static <T> T handle(Supplier<T> handler) {
        RunningCall call = CURRENT.get();
        if (call == null) {
            return handler.get();
        }
        call.step = Step.HANDLER;
        try {
            return handler.get();
        } catch (Throwable failure) {
            call.failedInTime = !call.isOver();
            throw unchecked(failure);
        }
    }

    /**
     * Runs a step of the runtime's own in the current call once its handler has ended, such as recording what the handler
     * refused. When the time runs out in it, that is not the handler's doing; when it was up before, it is.
     *
     * @param work the step, with a unit of work of its own
     * @param <T> result type
     * @return what {@code work} returns
     */
    public static <T> T afterHandler(Supplier<T> work) {
        RunningCall call = CURRENT.get();
        if (call != null) {
            call.failedInTime = false;
            if (!call.isOver()) {
                call.step = Step.AFTER_HANDLER;
            }
        }
        return work.get();
    }

    /**
     * Says for whom a transaction that begins now runs. Its connection may be needed only later, when the thread is in
     * another call that has joined the transaction, or when the handler has begun.
     *
     * @return the borrower of the transaction's connection
     */
    public static Borrower borrower() {
        RunningCall current = CURRENT.get();
        return new Borrower(current, current != null && current.step != Step.HANDLER);
    }

    /**
     * Returns whether the current thread writes an audit record.
     *
     * @return {@code true} inside {@link #audit}
     */
    public static boolean inAudit() {
        RunningCall current = CURRENT.get();
        return current != null && current.purpose == Purpose.AUDIT;
    }

    /**
     * Returns what the host does the current thread's work for: what it called first, inside which the thread has called
     * whatever it is in now.
     *
     * @return the endpoint, event, command, task or query, or {@code null} where the work is the host's own: outside any
     *     call, before a request's endpoint is called and in an audit record
     */
    public static Entry entry() {
        RunningCall outermost = CURRENT.get();
        if (outermost == null) {
            return null;
        }
        while (outermost.outer != null) {
            outermost = outermost.outer;
        }
        return outermost.purpose == Purpose.HANDLER
            ? new Entry(outermost.name.module(), outermost.name.kind(), outermost.name.entry()) : null;
    }

    /**
     * Returns whether the time of the current call is up, so that nothing of it is written any more.
     *
     * @return {@code true} from its deadline on; {@code false} outside any call
     */
    public static boolean over() {
        RunningCall current = CURRENT.get();
        return current != null && current.isOver();
    }

    /**
     * Returns how long something may take that is given {@code most}: no longer than the current call has left.
     *
     * @param most the longest it may take on its own
     * @return {@code most}, or what is left of the call when that is less; zero when the time is up
     */
    public static Duration timeFor(Duration most) {
        RunningCall current = CURRENT.get();
        if (current == null) {
            return most;
        }
        Duration left = Duration.ofNanos(Math.max(0, current.deadline - System.nanoTime()));
        return left.compareTo(most) < 0 ? left : most;
    }

    /** Says that the current thread begins to wait for a database connection. */
    public static void waits() {
        for (RunningCall call = CURRENT.get(); call != null; call = call.outer) {
            call.waiting = true;
        }
    }

    /**
     * Says that the current thread waits for a database connection no more.
     *
     * @param given whether it got one
     */
    public static void waited(boolean given) {
        for (RunningCall call = CURRENT.get(); call != null; call = call.outer) {
            call.gotNone = !given;
            call.waiting = false;
        }
    }

    /**
     * Interrupts the current thread once more when a call it works for has been told to stop: for whoever clears an
     * interrupt of its own and cannot tell the two apart.
     */
    public static void interruptAgain() {
        RunningCall current = CURRENT.get();
        if (current != null) {
            synchronized (current.thread) {
                current.interruptAgainIfStopped();
            }
        }
    }

    /**
     * Lends a database connection to a call, which is taken back when the call does not end in time.
     *
     * @param borrower for whom the transaction runs that needs the connection
     * @param connection the connection
     * @return what the connection says of itself from now on, or {@code null} when the call's time is up: it is not lent
     *     then and goes back at once
     */
    public static Loan lend(Borrower borrower, LentConnection connection) {
        Objects.requireNonNull(connection, "connection must not be null");
        RunningCall call = borrower.call();
        if (call == null) {
            return Loan.OUTSIDE_ANY_CALL;
        }
        return over() ? null : call.thread.lend(call, borrower.beforeHandler(), connection);
    }

    /**
     * Sends the counts of calls that ran past their deadline to {@code metrics} until the returned handle is closed or
     * another host of this process sends them elsewhere.
     *
     * @param metrics counts them
     * @return ends it
     */
    public static CallMetrics.Installation measuredBy(CallMetrics metrics) {
        return CallWatch.measuredBy(metrics);
    }

    Name name() {
        return name;
    }

    CallThread thread() {
        return thread;
    }

    RunningCall outer() {
        return outer;
    }

    CallWatch watch() {
        return watch;
    }

    long deadline() {
        return deadline;
    }

    boolean isOver() {
        return deadline - System.nanoTime() <= 0;
    }

    boolean isWaiting() {
        return waiting;
    }

    /** Whether this call is {@code other} or one that runs inside it. */
    boolean isIn(RunningCall other) {
        for (RunningCall call = this; call != null; call = call.outer) {
            if (call == other) {
                return true;
            }
        }
        return false;
    }

    /**
     * Begins a commit in this call, unless its time is up: then nothing of it is committed any more. The caller holds
     * the monitor of {@link #thread}, as for the other methods about commits.
     *
     * @param own whether the call's own unit of work commits, and not that of a module its handler called
     */
    boolean commits(boolean own) {
        for (RunningCall call = this; call != null; call = call.outer) {
            if (call.watch != null && call.isOver()) {
                return false;
            }
        }
        if (own && step != Step.BEFORE_HANDLER) {
            commit = Commit.UNDER_WAY;
        }
        return true;
    }

    /** The commit under way was answered, or failed. One that was cut off is known only when it did succeed. */
    void committed(boolean succeeded) {
        if (commit == Commit.UNDER_WAY || commit == Commit.CUT_OFF && succeeded) {
            commit = Commit.ANSWERED;
        }
        for (RunningCall call = this; call != null; call = call.outer) {
            if (call.watch != null) {
                call.watch.goOn(call.commit == Commit.ANSWERED);
            }
        }
    }

    /** The commit under way was cut off: the connection it runs on is gone, and nobody knows what became of it. */
    void commitCutOff() {
        if (commit == Commit.UNDER_WAY) {
            commit = Commit.CUT_OFF;
        }
    }

    /** The runtime gave the thread up: whoever goes on without it does so now. Only the watch's clock calls this. */
    void threadGivenUp() {
        Runnable next = goesOn;
        goesOn = null;
        if (next != null) {
            next.run();
        }
    }

    /** The database did not answer, so this call's time ran out. */
    void databaseSilent() {
        databaseSilent = true;
    }

    /** Whether the database did not answer this call, or had no connection for it. */
    private boolean isKeptByDatabase() {
        synchronized (thread) {
            return databaseSilent || gotNone;
        }
    }

    /** Sends the interrupt of a call that has been told to stop once more. */
    void interruptAgainIfStopped() {
        for (RunningCall call = this; call != null; call = call.outer) {
            if (call.watch != null && call.watch.hasInterrupted()) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    /**
     * What the caller gets for a call that failed: the failure itself, unless the call's time was up. Running out of
     * memory is the host's failure and never the call's.
     */
    private RuntimeException judged(Throwable failure) {
        boolean itself;
        boolean database;
        synchronized (thread) {
            itself = late == null || !isOver() || commit == Commit.ANSWERED || failedInTime
                || FatalErrors.isFatal(failure);
            database = step != Step.HANDLER || commit == Commit.CUT_OFF || isKeptByDatabase();
        }
        if (itself) {
            return unchecked(failure);
        }
        RuntimeException answer = database ? unavailable(name, failure) : late.apply(failure);
        log.warn("event=call.late {} reason={} ended_with={}", name, database ? "database" : "handler",
            failure.getClass().getName());
        return answer;
    }

    /**
     * The failure as who called the handler can catch it. A checked exception, which no handler declares but Kotlin and
     * Lombok throw past the compiler, comes in an exception, as Spring's transactions have it: the thread of a
     * subscription would die of it, with its message still on its hands.
     */
    private static RuntimeException unchecked(Throwable failure) {
        if (failure instanceof Error error) {
            throw error;
        }
        return failure instanceof RuntimeException exception ? exception : new UndeclaredThrowableException(failure,
            "The handler threw a checked exception that it does not declare: " + failure);
    }

    private static RuntimeException unavailable(Name name, Throwable failure) {
        return new PersistenceCapabilityException(PersistenceCapabilityException.Code.UNAVAILABLE,
            Map.of("owner", name.module()), failure);
    }

    private static long end(RunningCall outer, Duration timeout) {
        long left = TimeUnit.NANOSECONDS.convert(timeout);
        long end = System.nanoTime() + Math.max(-FAR, Math.min(FAR, left));
        return outer != null && outer.deadline - end < 0 ? outer.deadline : end;
    }

    private static <T> T run(RunningCall call, Supplier<T> work) {
        RunningCall before = CURRENT.get();
        CURRENT.set(call);
        call.thread.isIn(call);
        try {
            if (call.watch != null) {
                call.watch.begin();
            }
            return work.get();
        } catch (Throwable failure) {
            throw call.judged(failure);
        } finally {
            if (call.watch != null) {
                call.watch.end();
            }
            call.thread.isIn(call.outer);
            if (before == null) {
                CURRENT.remove();
            } else {
                CURRENT.set(before);
            }
        }
    }

    /**
     * What the host calls a module for.
     *
     * @param module the plugin's id
     * @param kind the {@link RuntimeInvocation.Kind} in lower case, as logs and meters name it
     * @param id the endpoint's, handler's or task's id, or the query's type
     */
    public record Entry(String module, String kind, String id) {

        /**
         * Returns whether it is an endpoint: somebody waits for the answer then, on a thread of the web server.
         *
         * @return {@code true} for an endpoint
         */
        public boolean isRequest() {
            return RuntimeInvocations.nameOf(RuntimeInvocation.Kind.HTTP).equals(kind);
        }
    }

    /**
     * For whom a transaction runs, and with it the connection it needs.
     *
     * @param call the call the transaction began in, or {@code null} outside any call
     * @param beforeHandler whether it began before the call's handler did, so that it is the call's own and not that of a
     *     module the handler calls
     */
    public record Borrower(RunningCall call, boolean beforeHandler) {
    }

    /** The time a request has for the database before its endpoint is called. */
    public static final class Admission implements AutoCloseable {

        private Long end;

        private Admission() {
        }

        private long end() {
            if (end == null) {
                end = RunningCall.end(null, ADMISSION);
            }
            return end;
        }

        @Override
        public void close() {
            ADMITTING.remove();
        }
    }
}
