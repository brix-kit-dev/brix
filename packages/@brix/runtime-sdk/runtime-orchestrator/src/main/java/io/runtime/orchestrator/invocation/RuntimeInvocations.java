/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.invocation;

import java.time.Duration;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;

import io.runtime.sdk.plugin.TraceContext;

/**
 * The call the current thread's handler is running in.
 *
 * <p>L2B private carrier (multi-tenant §11.1 allows one): dispatchers bind a {@link RuntimeInvocation} around each
 * handler and restore the previous one afterwards. Plugins cannot reach it; they get their context through the
 * typed invocation their handler receives.</p>
 *
 * @author Runtime SDK Team
 * @since 3.3.0
 */
public final class RuntimeInvocations {

    private static final ThreadLocal<RuntimeInvocation> CURRENT = new ThreadLocal<>();

    private RuntimeInvocations() {
    }

    /**
     * Runs work in a call, restoring the previous call afterwards. What the work writes, itself or through another
     * module, keeps to the call's deadline ({@link RunningCall}).
     *
     * @param invocation the call
     * @param work the handler work
     * @param <T> result type
     * @return the work's result
     */
    public static <T> T within(RuntimeInvocation invocation, Supplier<T> work) {
        Objects.requireNonNull(invocation, "invocation must not be null");
        Objects.requireNonNull(work, "work must not be null");
        return bound(invocation, () -> RunningCall.until(invocation.deadline(), work));
    }

    /**
     * Runs work in a call as {@link #within} does, and gets its thread and its database connections back when it does not
     * end in its time ({@link RunningCall}). From the deadline on the caller gets, instead of what the work returns or
     * throws, {@code late} when the handler took too long and {@code persistence.unavailable} when the database did not
     * answer. For a query the gateway makes {@code query.deadline_exceeded} of either, and keeps it as the cause.
     *
     * @param invocation the call
     * @param entry the endpoint's id or the query's type, which logs and meters name
     * @param timeout how long the call may take
     * @param late what the caller gets when the handler took too long, given what the work threw
     * @param work the handler work, with the handler itself run by {@link RunningCall#handle}
     * @param <T> result type
     * @return the work's result
     */
    public static <T> T watched(RuntimeInvocation invocation, String entry, Duration timeout,
            Function<Throwable, RuntimeException> late, Supplier<T> work) {
        Objects.requireNonNull(invocation, "invocation must not be null");
        Objects.requireNonNull(entry, "entry must not be null");
        Objects.requireNonNull(timeout, "timeout must not be null");
        Objects.requireNonNull(late, "late must not be null");
        Objects.requireNonNull(work, "work must not be null");
        RunningCall.Name name = new RunningCall.Name(invocation.caller().pluginId(), nameOf(invocation.kind()), entry,
            traceId(invocation));
        return bound(invocation, () -> RunningCall.watched(name, timeout, late, work));
    }

    /** What logs and meters call a kind of call. */
    static String nameOf(RuntimeInvocation.Kind kind) {
        return kind.name().toLowerCase(Locale.ROOT);
    }

    /** The trace id of a call for the log, or {@code null}: the second field of its {@code traceparent}. */
    private static String traceId(RuntimeInvocation invocation) {
        String[] fields = invocation.trace().map(TraceContext::traceparent).orElse("").split("-");
        return fields.length > 1 ? fields[1] : null;
    }

    private static <T> T bound(RuntimeInvocation invocation, Supplier<T> work) {
        RuntimeInvocation previous = CURRENT.get();
        CURRENT.set(invocation);
        try {
            return work.get();
        } finally {
            if (previous == null) {
                CURRENT.remove();
            } else {
                CURRENT.set(previous);
            }
        }
    }

    /**
     * Returns the call of the current thread.
     *
     * @return the call, or empty outside any admitted call
     */
    public static Optional<RuntimeInvocation> current() {
        return Optional.ofNullable(CURRENT.get());
    }

    /**
     * Returns whether the current thread runs a query's provider, where side effects are refused
     * (root BRX-RS-MESSAGE-002).
     *
     * @return {@code true} inside a query
     */
    public static boolean inQuery() {
        RuntimeInvocation current = CURRENT.get();
        return current != null && current.kind() == RuntimeInvocation.Kind.QUERY;
    }
}
