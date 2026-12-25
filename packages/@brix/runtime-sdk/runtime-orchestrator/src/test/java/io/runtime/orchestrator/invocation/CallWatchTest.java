/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.invocation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Supplier;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.postgresql.StandInDriver;

import io.runtime.sdk.capability.PersistenceCapabilityException;

/**
 * What the runtime does with a call that does not end in its time, and whose doing it says that was (waits and
 * connections design §2, D386). The connections are stand-ins here; the persistence adapter's tests have real ones.
 *
 * <p>Every case takes seconds, so all of them run at once, each on a thread of its own, before the first test looks at
 * what became of its case.</p>
 */
class CallWatchTest {

    private static final Duration TIME = Duration.ofSeconds(1);
    /** More than any step takes on a busy machine, less than the next step is away. */
    private static final double LATER = 1.5;

    private static final Map<String, Ended> ENDED = new ConcurrentHashMap<>();
    private static final Recorder METRICS = new Recorder();
    private static CallMetrics.Installation installed;

    /** What the caller gets when the runtime says that the handler took too long. */
    private static final class TooLong extends RuntimeException {

        private static final long serialVersionUID = 1L;

        TooLong(Throwable cause) {
            super(cause);
        }
    }

    /** How a case ended: after how many seconds, with what, and what was left on its thread. */
    private record Ended(double seconds, Object answer, RuntimeException failure, boolean interrupted,
            List<Object> seen) {
    }

    @BeforeAll
    static void runEveryCase() throws Exception {
        // The build runs a class that failed once more, in the same JVM.
        ENDED.clear();
        METRICS.clear();
        installed = RunningCall.measuredBy(METRICS);
        Map<String, Case> cases = Map.ofEntries(
            Map.entry("waits for a result", CallWatchTest::waitsForAResult),
            Map.entry("ignores the interrupt until its connection is gone", CallWatchTest::ignoresTheInterrupt),
            Map.entry("a connection cannot be ended", CallWatchTest::aConnectionCannotBeEnded),
            Map.entry("the cancel takes long", CallWatchTest::theCancelTakesLong),
            Map.entry("never comes back for a while", CallWatchTest::neverComesBackForAWhile),
            Map.entry("its query never comes back for a while", CallWatchTest::itsQueryNeverComesBackForAWhile),
            Map.entry("commits late", CallWatchTest::commitsLate),
            Map.entry("commits and gets no answer", CallWatchTest::commitsAndGetsNoAnswer),
            Map.entry("wants to commit too late", CallWatchTest::wantsToCommitTooLate),
            Map.entry("another module commits late", CallWatchTest::anotherModuleCommitsLate),
            Map.entry("another module's commit is cut off", CallWatchTest::anotherModulesCommitIsCutOff),
            Map.entry("a commit inside it is cut off", CallWatchTest::aCommitInsideItIsCutOff),
            Map.entry("writes an audit record", CallWatchTest::writesAnAuditRecord),
            Map.entry("its record gets no answer", CallWatchTest::itsRecordGetsNoAnswer),
            Map.entry("its record gets no connection", CallWatchTest::itsRecordGetsNoConnection),
            Map.entry("its query is late", CallWatchTest::itsQueryIsLate),
            Map.entry("both are late", CallWatchTest::bothAreLate),
            Map.entry("both are late and hold connections", CallWatchTest::bothAreLateAndHoldConnections),
            Map.entry("has not begun", CallWatchTest::hasNotBegun),
            Map.entry("gets no connection", CallWatchTest::getsNoConnection),
            Map.entry("got one after all", CallWatchTest::gotOneAfterAll),
            Map.entry("failed in time", CallWatchTest::failedInTime),
            Map.entry("refused in time", CallWatchTest::refusedInTime),
            Map.entry("refused too late", CallWatchTest::refusedTooLate),
            Map.entry("answers late", CallWatchTest::answersLate),
            Map.entry("cannot load a class once it is late", CallWatchTest::cannotLoadAClassOnceItIsLate),
            Map.entry("a request's admission", CallWatchTest::aRequestsAdmission));
        ExecutorService threads = Executors.newFixedThreadPool(cases.size());
        try {
            cases.forEach((name, run) -> threads.execute(() -> ENDED.put(name, ended(run))));
            threads.shutdown();
            assertTrue(threads.awaitTermination(60, TimeUnit.SECONDS));
        } finally {
            threads.shutdownNow();
        }
        assertEquals(cases.keySet(), ENDED.keySet());
    }

