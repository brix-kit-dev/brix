/*
 * Copyright 2026 Brix Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.persistence.jpa;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceUtils;

import io.infra.adapter.database.config.SilentDatabase;
import io.runtime.manifest.loader.PluginManifestLoader;
import io.runtime.manifest.version.BrixRange;
import io.runtime.orchestrator.event.ConsumedSubscription;
import io.runtime.orchestrator.event.EventDelivery;
import io.runtime.orchestrator.event.EventDeliveryScopes;
import io.runtime.orchestrator.event.EventInboxStore;
import io.runtime.orchestrator.event.EventSubscribers;
import io.runtime.orchestrator.event.EventSubscriptionMetrics;
import io.runtime.orchestrator.event.SubscriptionDelivery;
import io.runtime.orchestrator.event.conformance.TestStores;
import io.runtime.orchestrator.invocation.RuntimeInvocation;
import io.runtime.orchestrator.invocation.RuntimeInvocations;
import io.runtime.orchestrator.outbox.CanonicalOutboxMessage;
import io.runtime.orchestrator.outbox.OutboxRelayPolicy;
import io.runtime.orchestrator.plugin.PluginRuntimeDescriptor;
import io.runtime.orchestrator.plugin.PluginRuntimeManager.BoundEventHandler;
import io.runtime.orchestrator.tracing.MessageTracing;
import io.runtime.sdk.plugin.AccessDecision;
import io.runtime.sdk.plugin.CallerIdentity;
import io.runtime.sdk.plugin.CancellationSignal;
import io.runtime.sdk.plugin.EventHandler;
import io.runtime.sdk.plugin.EventInvocation;
import io.runtime.sdk.plugin.InvocationScope;

/**
 * Whose doing it is that a delivery does not end in its time, and so whether it spends an attempt (review of 2026-12-25,
 * finding 5; waits and connections design §2 and §3.2, D386, point 52f). The runtime's delivery core on this adapter's
 * units of work, a pool of the host's size, and a real PostgreSQL that can stop answering. What the database keeps from
 * ending waits for it, however often that happens: a message that would have been handled is not parked for it.
 *
 * <p>Every case takes seconds, so those that need neither the pool nor the database to themselves run at once. All have
 * run before the first test looks at what became of its case.</p>
 */
@EnabledIfEnvironmentVariable(named = "BRIX_P0_POSTGRES_URL", matches = ".+")
class DeliveriesPastTheirDeadlineTest {

    /** Its manifest, in the tests' resources, names the inbox it keeps. */
    private static final String OWNER = "test-owner";
    private static final String EVENT = "RegistrationMade";
    private static final String HANDLER = "bill.v1";
    private static final Duration TIME = Duration.ofSeconds(2);
    /** Tries before a message is parked. Every case tries once more than that. */
    private static final int ATTEMPTS = 2;

    private static final Map<String, List<SubscriptionDelivery.Outcome>> OUTCOMES = new ConcurrentHashMap<>();
    /** By case: how many times its handler ran to its end in a unit of work that was kept. */
    private static final Map<String, Integer> HANDLED = new ConcurrentHashMap<>();

    /** What the event says: the case it is of. */
    public record Registration(String name) {
    }

    @BeforeAll
    static void runEveryCase() throws Exception {
        try (Host host = new Host()) {
            host.casesThatRunAtOnce();
            host.whileOthersHold(HostOnASilentDatabase.NEW_WORK, UnaryOperator.identity(), "no connection");
            // As many as one plugin's messages and tasks may have, and its own tasks have them: the pool has eleven more.
            host.whileOthersHold(6, Host::asATaskOfTheOwner, "no quota");
            host.withoutADatabase();
        }
    }

