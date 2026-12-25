/*
 * Copyright 2026 Brix Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.persistence.jpa;

import static io.infra.adapter.persistence.jpa.HostOnASilentDatabase.IDLE;
import static io.infra.adapter.persistence.jpa.HostOnASilentDatabase.NEW_WORK;
import static io.infra.adapter.persistence.jpa.TestEndpointCalls.EMPTY_OBJECT;
import static io.infra.adapter.persistence.jpa.TestEndpointCalls.NO_TRACE;
import static io.infra.adapter.persistence.jpa.TestEndpointCalls.typed;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceUtils;
import tools.jackson.databind.json.JsonMapper;

import io.infra.adapter.database.config.SilentDatabase;
import io.runtime.orchestrator.endpoint.DefaultPluginEndpointDispatcher;
import io.runtime.orchestrator.endpoint.EndpointAccessPolicy;
import io.runtime.orchestrator.endpoint.EndpointMetrics;
import io.runtime.orchestrator.endpoint.EndpointPolicies;
import io.runtime.orchestrator.endpoint.EndpointRoute;
import io.runtime.orchestrator.endpoint.EndpointTracing;
import io.runtime.orchestrator.endpoint.TenantGrantTable;
import io.runtime.orchestrator.invocation.RuntimeInvocation;
import io.runtime.orchestrator.persistence.OwnerPersistenceProvider;
import io.runtime.orchestrator.persistence.OwnerUnitOfWorkEndpointBoundary;
import io.runtime.orchestrator.plugin.PluginRuntimeDescriptor;
import io.runtime.orchestrator.query.InProcessQueryTransport;
import io.runtime.orchestrator.query.PublishedQuery;
import io.runtime.orchestrator.query.QueryPolicies;
import io.runtime.orchestrator.query.QueryTracing;
import io.runtime.sdk.error.BrixException;
import io.runtime.sdk.plugin.AccessDecision;
import io.runtime.sdk.plugin.CallerIdentity;
import io.runtime.sdk.plugin.CancellationSignal;
import io.runtime.sdk.plugin.InvocationScope;
import io.runtime.sdk.plugin.QueryHandler;
import io.runtime.sdk.plugin.QueryInvocation;
import io.runtime.sdk.plugin.TraceContext;

/**
 * A call that does not end in its time gives back the row it has locked, its connections and their places in the pool's
 * reserve, whatever its thread is stuck in, and its answer says whose doing it was (review of 2026-12-25, finding 5;
 * hardening list item 6a; waits and connections design §2, point 52e). The runtime's dispatcher, query transport and owner
 * boundary around this adapter's units of work, a pool of the host's size, and a real PostgreSQL that can stop answering.
 *
 * <p>Every case takes seconds, so those that need neither the pool nor the database to themselves run at once. All have
 * run before the first test looks at what became of its case.</p>
 */
@EnabledIfEnvironmentVariable(named = "BRIX_P0_POSTGRES_URL", matches = ".+")
class CallsPastTheirDeadlineTest {

    private static final String OWNER = "owner-a";
    private static final String OTHER_OWNER = "owner-b";
    private static final Duration TIME = Duration.ofSeconds(2);
    /** How much later than expected something may come on a busy machine; the runtime's steps are two seconds apart. */
    private static final double LATER = 1.6;
    /** What the endpoint answers 504 and 503. */
    private static final String TOO_LONG = "EndpointDeadlineExceededException";
    private static final String UNAVAILABLE = "persistence.unavailable";
    private static final List<String> JAMS = List.of("result", "join", "monitor", "statement", "session", "sending");

    private static final Map<String, Ended> ENDED = new ConcurrentHashMap<>();
    /** By jam: after how many seconds another transaction had the row that the call had locked. */
    private static final Map<String, Double> ROW_FREE = new ConcurrentHashMap<>();
    /** By jam: what the next call on the same thread ended with. */
    private static final Map<String, Ended> NEXT = new ConcurrentHashMap<>();
    private static List<String> holders;
    private static List<Integer> committed;
    private static List<String> manyJams;
    private static int heldAtOnceAfterManyJams;
    private static int connectionsLeftInUse;

    /** How a call ended: after how many seconds, and with an answer or a code. */
    private record Ended(double seconds, String outcome) {
    }

    /** What a call gets stuck in while it has its row locked, and what wakes it afterwards. */
    private record Jam(Runnable stuck, Runnable wake) {
    }

    @BeforeAll
    static void runEveryCase() throws Exception {
        try (Host host = new Host()) {
            host.warmUp();
            host.casesThatRunAtOnce();
            host.withoutAFreeConnection();
            host.manyJams();
            host.withoutADatabase();
        }
    }