    @AfterAll
    static void uninstall() {
        installed.close();
    }

    @Test
    void whatWaitsForAResultEndsAtTheDeadlineAndItsThreadIsClean() {
        Ended ended = ENDED.get("waits for a result");

        assertAfter(TIME, ended);
        assertEquals(TooLong.class, ended.failure().getClass());
        assertFalse(ended.interrupted(), "what the thread does next is not interrupted");
    }

    @Test
    void whatIgnoresTheInterruptLosesItsConnectionsTwoSecondsLater() {
        Ended ended = ENDED.get("ignores the interrupt until its connection is gone");

        assertAfter(TIME.plusSeconds(2), ended);
        assertEquals(TooLong.class, ended.failure().getClass());
        assertEquals(List.of("second taken", "first taken", "second ended", "first ended"), ended.seen(),
            "every one of them, the one lent last first; there was no statement to cancel");
        assertFalse(ended.interrupted());
        assertEquals(1, takenBack("m/task/ignores"));
    }

    @Test
    void everyConnectionIsEndedWhateverBecomesOfTheOthers() {
        Ended ended = ENDED.get("a connection cannot be ended");

        assertEquals(List.of("second taken", "first taken", "first ended"), ended.seen());
        assertEquals(List.of(1, -1), METRICS.stuck.get("m/task/error"), "and the thread is still waited for");
    }

    @Test
    void theDatabaseHasTwoSecondsToEndAStatementHoweverLongTheCancelTakes() {
        Ended ended = ENDED.get("the cancel takes long");

        assertAfter(TIME.plusSeconds(4), ended);
        assertUnavailable(ended);
        assertEquals(List.of("own taken", "own cancelled", "own ended"), ended.seen());
    }

    @Test
    void aThreadThatStaysIsCountedUntilItIsBack() {
        Ended ended = ENDED.get("never comes back for a while");

        assertAfter(TIME.plusMillis(6500), ended);
        assertEquals(List.of(1, -1), METRICS.stuck.get("m/task/stuck"), "from five seconds after the deadline on");
        assertNull(METRICS.stuck.get("m/task/ignores"), "one that is back in time is not reported");
        assertEquals(0, takenBack("m/task/stuck"), "it had no connection");
    }

    @Test
    void whoeverCanGoOnWithoutTheThreadDoesOnceItIsGivenUp() {
        assertEquals(List.of("goes on", "back"), ENDED.get("never comes back for a while").seen());

        Ended inAQuery = ENDED.get("its query never comes back for a while");
        assertEquals(List.of("goes on", "back"), inAQuery.seen(), "once, whichever call the thread is in");
        assertEquals(List.of(1, -1), METRICS.stuck.get("m/task/asked"));
        assertNull(METRICS.stuck.get("m/task/asks"), "and it is one thread, not two");
    }

    @Test
    void aCommitUnderWayIsNotDisturbedAndCounts() {
        Ended ended = ENDED.get("commits late");

        assertAfter(TIME.plusMillis(3200), ended);
        assertEquals("answered", ended.answer(), "the database said yes, and so does the runtime");
        assertEquals(List.of(), ended.seen(), "neither interrupted nor taken back");
        assertFalse(ended.interrupted());
    }

    @Test
    void aCommitWithoutAnAnswerIsCutOffFiveSecondsAfterTheDeadline() {
        Ended ended = ENDED.get("commits and gets no answer");

        assertAfter(TIME.plusSeconds(5), ended);
        assertUnavailable(ended);
        assertEquals(List.of("own taken", "own ended"), ended.seen());
    }

    @Test
    void nothingIsCommittedOnceTheTimeIsUp() {
        assertEquals(List.of("refused"), ENDED.get("wants to commit too late").seen());
    }