    @Test
    void aHandlerThatTakesTooLongSpendsItsAttemptsAndIsParked() {
        assertEquals(List.of(SubscriptionDelivery.Kind.RETRY, SubscriptionDelivery.Kind.PARK), kinds("a long statement"));
        assertEquals("EVENT_HANDLER_TIMED_OUT", OUTCOMES.get("a long statement").get(1).errorCode());
        assertEquals(0, HANDLED.get("a long statement"));
    }

    @Test
    void aSessionThatHangsSpendsNoAttempt() {
        assertWaitedAndHandledOnce("a session that hangs");
    }

    @Test
    void aCommitWithoutAnAnswerSpendsNoAttemptAndIsNotDoneTwice() {
        assertWaitedAndHandledOnce("a commit without an answer");
    }

    @Test
    void aWaitForAConnectionThatGetsNoneSpendsNoAttempt() {
        assertWaitedAndHandledOnce("no connection");
    }

    @Test
    void aWaitForThePluginsOwnConnectionsThatGetsNoneSpendsNoAttempt() {
        assertWaitedAndHandledOnce("no quota");
    }

    @Test
    void aDatabaseThatFallsSilentSpendsNoAttempt() {
        assertWaitedAndHandledOnce("a silent database");
    }

    private static void assertWaitedAndHandledOnce(String name) {
        List<SubscriptionDelivery.Kind> kinds = kinds(name);
        assertEquals(SubscriptionDelivery.Kind.DELIVERED, kinds.get(kinds.size() - 1), name + ": " + kinds);
        List<SubscriptionDelivery.Kind> before = kinds.subList(0, kinds.size() - 1);
        assertTrue(before.size() >= ATTEMPTS && before.stream().allMatch(SubscriptionDelivery.Kind.WAIT::equals),
            name + ": " + kinds);
        assertEquals(1, HANDLED.get(name), name);
    }

    private static List<SubscriptionDelivery.Kind> kinds(String name) {
        return OUTCOMES.get(name).stream().map(SubscriptionDelivery.Outcome::kind).toList();
    }

    /** The cases, and the subscriber they run on. */
    private static final class Host implements AutoCloseable {

        private final HostOnASilentDatabase host = new HostOnASilentDatabase(OWNER);
        private final JdbcTemplate jdbc = host.jdbc();
        private final EventInboxStore inbox = new JdbcEventInboxStore(
            new OwnerDirectory(getClass().getClassLoader(), new PluginManifestLoader()), host.pool(), Clock.systemUTC());
        private final ExecutorService threads = Executors.newCachedThreadPool();
        /** By case: what its handler does before it notes that it was there. */
        private final Map<String, Runnable> handlers = new ConcurrentHashMap<>();

        Host() throws Exception {
            dropTables();
            jdbc.execute("CREATE TABLE test_owner_inbox (handler_id VARCHAR(128), message_id VARCHAR(64),"
                + " message_kind VARCHAR(20), message_type VARCHAR(128), schema_version VARCHAR(16), tenant_id BIGINT,"
                + " status VARCHAR(20), processed_at TIMESTAMPTZ, created_at TIMESTAMPTZ,"
                + " PRIMARY KEY (handler_id, message_id))");
            // Its commit takes as long as the row says.
            jdbc.execute("CREATE TABLE late_handled (name VARCHAR(64) NOT NULL, seconds FLOAT NOT NULL)");
            jdbc.execute("CREATE FUNCTION late_handled() RETURNS trigger LANGUAGE plpgsql AS"
                + " $$ BEGIN PERFORM pg_sleep(NEW.seconds); RETURN NULL; END $$");
            jdbc.execute("CREATE CONSTRAINT TRIGGER late_handled AFTER INSERT ON late_handled DEFERRABLE INITIALLY DEFERRED"
                + " FOR EACH ROW EXECUTE FUNCTION late_handled()");
        }