    @Test
    void whatWaitsForAResultEndsAtTheDeadline() {
        assertEnded("result", TIME, TOO_LONG);
        assertAfter(TIME, ROW_FREE.get("result"));
    }

    @Test
    void aThreadThatIgnoresTheInterruptGivesBackItsRowAndCommitsNothingWhenItWakes() {
        for (String jam : List.of("join", "monitor")) {
            assertAfter(TIME.plusSeconds(2), ROW_FREE.get(jam));
            assertEquals(TOO_LONG, ENDED.get(jam).outcome(), jam);
        }
    }

    @Test
    void aStatementThatRunsIsCancelled() {
        assertEnded("statement", TIME.plusSeconds(2), TOO_LONG);
        assertAfter(TIME.plusSeconds(2), ROW_FREE.get("statement"));
    }

    @Test
    void aSessionThatHangsIsNotTheHandlersDoingAlsoWhenTheServerAnswersTheCancel() {
        // The runtime tells by the driver's packages on the thread's stack: this fails when the driver has moved.
        assertEnded("session", TIME.plusSeconds(4), UNAVAILABLE);
        assertAfter(TIME.plusSeconds(4), ROW_FREE.get("session"));
    }

    @Test
    void aStatementThatTheDatabaseDoesNotTakeEndsAsOneThatItDoesNotAnswer() {
        // Its row is free once the database ends the session, which happens here when the call has ended.
        assertEnded("sending", TIME.plusSeconds(4), UNAVAILABLE);
        assertAfter(TIME.plusSeconds(4), ROW_FREE.get("sending"));
    }

    @Test
    void nothingOfALateCallIsLeftOnItsThreadOrInItsRow() {
        for (String jam : JAMS) {
            assertEquals("answered", NEXT.get(jam).outcome(), jam);
        }
        assertEquals(Set.of("second", "next"), new HashSet<>(holders));
    }

    @Test
    void aCommitThatIsAnsweredAfterTheDeadlineCounts() {
        assertEnded("late commit", TIME.plusMillis(2500), "answered");
        assertTrue(committed.contains(1), committed::toString);
    }

    @Test
    void aCommitWithoutAnAnswerIsUnknownFiveSecondsAfterTheDeadline() {
        assertEnded("unanswered commit", TIME.plusSeconds(5), UNAVAILABLE);
        assertTrue(committed.contains(2), "nobody cancelled it, and the database did commit it: " + committed);
    }

    @Test
    void aQuerysProviderGivesBackOnlyWhatItTookAndItsCallerGoesOn() {
        assertEnded("query", Duration.ofMillis(2500), "QueryDeadlineException");
        assertEquals("answered", ENDED.get("the query's caller").outcome());
        assertTrue(committed.contains(3), committed::toString);
    }

    @Test
    void aCallThatGetsNoConnectionIsNotTheHandlersDoing() {
        assertEnded("no connection", TIME, UNAVAILABLE);
    }

    @Test
    void afterManyCallsThatNeverEndedNewOnesAreServedAsBefore() {
        // None was refused: the endpoints' and the plugin's quotas are back as well.
        assertEquals(Collections.nCopies(24, TOO_LONG), manyJams);
        assertEquals("answered", ENDED.get("after many jams").outcome());
        assertEquals(NEW_WORK, heldAtOnceAfterManyJams, "every connection and every place in the reserve is back");
    }

    @Test
    void aDatabaseThatFallsSilentIsNotTheHandlersDoingAndTheHostGoesOnWhenItIsBack() {
        assertEnded("silence", TIME.plusSeconds(4), UNAVAILABLE);
        assertEquals("answered", ENDED.get("after the silence").outcome());
        assertEquals(0, connectionsLeftInUse);
    }

    private static void assertEnded(String name, Duration time, String outcome) {
        Ended ended = ENDED.get(name);
        assertEquals(outcome, ended.outcome(), () -> name + ": " + ended);
        assertAfter(time, ended.seconds());
    }

    private static void assertAfter(Duration time, double seconds) {
        double from = time.toMillis() / 1000.0;
        assertTrue(seconds >= from - 0.1 && seconds < from + LATER, () -> seconds + " s is not after " + from + " s");
    }

    /** The cases, and the two owners they run on. */
    private static final class Host implements AutoCloseable {

        private final HostOnASilentDatabase host = new HostOnASilentDatabase(OWNER, OTHER_OWNER);
        private final OwnerPersistenceProvider owners = host.owners();
        private final JdbcTemplate jdbc = host.jdbc();
        private final ExecutorService threads = Executors.newCachedThreadPool();