    @Test
    void anotherModulesCommitIsNotDisturbedButIsNotTheCallsOwn() {
        Ended ended = ENDED.get("another module commits late");

        assertAfter(TIME.plusSeconds(1), ended);
        assertEquals(TooLong.class, ended.failure().getClass());
        assertEquals(List.of("committed", "interrupted"), ended.seen(), "the interrupt comes once it is done");
    }

    @Test
    void theHandlerThatGoesOnAfterAnotherModulesCommitWasCutOffLosesItsOwnConnectionToo() {
        Ended ended = ENDED.get("another module's commit is cut off");

        assertAfter(TIME.plusSeconds(7), ended);
        assertUnavailable(ended);
        assertEquals(List.of("another module's taken", "another module's ended", "own taken", "own ended"), ended.seen());
    }

    @Test
    void aThreadThatStaysAfterItsCommitWasCutOffIsReportedOnce() {
        assertUnavailable(ENDED.get("a commit inside it is cut off"));
        assertEquals(List.of(1, -1), METRICS.stuck.get("m/task/commits-inside"));
        assertNull(METRICS.stuck.get("m/task/commits-around"));
    }

    @Test
    void aCallWhoseTimeRanOutWhileTheDatabaseKeptItsRecordIsNotTheHandlersDoing() {
        assertAfter(RunningCall.AUDIT.plusSeconds(4), ENDED.get("its record gets no answer"));
        assertUnavailable(ENDED.get("its record gets no answer"));
        assertAfter(RunningCall.AUDIT, ENDED.get("its record gets no connection"));
        assertUnavailable(ENDED.get("its record gets no connection"));
    }

    @Test
    void anAuditRecordIsWrittenBeforeTheCallIsToldToStop() {
        Ended ended = ENDED.get("writes an audit record");

        assertAfter(TIME.plusMillis(400), ended);
        assertEquals(List.of("recorded", "interrupted"), ended.seen());
        assertFalse(ended.interrupted());
    }

    @Test
    void aQuerysDeadlineLeavesWhatItsCallerHolds() {
        Ended ended = ENDED.get("its query is late");

        assertAfter(TIME.plusSeconds(2), ended);
        assertEquals("went on", ended.answer());
        assertEquals(List.of("query's taken", "query's ended", TooLong.class.getSimpleName(), "caller not interrupted"),
            ended.seen());
    }

    @Test
    void theQuerysEndLeavesTheInterruptOfItsCaller() {
        Ended ended = ENDED.get("both are late");

        assertAfter(TIME, ended);
        assertEquals(List.of("query ended", "caller interrupted"), ended.seen());
        assertFalse(ended.interrupted());
    }

    @Test
    void eachConnectionOfTwoCallsThatRunOutTogetherIsTakenBackOnce() {
        Ended ended = ENDED.get("both are late and hold connections");

        assertAfter(TIME.plusSeconds(2), ended);
        assertEquals(List.of("caller's ended", "caller's taken", "query's ended", "query's taken"),
            ended.seen().stream().map(String::valueOf).sorted().toList(), "whichever of the two is told first");
        assertEquals(1, takenBack("m/task/holds"));
    }

    @Test
    void theDatabaseIsToBlameWhenTheHandlerHadNotBegun() {
        assertUnavailable(ENDED.get("has not begun"));
    }

    @Test
    void theDatabaseIsToBlameWhenTheLastWaitGotNoConnection() {
        assertUnavailable(ENDED.get("gets no connection"));
        assertEquals(TooLong.class, ENDED.get("got one after all").failure().getClass());
    }

    @Test
    void whatTheHandlerThrewInTimeIsWhatTheCallEndsWith() {
        Ended ended = ENDED.get("failed in time");

        assertEquals("a conflict", ended.failure().getMessage(), "however long the rollback took");
        assertTrue(ended.seconds() > TIME.toMillis() / 1000.0);
    }

    @Test
    void whatTheRuntimeDoesAfterTheHandlerIsTheDatabasesDoingUnlessTheTimeWasUpBefore() {
        assertUnavailable(ENDED.get("refused in time"));
        assertEquals(TooLong.class, ENDED.get("refused too late").failure().getClass());
    }