        void casesThatRunAtOnce() throws Exception {
            List<Future<?>> cases = new ArrayList<>();
            cases.add(run("a long statement", this::runForHalfAMinute, 0));
            cases.add(run("a session that hangs", hangsFor(ATTEMPTS), 0));
            // Longer than two tries take, five seconds after their deadlines included: the second finds the inbox record
            // of the first, which nobody can see yet, and waits for it.
            cases.add(run("a commit without an answer", () -> { }, 12));
            for (Future<?> each : cases) {
                each.get(90, TimeUnit.SECONDS);
            }
        }

        /** Delivers the case's event while {@code connections} units of work, run by {@code as}, have one each. */
        void whileOthersHold(int connections, UnaryOperator<Supplier<Boolean>> as, String name) throws Exception {
            CountDownLatch holding = new CountDownLatch(connections);
            CountDownLatch release = new CountDownLatch(1);
            Supplier<Boolean> holds = as.apply(() -> host.owners().readWrite(OWNER, Duration.ofSeconds(30), () -> {
                jdbc.queryForObject("SELECT 1", Integer.class);
                holding.countDown();
                return await(release);
            }));
            List<Future<?>> others = new ArrayList<>();
            for (int other = 0; other < connections; other++) {
                others.add(threads.submit(holds::get));
            }
            assertTrue(holding.await(30, TimeUnit.SECONDS));
            deliverUntilDone(name, ATTEMPTS, release::countDown);
            for (Future<?> other : others) {
                other.get(40, TimeUnit.SECONDS);
            }
        }

        static Supplier<Boolean> asATaskOfTheOwner(Supplier<Boolean> work) {
            Duration time = Duration.ofMinutes(5);
            return () -> RuntimeInvocations.watched(new RuntimeInvocation(CallerIdentity.service(OWNER),
                RuntimeInvocation.Kind.TASK, Set.of(), InvocationScope.platform(), AccessDecision.none(), Optional.empty(),
                Instant.now().plus(time), CancellationSignal.none(), 0), "nightly", time, IllegalStateException::new, work);
        }

        void withoutADatabase() throws Exception {
            host.afterAQuietHour();
            host.fallSilentWhenIdle();
            deliverUntilDone("a silent database", ATTEMPTS, host.database()::answerAgain);
        }

        private Future<?> run(String name, Runnable handler, double commitSeconds) {
            handlers.put(name, handler);
            return threads.submit(() -> {
                deliver(name, commitSeconds, ATTEMPTS, () -> { });
                return null;
            });
        }

        private void deliverUntilDone(String name, int waits, Runnable then) {
            handlers.put(name, () -> { });
            deliver(name, 0, waits, then);
        }

        /**
         * Delivers the case's event as a subscription does, again and again until it is done with it, and calls
         * {@code then} once it has tried {@code tries} times.
         */
        private void deliver(String name, double commitSeconds, int tries, Runnable then) {
            SubscriptionDelivery delivery = delivery(commitSeconds);
            List<SubscriptionDelivery.Outcome> outcomes = new ArrayList<>();
            int attempt = 1;
            int waits = 0;
            SubscriptionDelivery.Outcome outcome;
            do {
                outcome = delivery.receive(event(name), attempt,
                    new SubscriptionDelivery.Waited(waits, Duration.ofSeconds(waits)));
                outcomes.add(outcome);
                attempt += outcome.kind() == SubscriptionDelivery.Kind.RETRY ? 1 : 0;
                waits += outcome.kind() == SubscriptionDelivery.Kind.WAIT ? 1 : 0;
                if (outcomes.size() == tries) {
                    then.run();
                }
            } while (outcome.kind() != SubscriptionDelivery.Kind.DELIVERED
                && outcome.kind() != SubscriptionDelivery.Kind.PARK && outcomes.size() < 20);
            OUTCOMES.put(name, outcomes);
            HANDLED.put(name, jdbc.queryForObject("SELECT COUNT(*) FROM late_handled WHERE name = ?", Integer.class, name));
        }