        Host() throws IOException {
            dropTables();
            jdbc.execute("CREATE TABLE late_rooms (id INT PRIMARY KEY, holder VARCHAR(16) NOT NULL)");
            jdbc.execute("INSERT INTO late_rooms SELECT id, 'nobody' FROM generate_series(1, 200) AS id");
            // Its commit takes as long as the row says.
            jdbc.execute("CREATE TABLE late_commits (id INT PRIMARY KEY, seconds FLOAT NOT NULL)");
            jdbc.execute("CREATE FUNCTION late_commit() RETURNS trigger LANGUAGE plpgsql AS"
                + " $$ BEGIN PERFORM pg_sleep(NEW.seconds); RETURN NULL; END $$");
            jdbc.execute("CREATE CONSTRAINT TRIGGER late_commit AFTER INSERT ON late_commits DEFERRABLE INITIALLY DEFERRED"
                + " FOR EACH ROW EXECUTE FUNCTION late_commit()");
        }

        /** Opens the pool's connections and loads what a call needs, so that the cases measure no first time. */
        void warmUp() throws Exception {
            heldAtOnce(new CountDownLatch(1), () -> { });
            call("warm-up", Duration.ofSeconds(30), () -> hold(200, "nobody"));
        }

        void casesThatRunAtOnce() throws Exception {
            CompletableFuture<Object> never = new CompletableFuture<>();
            Object monitor = new Object();
            CountDownLatch held = new CountDownLatch(1);
            CountDownLatch free = new CountDownLatch(1);
            threads.execute(() -> {
                synchronized (monitor) {
                    held.countDown();
                    await(free);
                }
            });
            assertTrue(await(held));
            List<Future<?>> cases = new ArrayList<>();
            cases.add(jam("result", 1, new Jam(() -> await(new CountDownLatch(1)), () -> { })));
            cases.add(jam("join", 2, new Jam(never::join, () -> never.complete(null))));
            cases.add(jam("monitor", 3, new Jam(() -> {
                synchronized (monitor) {
                    writeWhateverComes(3);
                }
            }, free::countDown)));
            cases.add(jam("statement", 4, new Jam(this::runForHalfAMinute, () -> { })));
            cases.add(jam("session", 5, new Jam(() -> jdbc.execute(SilentDatabase.HANGS), () -> { })));
            cases.add(jam("sending", 6, new Jam(() -> {
                try {
                    jdbc.queryForList(SilentDatabase.TAKES_NO_MORE + " WHERE ? <> ''", "x".repeat(16 << 20));
                } finally {
                    host.database().endWhatTakesNoMore();
                }
            }, host.database()::endWhatTakesNoMore)));
            cases.add(commit("late commit", 1, 4.5));
            cases.add(commit("unanswered commit", 2, 10));
            // That makes eight calls, as many as one plugin may have at once.
            for (Future<?> each : cases) {
                each.get(60, TimeUnit.SECONDS);
            }
            ENDED.put("the query's caller", call("query", Duration.ofSeconds(8), () -> {
                jdbc.update("INSERT INTO late_commits VALUES (3, 0)");
                ENDED.put("query", ended(() -> query(Duration.ofMillis(500), this::runForHalfAMinute)));
            }));
            // The commit that was cut off takes ten seconds, whether anybody waits for it or not.
            long end = System.nanoTime() + Duration.ofSeconds(10).toNanos();
            do {
                Thread.sleep(100);
                committed = jdbc.queryForList("SELECT id FROM late_commits", Integer.class);
            } while (!committed.contains(2) && end - System.nanoTime() > 0);
            holders = jdbc.queryForList("SELECT holder FROM late_rooms WHERE holder <> 'nobody'", String.class);
        }

        void withoutAFreeConnection() throws Exception {
            CountDownLatch release = new CountDownLatch(1);
            assertEquals(NEW_WORK, heldAtOnce(release, () -> ENDED.put("no connection",
                call("no-connection", TIME, () -> hold(20, "first")))));
        }