    @Test
    void whatTheHandlerThrowsAfterTheDeadlineDoesNotCount() {
        Ended ended = ENDED.get("answers late");

        assertEquals(TooLong.class, ended.failure().getClass());
        assertEquals("a conflict", ended.failure().getCause().getMessage(), "the log and the caller's log still have it");
    }

    @Test
    void anErrorAfterTheDeadlineCountsNoMoreThanAnException() {
        // The interrupt can hit a thread that loads a class, which then ends with an Error.
        Ended ended = ENDED.get("cannot load a class once it is late");

        assertEquals(TooLong.class, ended.failure().getClass());
        assertEquals(NoClassDefFoundError.class, ended.failure().getCause().getClass());
    }

    @Test
    void whatARequestReadsBeforeItsEndpointHasFiveSecondsInAll() {
        Ended ended = ENDED.get("a request's admission");

        assertAfter(RunningCall.ADMISSION, ended);
        assertUnavailable(ended);
        assertEquals(List.of("the first read was in time"), ended.seen());
        assertFalse(ended.interrupted());
    }

    private static Object waitsForAResult(List<Object> seen) {
        return call("waits", TIME, () -> RunningCall.handle(() -> await(new CountDownLatch(1))));
    }

    private static Object ignoresTheInterrupt(List<Object> seen) {
        return call("ignores", TIME, () -> {
            Connection first = new Connection("first", seen);
            Connection second = new Connection("second", seen);
            RunningCall.lend(RunningCall.borrower(), first);
            return RunningCall.handle(() -> {
                RunningCall.lend(RunningCall.borrower(), second);
                first.ended.join();
                throw new IllegalStateException("its connection is gone");
            });
        });
    }

    private static Object aConnectionCannotBeEnded(List<Object> seen) {
        return call("error", TIME, () -> {
            Connection first = new Connection("first", seen);
            RunningCall.lend(RunningCall.borrower(), first);
            return RunningCall.handle(() -> {
                RunningCall.lend(RunningCall.borrower(), new Connection("second", seen) {
                    @Override
                    public void end() {
                        throw new OutOfMemoryError("unable to create native thread");
                    }
                });
                first.ended.join();
                sleepWhateverComes(Duration.ofSeconds(4));
                throw new IllegalStateException("its connection is gone");
            });
        });
    }

    private static Object theCancelTakesLong(List<Object> seen) {
        return call("cancels", TIME, () -> {
            Connection own = new Connection("own", seen) {
                @Override
                public void cancelStatement() {
                    super.cancelStatement();
                    sleepWhateverComes(Duration.ofSeconds(6));
                }
            };
            RunningCall.lend(RunningCall.borrower(), own);
            return RunningCall.handle(() -> {
                StandInDriver.executes(own.ended::join);
                throw new IllegalStateException("its connection is gone");
            });
        });
    }

    private static Object neverComesBackForAWhile(List<Object> seen) {
        return RunningCall.replaceable(() -> seen.add("goes on"), () -> call("stuck", TIME, () -> RunningCall.handle(() -> {
            sleepWhateverComes(TIME.plusMillis(6500));
            seen.add("back");
            return "late";
        })));
    }

    private static Object itsQueryNeverComesBackForAWhile(List<Object> seen) {
        return RunningCall.replaceable(() -> seen.add("goes on"), () -> call("asks", TIME, () -> RunningCall.handle(() ->
            call("asked", TIME, () -> RunningCall.handle(() -> {
                sleepWhateverComes(TIME.plusMillis(6500));
                seen.add("back");
                return "late";
            })))));
    }

    private static Object commitsLate(List<Object> seen) {
        return call("commits", TIME, () -> {
            Connection own = new Connection("own", seen);
            Loan loan = RunningCall.lend(RunningCall.borrower(), own);
            RunningCall.handle(() -> "handled");
            assertTrue(loan.commits());
            // The database answers three seconds and a bit after the deadline: later than an interrupt or a loss would come.
            LockSupport.parkNanos(TIME.plusMillis(3200).toNanos());
            loan.committed(true);
            loan.returned();
            return "answered";
        });
    }

