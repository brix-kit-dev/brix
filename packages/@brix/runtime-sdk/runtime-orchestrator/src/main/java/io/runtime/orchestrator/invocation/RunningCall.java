/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.invocation;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * How long the work on the current thread may still take: the deadline of the call it runs in, which every write inside
 * the call keeps to, whichever module makes it (waits and connections design §3.5, D390).
 *
 * <p>{@link RuntimeInvocations#within} binds it for each call the runtime admits. A call inside another one, such as a
 * query's provider, ends no later than the outer one. Work outside any call, such as the relay's or a cleanup's, has no
 * deadline here.</p>
 *
 * <p>An audit record is a call of its own. It has {@link #AUDIT} from when its writing begins, whatever is left of the
 * call it tells about: a call that ran out of time, or found no free connection, is just the one to write down. Only the
 * runtime begins one, for its own audit writers and for the platform audit's write contract; a plugin has no way to ask
 * for it.</p>
 *
 * @author Runtime SDK Team
 * @since 3.3.0
 */
public final class RunningCall {

    /** How long an audit record may take. */
    public static final Duration AUDIT = Duration.ofSeconds(2);

    /** Farther than any call's deadline: {@link System#nanoTime()} values compare only while they are close enough. */
    private static final long FAR = Duration.ofDays(365).toNanos();

    private static final ThreadLocal<RunningCall> CURRENT = new ThreadLocal<>();

    /** When the call's time is up, as a {@link System#nanoTime()} value. */
    private final long deadline;
    private final boolean audit;

    private RunningCall(long deadline, boolean audit) {
        this.deadline = deadline;
        this.audit = audit;
    }

    /** Runs {@code work} as a call that ends at {@code deadline}, or with the call around it when that ends earlier. */
    static <T> T until(Instant deadline, Supplier<T> work) {
        long left = TimeUnit.NANOSECONDS.convert(Duration.between(Instant.now(), deadline));
        long end = System.nanoTime() + Math.max(-FAR, Math.min(FAR, left));
        RunningCall outer = CURRENT.get();
        return run(new RunningCall(outer != null && outer.deadline - end < 0 ? outer.deadline : end, false), work);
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
        boolean interrupted = Thread.interrupted();
        try {
            return run(new RunningCall(System.nanoTime() + AUDIT.toNanos(), true), record);
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * Returns whether the current thread writes an audit record.
     *
     * @return {@code true} inside {@link #audit}
     */
    public static boolean inAudit() {
        RunningCall current = CURRENT.get();
        return current != null && current.audit;
    }

    /**
     * Returns whether the time of the current call is up, so that nothing of it is written any more.
     *
     * @return {@code true} from its deadline on; {@code false} outside any call
     */
    public static boolean over() {
        RunningCall current = CURRENT.get();
        return current != null && current.deadline - System.nanoTime() <= 0;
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

    private static <T> T run(RunningCall call, Supplier<T> work) {
        RunningCall outer = CURRENT.get();
        CURRENT.set(call);
        try {
            return work.get();
        } finally {
            if (outer == null) {
                CURRENT.remove();
            } else {
                CURRENT.set(outer);
            }
        }
    }
}