        /** Each round is as many as one plugin may have at once, half of them on each of two endpoints. */
        void manyJams() throws Exception {
            CompletableFuture<Object> never = new CompletableFuture<>();
            List<Future<Ended>> calls = new ArrayList<>();
            for (int round = 0; round < 3; round++) {
                for (int each = 0; each < 8; each++) {
                    int room = 30 + 8 * round + each;
                    calls.add(threads.submit(() -> call("many-" + room % 2, TIME, () -> {
                        hold(room, "first");
                        never.join();
                    })));
                }
                long started = System.nanoTime();
                // What is not back after ten seconds is not coming.
                while (secondsSince(started) < 1 || inUse() > 0 && secondsSince(started) < 10) {
                    Thread.sleep(20);
                }
            }
            ENDED.put("after many jams", call("many-0", TIME, () -> hold(60, "next")));
            heldAtOnceAfterManyJams = heldAtOnce(new CountDownLatch(1), () -> { });
            never.complete(null);
            manyJams = new ArrayList<>();
            for (Future<Ended> each : calls) {
                manyJams.add(each.get(40, TimeUnit.SECONDS).outcome());
            }
        }

        void withoutADatabase() throws Exception {
            host.afterAQuietHour();
            CountDownLatch locked = new CountDownLatch(1);
            CountDownLatch silent = new CountDownLatch(1);
            Future<Ended> call = threads.submit(() -> call("silence", TIME, () -> {
                hold(70, "first");
                locked.countDown();
                await(silent);
                hold(71, "first");
            }));
            assertTrue(await(locked));
            host.fallSilentWhenIdle();
            silent.countDown();
            ENDED.put("silence", call.get(90, TimeUnit.SECONDS));
            host.database().answerAgain();
            // The connections that were open meanwhile say nothing for good: the pool finds that out within a second each.
            ENDED.put("after the silence", call("silence", Duration.ofSeconds(IDLE + 5), () -> hold(72, "next")));
            connectionsLeftInUse = inUse();
        }

        private int inUse() {
            return host.pool().getHikariPoolMXBean().getActiveConnections();
        }

        /** Has a call lock its row and get stuck, while another transaction waits for that row. */
        private Future<?> jam(String name, int room, Jam jam) {
            return threads.submit(() -> {
                ExecutorService one = Executors.newSingleThreadExecutor();
                try {
                    CountDownLatch locked = new CountDownLatch(1);
                    long started = System.nanoTime();
                    Future<Ended> call = one.submit(() -> call(name, TIME, () -> {
                        hold(room, "first");
                        locked.countDown();
                        jam.stuck().run();
                    }));
                    assertTrue(await(locked));
                    ROW_FREE.put(name, "answered".equals(ended(() -> elsewhere(() -> hold(room, "second"))).outcome())
                        ? secondsSince(started) : Double.POSITIVE_INFINITY);
                    jam.wake().run();
                    ENDED.put(name, call.get(40, TimeUnit.SECONDS));
                    NEXT.put(name, one.submit(() -> call(name, TIME, () -> hold(room + 100, "next")))
                        .get(40, TimeUnit.SECONDS));
                    return null;
                } finally {
                    one.shutdownNow();
                }
            });
        }

        private Future<?> commit(String name, int id, double seconds) {
            return threads.submit(() -> ENDED.put(name,
                call("commit", TIME, () -> jdbc.update("INSERT INTO late_commits VALUES (?, ?)", id, seconds))));
        }

        /** A call of {@code endpoint}, whose handler does {@code work} in the owner's unit of work, as the host runs one. */
        private Ended call(String endpoint, Duration time, Runnable work) {
            DefaultPluginEndpointDispatcher dispatcher = new DefaultPluginEndpointDispatcher(
                EndpointPolicies.Limits.defaults(time), new OwnerUnitOfWorkEndpointBoundary(owners),
                JsonMapper.builder().build(), EndpointTracing.NOOP, EndpointMetrics.NOOP, () -> null);
            EndpointAccessPolicy anonymous = EndpointAccessPolicy.fromDeclaration(
                Map.of("mode", "anonymous", "policyRef", "approved-anonymous"),
                Map.of("resourcePolicyRef", "public-data"), Map.of("mode", "forbidden"));
            dispatcher.replaceSnapshot(List.of(new EndpointRoute(OWNER, endpoint, "POST", "/api/test/late", anonymous,
                typed(invocation -> {
                    work.run();
                    return CompletableFuture.completedFuture(Map.of("done", true));
                }), TestEndpointSchemas.any())), TenantGrantTable.empty());
            return ended(() -> dispatcher.invoke("POST", "/api/test/late", EMPTY_OBJECT, Map.of(), Map.of(), NO_TRACE));
        }