    private static Object commitsAndGetsNoAnswer(List<Object> seen) {
        return call("cut", TIME, () -> {
            Connection own = new Connection("own", seen);
            Loan loan = RunningCall.lend(RunningCall.borrower(), own);
            RunningCall.handle(() -> "handled");
            assertTrue(loan.commits());
            own.ended.join();
            loan.committed(false);
            throw new IllegalStateException("an I/O error occurred while sending to the backend");
        });
    }

    private static Object wantsToCommitTooLate(List<Object> seen) {
        return call("too-late", TIME, () -> {
            Loan loan = RunningCall.lend(RunningCall.borrower(), new Connection("own", seen));
            sleepWhateverComes(TIME.plusMillis(100));
            if (!loan.commits()) {
                seen.add("refused");
            }
            throw new IllegalStateException("rolled back");
        });
    }

    private static Object anotherModuleCommitsLate(List<Object> seen) {
        return call("another", TIME, () -> RunningCall.handle(() -> {
            Loan loan = RunningCall.lend(RunningCall.borrower(), new Connection("another module's", seen));
            assertTrue(loan.commits());
            LockSupport.parkNanos(TIME.plusSeconds(1).toNanos());
            seen.add(Thread.currentThread().isInterrupted() ? "disturbed" : "committed");
            loan.committed(true);
            loan.returned();
            return awaitTheInterrupt(seen);
        }));
    }

    private static Object anotherModulesCommitIsCutOff(List<Object> seen) {
        return call("cut-another", TIME, () -> {
            Connection own = new Connection("own", seen);
            RunningCall.lend(RunningCall.borrower(), own);
            return RunningCall.handle(() -> {
                Connection another = new Connection("another module's", seen) {
                    @Override
                    public void end() {
                        super.end();
                        // The thread goes on before the runtime is done with the connection.
                        sleepWhateverComes(Duration.ofMillis(300));
                    }
                };
                Loan loan = RunningCall.lend(RunningCall.borrower(), another);
                assertTrue(loan.commits());
                another.ended.join();
                loan.committed(false);
                own.ended.join();
                throw new IllegalStateException("its connection is gone");
            });
        });
    }

    private static Object aCommitInsideItIsCutOff(List<Object> seen) {
        return call("commits-around", TIME, () -> RunningCall.handle(() -> call("commits-inside", TIME, () -> {
            Loan loan = RunningCall.lend(RunningCall.borrower(), new Connection("own", seen));
            RunningCall.handle(() -> "handled");
            assertTrue(loan.commits());
            sleepWhateverComes(TIME.plusMillis(9500));
            loan.committed(false);
            // It has been reported by now, and stays long enough to be found stuck once more.
            sleepWhateverComes(Duration.ofMillis(6500));
            throw new IllegalStateException("an I/O error occurred while sending to the backend");
        })));
    }

    private static Object itsRecordGetsNoAnswer(List<Object> seen) {
        return call("audits-silence", TIME, () -> RunningCall.handle(() -> {
            RunningCall.audit(() -> {
                Connection records = new Connection("the record's", seen);
                RunningCall.lend(RunningCall.borrower(), records);
                return StandInDriver.executes(records.ended::join);
            });
            throw new IllegalStateException("the record was not written");
        }));
    }

    private static Object itsRecordGetsNoConnection(List<Object> seen) {
        return call("audits-without", TIME, () -> RunningCall.handle(() -> RunningCall.audit(() -> {
            RunningCall.waits();
            try {
                return await(new CountDownLatch(1));
            } finally {
                RunningCall.waited(false);
            }
        })));
    }

    private static Object writesAnAuditRecord(List<Object> seen) {
        return call("audits", TIME, () -> RunningCall.handle(() -> {
            RunningCall.audit(() -> {
                // Longer than the call has, and well inside the record's own two seconds.
                LockSupport.parkNanos(TIME.plusMillis(400).toNanos());
                return seen.add(Thread.currentThread().isInterrupted() ? "disturbed" : "recorded");
            });
            return awaitTheInterrupt(seen);
        }));
    }

