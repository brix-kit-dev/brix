/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.invocation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.UndeclaredThrowableException;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;

import io.runtime.sdk.plugin.AccessDecision;
import io.runtime.sdk.plugin.CallerIdentity;
import io.runtime.sdk.plugin.CancellationSignal;
import io.runtime.sdk.plugin.InvocationScope;

/** How long the work of a call may still take, and an audit record's own two seconds (waits and connections D390). */
class RunningCallTest {

    private static final Duration LONG = Duration.ofMinutes(10);

    @Test
    void outsideAnyCallThereIsNoDeadline() {
        assertEquals(LONG, RunningCall.timeFor(LONG));
        assertFalse(RunningCall.over());
        assertFalse(RunningCall.inAudit());
    }

    @Test
    void aCallGivesWhatItHasLeftAndNoMore() {
        Duration left = inCall(Duration.ofSeconds(5), () -> RunningCall.timeFor(LONG));

        assertBetween(Duration.ofSeconds(4), left, Duration.ofSeconds(5));
        assertEquals(Duration.ofSeconds(1), inCall(Duration.ofSeconds(5), () -> RunningCall.timeFor(Duration.ofSeconds(1))),
            "less than it has left");
        assertEquals(LONG, RunningCall.timeFor(LONG), "the call has ended");
    }

    @Test
    void aCallWhoseTimeIsUpGivesNone() {
        assertEquals(Duration.ZERO, inCall(Duration.ofMillis(-1), () -> RunningCall.timeFor(LONG)));
        assertTrue(inCall(Duration.ofMillis(-1), RunningCall::over));
        assertFalse(inCall(Duration.ofSeconds(5), RunningCall::over));
    }

    @Test
    void aCallInsideAnotherEndsNoLaterThanTheOuterOne() {
        Duration inner = inCall(Duration.ofSeconds(5), () -> inCall(LONG, () -> RunningCall.timeFor(LONG)));
        Duration shorter = inCall(LONG, () -> inCall(Duration.ofSeconds(5), () -> RunningCall.timeFor(LONG)));
        Duration afterIt = inCall(LONG, () -> {
            inCall(Duration.ofSeconds(5), () -> null);
            return RunningCall.timeFor(Duration.ofMinutes(9));
        });

        assertBetween(Duration.ofSeconds(4), inner, Duration.ofSeconds(5));
        assertBetween(Duration.ofSeconds(4), shorter, Duration.ofSeconds(5));
        assertEquals(Duration.ofMinutes(9), afterIt, "the outer one goes on with its own time");
    }

    @Test
    void aDeadlineBeyondAllMeasureIsStillAhead() {
        for (Instant far : new Instant[] {Instant.MAX, Instant.now().plus(Duration.ofDays(400_000))}) {
            assertEquals(LONG, RunningCall.until(far, () -> RunningCall.timeFor(LONG)), far.toString());
        }
        assertTrue(RunningCall.until(Instant.MIN, RunningCall::over));
    }

    @Test
    void anAuditRecordHasItsTwoSecondsWhateverIsLeftOfTheCall() {
        for (Duration left : new Duration[] {Duration.ofSeconds(-3), Duration.ofMillis(20), LONG}) {
            Duration record = inCall(left, () -> RunningCall.audit(() -> {
                assertTrue(RunningCall.inAudit());
                assertFalse(RunningCall.over());
                return RunningCall.timeFor(LONG);
            }));

            assertBetween(Duration.ofSeconds(1), record, RunningCall.AUDIT);
        }
        assertFalse(inCall(LONG, () -> {
            RunningCall.audit(() -> null);
            return RunningCall.inAudit();
        }), "the call goes on as itself");
        assertBetween(Duration.ofSeconds(1), RunningCall.audit(() -> RunningCall.timeFor(LONG)), RunningCall.AUDIT);
    }

    @Test
    void anInterruptFromBeforeTheAuditWaitsUntilTheRecordIsWritten() {
        Thread.currentThread().interrupt();
        try {
            assertFalse(RunningCall.audit(() -> Thread.currentThread().isInterrupted()));
            assertTrue(Thread.currentThread().isInterrupted(), "the call around it still learns of it");
            assertThrows(IllegalStateException.class, () -> RunningCall.audit(() -> {
                throw new IllegalStateException("not written");
            }));
            assertTrue(Thread.currentThread().isInterrupted(), "also when the record fails");
        } finally {
            Thread.interrupted();
        }
        RunningCall.audit(() -> null);
        assertFalse(Thread.currentThread().isInterrupted(), "it makes none of its own");
    }

    @Test
    void aCheckedExceptionThatAHandlerDoesNotDeclareFailsItsCallLikeAnyOther() {
        // Kotlin and Lombok throw one past the compiler, and who called the handler catches exceptions and Errors only.
        IOException failure = new IOException("no such file");

        UndeclaredThrowableException ended = assertThrows(UndeclaredThrowableException.class,
            () -> inCall(LONG, () -> RunningCall.handle(() -> {
                Undeclared.raise(failure);
                return null;
            })));

        assertSame(failure, ended.getCause());
        assertEquals("The handler threw a checked exception that it does not declare: java.io.IOException: no such file",
            ended.getMessage());
    }

    @Test
    void whatIsAroundAHandlerGetsItsCheckedExceptionAsAnExceptionToo() {
        // The unit of work and the spans within the call tell a failed handler by an exception, not by what it wraps.
        IOException failure = new IOException("no such file");

        UndeclaredThrowableException within = inCall(LONG, () -> assertThrows(UndeclaredThrowableException.class,
            () -> RunningCall.handle(() -> {
                Undeclared.raise(failure);
                return null;
            })));

        assertSame(failure, within.getCause());
    }

    /** Runs {@code work} as the runtime runs a task's attempt that has {@code left} to go. */
    private static <T> T inCall(Duration left, Supplier<T> work) {
        return RuntimeInvocations.within(new RuntimeInvocation(CallerIdentity.service("test-owner"),
            RuntimeInvocation.Kind.TASK, Set.of(), InvocationScope.platform(), AccessDecision.none(), Optional.empty(),
            Instant.now().plus(left), CancellationSignal.none(), 0), work);
    }

    private static void assertBetween(Duration least, Duration actual, Duration most) {
        assertTrue(actual.compareTo(least) >= 0 && actual.compareTo(most) <= 0, () -> actual + " is not between "
            + least + " and " + most);
    }
}