        /** A query to the other owner, whose provider does {@code work} in a read-only unit of work of its own. */
        private Object query(Duration time, Runnable work) {
            QueryHandler<Object, Object> provider = invocation -> {
                work.run();
                return CompletableFuture.completedFuture("found");
            };
            PublishedQuery query = new PublishedQuery(OTHER_OWNER, new PluginRuntimeDescriptor.ProvidedQuery(
                "owner-b.find", "brix://schemas/owner-b/find/1.0.0", "brix://schemas/owner-b/found/1.0.0", "find.v1",
                QueryPolicies.SCOPE_PLATFORM, QueryPolicies.ACCESS_DECLARED_CONSUMERS, QueryPolicies.TIMEOUT_INTERACTIVE,
                QueryPolicies.CONCURRENCY_STANDARD), provider, Object.class, Object.class, false,
                QueryPolicies.scope(QueryPolicies.SCOPE_PLATFORM), QueryPolicies.access(QueryPolicies.ACCESS_DECLARED_CONSUMERS),
                time, new Semaphore(1));
            Instant deadline = Instant.now().plus(time);
            CallerIdentity caller = CallerIdentity.service(OWNER);
            return new InProcessQueryTransport(owners, QueryTracing.NOOP, Clock.systemUTC()).execute(query,
                new QueryInvocation<>("room", caller, InvocationScope.platform(), AccessDecision.none(),
                    new TraceContext("00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01", null), deadline,
                    CancellationSignal.none()),
                new RuntimeInvocation(CallerIdentity.service(OTHER_OWNER), RuntimeInvocation.Kind.QUERY, Set.of(),
                    InvocationScope.platform(), AccessDecision.none(), Optional.empty(), deadline,
                    CancellationSignal.none(), 1), time);
        }

        /** How many transactions hold a connection at once while {@code meanwhile} runs, at most as many as new work may. */
        private int heldAtOnce(CountDownLatch release, Runnable meanwhile) throws Exception {
            CountDownLatch holding = new CountDownLatch(NEW_WORK);
            List<Future<?>> others = new ArrayList<>();
            for (int other = 0; other < NEW_WORK; other++) {
                others.add(threads.submit(() -> ended(() -> elsewhere(() -> {
                    jdbc.queryForObject("SELECT 1", Integer.class);
                    holding.countDown();
                    await(release);
                }))));
            }
            holding.await(10, TimeUnit.SECONDS);
            int held = NEW_WORK - (int) holding.getCount();
            meanwhile.run();
            release.countDown();
            for (Future<?> other : others) {
                other.get(40, TimeUnit.SECONDS);
            }
            return held;
        }

        /** Runs {@code work} in a unit of work outside any call, which may take thirty seconds. */
        private Object elsewhere(Runnable work) {
            return owners.readWrite(OWNER, Duration.ofSeconds(30), () -> {
                work.run();
                return "done";
            });
        }

        /** Writes who has the room, and so locks its row until the transaction ends. */
        private void hold(int room, String holder) {
            jdbc.update("UPDATE late_rooms SET holder = ? WHERE id = ?", holder, room);
        }

        /** A statement without a time limit: a repository's has the transaction's, which ends up to a second late. */
        private void runForHalfAMinute() {
            try (Statement statement = DataSourceUtils.getConnection(host.pool()).createStatement()) {
                statement.execute("SELECT pg_sleep(30)");
            } catch (SQLException cancelled) {
                throw new IllegalStateException(cancelled);
            }
        }

        /** What a handler does that wakes long after its deadline and takes no notice of a failure. */
        private void writeWhateverComes(int room) {
            for (Runnable write : List.<Runnable>of(() -> hold(room, "woken"), () -> elsewhere(() -> hold(room, "woken")))) {
                try {
                    write.run();
                } catch (DataAccessException | BrixException refused) {
                    // It goes on as if nothing had happened.
                }
            }
        }

        private void dropTables() {
            jdbc.execute("DROP TABLE IF EXISTS late_rooms, late_commits");
            jdbc.execute("DROP FUNCTION IF EXISTS late_commit()");
        }

        @Override
        public void close() throws IOException {
            threads.shutdownNow();
            host.pool().getHikariPoolMXBean().softEvictConnections();
            dropTables();
            host.close();
        }
    }

    /** How {@code work} ends, and when. */
    private static Ended ended(Callable<?> work) {
        long started = System.nanoTime();
        String outcome;
        try {
            work.call();
            outcome = "answered";
        } catch (BrixException failure) {
            outcome = failure.errorCode().wireCode();
        } catch (Exception failure) {
            outcome = failure.getClass().getSimpleName();
        }
        return new Ended(secondsSince(started), outcome);
    }

    private static double secondsSince(long started) {
        return (System.nanoTime() - started) / 1e9;
    }

    /** Waits as a handler does that waits for a result: an interrupt ends it. */
    private static boolean await(CountDownLatch latch) {
        try {
            return latch.await(40, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(interrupted);
        }
    }
}