    private static Object itsQueryIsLate(List<Object> seen) {
        return call("asks", Duration.ofSeconds(20), () -> {
            Connection callers = new Connection("caller's", seen);
            RunningCall.lend(RunningCall.borrower(), callers);
            return RunningCall.handle(() -> {
                try {
                    call("query", TIME, () -> {
                        Connection querys = new Connection("query's", seen);
                        RunningCall.lend(RunningCall.borrower(), querys);
                        return RunningCall.handle(() -> {
                            querys.ended.join();
                            throw new IllegalStateException("its connection is gone");
                        });
                    });
                } catch (TooLong late) {
                    seen.add(late.getClass().getSimpleName());
                }
                // Longer than the steps of the query's would take, had they gone on.
                sleepWhateverComes(Duration.ofMillis(200));
                seen.add(Thread.currentThread().isInterrupted() ? "caller interrupted" : "caller not interrupted");
                return "went on";
            });
        });
    }

    private static Object bothAreLate(List<Object> seen) {
        return call("asks-late", TIME, () -> RunningCall.handle(() -> {
            try {
                call("query-late", TIME, () -> RunningCall.handle(() -> await(new CountDownLatch(1))));
            } catch (TooLong late) {
                seen.add("query ended");
            }
            return awaitTheInterruptAs("caller interrupted", seen);
        }));
    }

    private static Object bothAreLateAndHoldConnections(List<Object> seen) {
        return call("holds", TIME, () -> {
            Connection callers = new Connection("caller's", seen);
            RunningCall.lend(RunningCall.borrower(), callers);
            return RunningCall.handle(() -> call("query-holds", TIME, () -> {
                Connection querys = new Connection("query's", seen);
                RunningCall.lend(RunningCall.borrower(), querys);
                return RunningCall.handle(() -> {
                    // Each of the two may be ended on a thread of its own, in either order.
                    CompletableFuture.allOf(callers.ended, querys.ended).join();
                    throw new IllegalStateException("its connection is gone");
                });
            }));
        });
    }

    private static Object hasNotBegun(List<Object> seen) {
        return call("not-begun", TIME, () -> await(new CountDownLatch(1)));
    }

    private static Object getsNoConnection(List<Object> seen) {
        return call("no-connection", TIME, () -> RunningCall.handle(() -> {
            RunningCall.waits();
            try {
                return await(new CountDownLatch(1));
            } finally {
                RunningCall.waited(false);
            }
        }));
    }

    private static Object gotOneAfterAll(List<Object> seen) {
        return call("a-connection", TIME, () -> RunningCall.handle(() -> {
            RunningCall.waits();
            RunningCall.waited(false);
            RunningCall.waits();
            RunningCall.waited(true);
            return await(new CountDownLatch(1));
        }));
    }

    private static Object failedInTime(List<Object> seen) {
        return call("failed", TIME, () -> {
            try {
                return RunningCall.handle(() -> {
                    throw new IllegalStateException("a conflict");
                });
            } finally {
                sleepWhateverComes(TIME.plusMillis(200));
            }
        });
    }

    private static Object refusedInTime(List<Object> seen) {
        return call("refused", TIME, () -> {
            try {
                return RunningCall.handle(() -> {
                    throw new IllegalStateException("refused");
                });
            } catch (IllegalStateException refused) {
                return RunningCall.afterHandler(() -> await(new CountDownLatch(1)));
            }
        });
    }

    private static Object refusedTooLate(List<Object> seen) {
        return call("refused-late", TIME, () -> {
            try {
                return RunningCall.handle(() -> {
                    sleepWhateverComes(TIME.plusMillis(100));
                    throw new IllegalStateException("refused");
                });
            } catch (IllegalStateException refused) {
                return RunningCall.afterHandler(() -> {
                    throw new IllegalStateException("no time is left to record it");
                });
            }
        });
    }

    private static Object answersLate(List<Object> seen) {
        return call("late", TIME, () -> RunningCall.handle(() -> {
            sleepWhateverComes(TIME.plusMillis(100));
            throw new IllegalStateException("a conflict");
        }));
    }

    private static Object cannotLoadAClassOnceItIsLate(List<Object> seen) {
        return call("late-error", TIME, () -> RunningCall.handle(() -> {
            sleepWhateverComes(TIME.plusMillis(100));
            throw new NoClassDefFoundError("com/example/Invoice");
        }));
    }