        private SubscriptionDelivery delivery(double commitSeconds) {
            PluginRuntimeDescriptor.EventSubscription declared = new PluginRuntimeDescriptor.EventSubscription("bill", EVENT,
                BrixRange.parse(">=1.0.0 <2.0.0"), HANDLER, "event-standard",
                PluginRuntimeDescriptor.EventSubscription.PERSISTENT_INBOX, "event-envelope", "event-standard",
                "partition-serial", OWNER);
            BoundEventHandler bound = new BoundEventHandler(OWNER, declared, new Bills(commitSeconds), Registration.class);
            EventSubscribers subscribers = new Subscribers(bound);
            return new SubscriptionDelivery(
                new ConsumedSubscription(OWNER, HANDLER, EVENT, ConsumedSubscription.EVENT),
                new EventDelivery(subscribers, host.owners(), inbox, Clock.systemUTC(), TIME, EventDeliveryScopes.ENVELOPE,
                    MessageTracing.NOOP, TestStores.noCommands()),
                new OutboxRelayPolicy(1, ATTEMPTS, TIME.multipliedBy(2), Duration.ofMillis(10), Duration.ZERO,
                    Duration.ofMillis(10), Duration.ofHours(1)), EventSubscriptionMetrics.NOOP);
        }

        /** Hangs like a session that the server has forgotten, on its first calls. */
        private Runnable hangsFor(int calls) {
            CountDownLatch left = new CountDownLatch(calls);
            return () -> {
                if (left.getCount() > 0) {
                    left.countDown();
                    jdbc.execute(SilentDatabase.HANGS);
                }
            };
        }

        /** A statement without a time limit: a repository's has the transaction's, which ends up to a second late. */
        private void runForHalfAMinute() {
            try (Statement statement = DataSourceUtils.getConnection(host.pool()).createStatement()) {
                statement.execute("SELECT pg_sleep(30)");
            } catch (SQLException cancelled) {
                throw new IllegalStateException(cancelled);
            }
        }

        private void dropTables() {
            jdbc.execute("DROP TABLE IF EXISTS test_owner_inbox, late_handled");
            jdbc.execute("DROP FUNCTION IF EXISTS late_handled()");
        }

        @Override
        public void close() throws Exception {
            threads.shutdownNow();
            host.pool().getHikariPoolMXBean().softEvictConnections();
            dropTables();
            host.close();
        }

        /** The subscriber: it does what its case wants, and notes that it was there. */
        private final class Bills implements EventHandler<Registration> {

            private final double commitSeconds;

            Bills(double commitSeconds) {
                this.commitSeconds = commitSeconds;
            }

            @Override
            public CompletionStage<Void> handle(EventInvocation<Registration> invocation) {
                String name = invocation.event().payload().name();
                handlers.get(name).run();
                jdbc.update("INSERT INTO late_handled VALUES (?, ?)", name, commitSeconds);
                return CompletableFuture.completedFuture(null);
            }
        }
    }

    private static CanonicalOutboxMessage event(String name) {
        return new CanonicalOutboxMessage(name, name, "EVENT", EVENT, "1.0.0", "CRITICAL", OWNER, "PLATFORM", null, name,
            OffsetDateTime.now(ZoneOffset.UTC), "registration", null, null, null, "{\"name\":\"" + name + "\"}", 1);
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

    /** One event type, one publisher and one subscriber. */
    private record Subscribers(BoundEventHandler bound) implements EventSubscribers {

        @Override
        public boolean ready() {
            return true;
        }

        @Override
        public Optional<String> publisherOf(String eventType) {
            return Optional.of(OWNER);
        }

        @Override
        public List<DeclaredSubscriber> subscribersOf(String eventType) {
            return subscriptions();
        }

        @Override
        public List<DeclaredSubscriber> subscriptions() {
            return List.of(new DeclaredSubscriber(OWNER, bound.subscription(), bound));
        }

        @Override
        public Set<String> publishedEventTypes() {
            return Set.of(EVENT);
        }
    }
}