    private static Object aRequestsAdmission(List<Object> seen) {
        try (RunningCall.Admission admission = RunningCall.admission()) {
            RunningCall.admitted(() -> {
                sleepWhateverComes(Duration.ofSeconds(3));
                return seen.add("the first read was in time");
            });
            return RunningCall.admitted(() -> await(new CountDownLatch(1)));
        }
    }

    /** One case; what it adds to {@code seen} is looked at together with how it ended. */
    @FunctionalInterface
    private interface Case {

        Object run(List<Object> seen);
    }

    private static Ended ended(Case run) {
        List<Object> seen = new CopyOnWriteArrayList<>();
        Object answer = null;
        RuntimeException failure = null;
        long started = System.nanoTime();
        try {
            answer = run.run(seen);
        } catch (RuntimeException thrown) {
            failure = thrown;
        }
        double seconds = (System.nanoTime() - started) / 1e9;
        return new Ended(seconds, answer, failure, Thread.interrupted(), List.copyOf(seen));
    }

    private static <T> T call(String entry, Duration timeout, Supplier<T> work) {
        return RunningCall.watched(new RunningCall.Name("m", "task", entry, null), timeout, TooLong::new, work);
    }

    private static Object awaitTheInterrupt(List<Object> seen) {
        return awaitTheInterruptAs("interrupted", seen);
    }

    private static Object awaitTheInterruptAs(String what, List<Object> seen) {
        try {
            return await(new CountDownLatch(1));
        } catch (IllegalStateException interrupted) {
            seen.add(what);
            throw interrupted;
        }
    }

    private static Object await(CountDownLatch latch) {
        try {
            latch.await();
            return "answered";
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted", interrupted);
        }
    }

    private static void sleepWhateverComes(Duration time) {
        long end = System.nanoTime() + time.toNanos();
        boolean interrupted = false;
        while (end - System.nanoTime() > 0) {
            LockSupport.parkNanos(end - System.nanoTime());
            interrupted |= Thread.interrupted();
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private static long takenBack(String call) {
        return METRICS.takenBack.stream().filter(call::equals).count();
    }

    private static void assertAfter(Duration time, Ended ended) {
        double from = time.toMillis() / 1000.0;
        assertTrue(ended.seconds() >= from - 0.05 && ended.seconds() < from + LATER, () -> ended + " is not after " + time);
    }

    private static void assertUnavailable(Ended ended) {
        PersistenceCapabilityException failure = (PersistenceCapabilityException) ended.failure();
        assertSame(PersistenceCapabilityException.Code.UNAVAILABLE, failure.code());
    }

    /** A connection that says what is done with it. */
    private static class Connection implements LentConnection {

        private final String name;
        private final List<Object> seen;
        private final AtomicBoolean here = new AtomicBoolean(true);
        /** Whoever waits for it goes on in the end, also when the runtime forgets the connection. */
        final CompletableFuture<Object> ended =
            new CompletableFuture<>().completeOnTimeout("forgotten", 20, TimeUnit.SECONDS);

        Connection(String name, List<Object> seen) {
            this.name = name;
            this.seen = seen;
        }

        @Override
        public boolean takeBack() {
            return here.compareAndSet(true, false) && seen.add(name + " taken");
        }

        @Override
        public void cancelStatement() {
            seen.add(name + " cancelled");
        }

        @Override
        public void end() {
            seen.add(name + " ended");
            ended.complete("ended");
        }
    }

    private static final class Recorder implements CallMetrics {

        private final List<String> takenBack = new CopyOnWriteArrayList<>();
        private final Map<String, List<Integer>> stuck = new ConcurrentHashMap<>();

        void clear() {
            takenBack.clear();
            stuck.clear();
        }

        @Override
        public void takenBack(String module, String kind, String entry) {
            takenBack.add(module + "/" + kind + "/" + entry);
        }

        @Override
        public void stuck(String module, String kind, String entry, int change) {
            stuck.computeIfAbsent(module + "/" + kind + "/" + entry, key -> new CopyOnWriteArrayList<>()).add(change);
        }
    }
}
