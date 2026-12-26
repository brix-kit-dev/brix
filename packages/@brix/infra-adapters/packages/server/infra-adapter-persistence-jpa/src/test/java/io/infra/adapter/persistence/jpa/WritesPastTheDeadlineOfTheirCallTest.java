/*
 * Copyright 2026 Brix Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.persistence.jpa;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.IntStream;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import io.infra.adapter.persistence.jpa.config.JpaPersistenceAutoConfiguration;
import io.infra.adapter.persistence.jpa.config.TenantStatementVerifierAutoConfiguration;
import io.infra.adapter.persistence.jpa.custodial.PolicyAuditRow;
import io.runtime.manifest.version.BrixRange;
import io.runtime.orchestrator.capability.DefaultCapabilityRegistry;
import io.runtime.orchestrator.command.OutgoingCommand;
import io.runtime.orchestrator.command.SentCommand;
import io.runtime.orchestrator.endpoint.ContractWrites;
import io.runtime.orchestrator.event.BestEffortEventSender;
import io.runtime.orchestrator.internalcontract.InternalContractBinder;
import io.runtime.orchestrator.invocation.RuntimeInvocation;
import io.runtime.orchestrator.invocation.RuntimeInvocations;
import io.runtime.orchestrator.operational.OperationalModuleDescriptor;
import io.runtime.orchestrator.outbox.CanonicalOutboxMessage;
import io.runtime.orchestrator.outbox.MessageOperationAudit;
import io.runtime.orchestrator.outbox.MessageOperationAudit.MessageOperation;
import io.runtime.orchestrator.persistence.OwnerPersistenceProvider;
import io.runtime.orchestrator.persistence.PolicyAuditWriter;
import io.runtime.orchestrator.persistence.PolicyUseRecord;
import io.runtime.orchestrator.persistence.TenantAccessPolicy;
import io.runtime.orchestrator.persistence.TenantScope;
import io.runtime.orchestrator.persistence.TenantScopes;
import io.runtime.orchestrator.plugin.PluginRuntimeDescriptor;
import io.runtime.sdk.capability.IdGeneratorCapability;
import io.runtime.sdk.capability.UnitOfWork;
import io.runtime.sdk.command.CommandType;
import io.runtime.sdk.error.BrixException;
import io.runtime.sdk.plugin.AccessDecision;
import io.runtime.sdk.plugin.CallerIdentity;
import io.runtime.sdk.plugin.CancellationSignal;
import io.runtime.sdk.plugin.InvocationScope;

/**
 * Whatever a call writes keeps to the call's deadline, through whichever module it goes, and an audit record is a call
 * of its own: it is written also when the call it tells about has run out of time or connections (review of 2026-12-25,
 * finding 5; waits and connections design §3.5, point 52b).
 *
 * <p>Wired as the host wires it, with a pool of 20 connections, of which new work takes 17. On H2 by default, on
 * PostgreSQL when {@code BRIX_P0_POSTGRES_URL}, {@code BRIX_P0_POSTGRES_USER} and {@code BRIX_P0_POSTGRES_PASSWORD} point
 * at a throwaway database.</p>
 */
class WritesPastTheDeadlineOfTheirCallTest {

    private static final String OWNER = "test-owner";
    private static final String OUTBOX = "test_owner_outbox";
    private static final String AUDIT = "test_policy_audit";
    private static final int POOL_SIZE = 20;
    /** What the pool leaves for new work: it keeps three connections for work already begun (query design §5.8). */
    private static final int NEW_WORK = 17;
    /** A call that has this left runs out of time while its handler does something else. */
    private static final Duration SHORT = Duration.ofMillis(250);
    /** A call that has this left does a statement in time, also on a busy machine. */
    private static final Duration LONG_ENOUGH = Duration.ofSeconds(2);

    private final String url = System.getenv("BRIX_P0_POSTGRES_URL");
    private final boolean postgres = url != null && !url.isBlank();
    private final AtomicLong ids = new AtomicLong(1);
    private final List<CanonicalOutboxMessage> sent = new CopyOnWriteArrayList<>();

    /** The platform audit's contract, as far as these tests need it. */
    public interface PlatformAudit {
        void record(String outcome);
    }

    /** The entity of the table the runtime's own audit records go to. */
    @Configuration(proxyBeanMethods = false)
    @EntityScan(basePackageClasses = PolicyAuditRow.class)
    static class AuditEntity {
    }

    /** A stock unit. */
    record Reserve(String sku) {
    }

    @Test
    void anotherModulesStatementEndsWithTheCallThatWaitsForIt() {
        onTheHost(context -> {
            JdbcTemplate jdbc = jdbc(context);
            holdingTheRow(jdbc, () -> {
                long started = System.nanoTime();

                String ended = codeOf(() -> inCall(Duration.ofSeconds(1),
                    () -> anotherModule(context).required(() -> {
                        jdbc.execute(statementThatWaits());
                        return null;
                    })));

                assertEquals("persistence.timeout", ended);
                assertTrue(Duration.ofNanos(System.nanoTime() - started).toSeconds() < 5,
                    "it had its own thirty seconds, whatever the call had left");
            });
        });
    }

    @Test
    void whatAnotherModuleWroteInTimeDoesNotCommitOnceTheCallIsOver() {
        onTheHost(context -> {
            assertEquals("persistence.timeout", codeOf(() -> inCall(LONG_ENOUGH,
                () -> anotherModule(context).required(() -> {
                    jdbc(context).update("INSERT INTO platform_records (id, outcome) VALUES (1, 'late')");
                    pause(LONG_ENOUGH);
                    return null;
                }))));

            assertEquals(1, rows(context, "platform_records"), "only the row from before is there");
        });
    }

    @Test
    void aCallWhoseTimeIsUpBeginsNoUnitOfWork() {
        onTheHost(context -> {
            List<String> began = new ArrayList<>();

            inCallThatRanOutOfTime(() -> {
                assertEquals("persistence.timeout",
                    codeOf(() -> anotherModule(context).required(() -> began.add("a write"))));
                assertEquals("persistence.timeout",
                    codeOf(() -> anotherModule(context).readOnly(() -> began.add("a read"))));
            });

            assertEquals(List.of(), began);
        });
    }

    @Test
    void aCallWhoseTimeIsUpSendsNoCommand() {
        onTheHost(context -> {
            inCallThatRanOutOfTime(
                () -> assertEquals("command.outbox_append_failed timeout", codeOf(() -> sendACommand(context))));
            assertEquals(0, rows(context, OUTBOX));

            inCall(Duration.ofSeconds(30), () -> sendACommand(context));
            assertEquals(1, rows(context, OUTBOX), "in time it is written on its own, as before");
        });
    }

    @Test
    void aCommandsStatusThatCannotBeReadFailsAsARepositoryDoes() {
        onTheHost(context -> {
            inCallThatRanOutOfTime(
                () -> assertEquals("persistence.timeout", codeOf(() -> statusOfACommand(context))));
            whileOthersHoldEveryConnectionForNewWork(context, () -> assertEquals("persistence.unavailable",
                inCall(SHORT, () -> codeOf(() -> statusOfACommand(context)))));

            assertEquals(Optional.empty(), inCall(Duration.ofSeconds(30), () -> statusOfACommand(context)));
        });
    }

    @Test
    void aCallWhoseTimeIsUpSendsNoBestEffortEvent() {
        onTheHost(context -> {
            inCallThatRanOutOfTime(
                () -> assertEquals("event.deadline_exceeded", codeOf(() -> publishABestEffortEvent(context))));
            assertEquals(List.of(), sent);

            inCall(Duration.ofSeconds(30), () -> publishABestEffortEvent(context));
            assertEquals(1, sent.size(), "in time it leaves, as before");
        });
    }

    @Test
    void anEventWhosePayloadIsStillCheckedWhenTheTimeIsUpIsRefusedAsLate() {
        // The check of a payload stops at the deadline in a schema's pattern, and the charge's schema has one.
        onTheHost(context -> {
            String ended = codeOf(() -> inCall(LONG_ENOUGH,
                () -> TenantScopes.within(TenantScope.tenant(910001L), () -> anotherModule(context).required(() -> {
                    pause(LONG_ENOUGH);
                    context.getBean(OwnerPersistenceProvider.class).eventBusFor(OWNER).orElseThrow()
                        .publishIntegration(new PayloadHostSettingsTest.ChargeRecordedEvent());
                    return null;
                }))));

            assertEquals("event.deadline_exceeded", ended);
            assertEquals(0, rows(context, OUTBOX));
        });
    }

    @Test
    void whatAnOperationDidIsRecordedAfterItsDeadlineAndFromAFullPool() {
        onTheHost(context -> {
            PlatformAudit audit = platformAudit(context);
            recordOnceTheTimeIsUp(context, audit, LONG_ENOUGH, Duration.ZERO);
            recordOnceTheTimeIsUp(context, audit, SHORT, SHORT.multipliedBy(2));

            assertEquals(List.of("succeeded", "persistence.timeout"),
                jdbc(context).queryForList("SELECT outcome FROM platform_records WHERE id > 0 ORDER BY id",
                    String.class));
        });
    }

    @Test
    void theRuntimesOwnRecordsAreWrittenAfterTheDeadlineAndFromAFullPool() {
        onTheHostOfTheAudit(context -> {
            inCallThatRanOutOfTime(() -> whileOthersHoldEveryConnectionForNewWork(context,
                interrupted(() -> recordThroughBothCustodians(context))));
            assertEquals(2, rows(context, AUDIT));

            // Also inside a transaction whose time is up, such as that of a delivery's unit of work.
            TransactionTemplate delivery = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
            delivery.setTimeout((int) LONG_ENOUGH.toSeconds());
            inCall(LONG_ENOUGH, () -> ConnectionAcquisition.within(LONG_ENOUGH, () -> delivery.execute(status -> {
                jdbc(context).queryForObject("SELECT 1", Integer.class);
                pause(LONG_ENOUGH);
                recordThroughBothCustodians(context);
                return null;
            })));
            assertEquals(4, rows(context, AUDIT));
        });
    }

    @Test
    void aRecordTheDatabaseDoesNotTakeHoldsItsCallNoLongerThanItsOwnTime() {
        assumeTrue(postgres, "H2 ends a lock wait with its own lock timeout");
        onTheHostOfTheAudit(context -> {
            try (Connection other = context.getBean(DataSource.class).getConnection();
                    Statement lock = other.createStatement()) {
                other.setAutoCommit(false);
                lock.execute("LOCK TABLE " + AUDIT + " IN ACCESS EXCLUSIVE MODE");
                long started = System.nanoTime();

                assertEquals("audit.policy_use_write_failed timeout",
                    inCall(Duration.ofSeconds(30), () -> codeOf(() -> recordAPolicyUse(context))));

                assertTrue(Duration.ofNanos(System.nanoTime() - started).toSeconds() < 5, "two seconds, not thirty");
                other.rollback();
            } catch (SQLException failure) {
                throw new IllegalStateException(failure);
            }
        });
    }

    /** Runs {@code work} on a host whose tables are empty. */
    private void onTheHost(Consumer<ApplicationContext> work) {
        run(host(), work);
    }

    /** The same, on a host that maps the table of the runtime's own records too, as the platform audit's module does. */
    private void onTheHostOfTheAudit(Consumer<ApplicationContext> work) {
        run(host().withUserConfiguration(AuditEntity.class), work);
    }

    private ApplicationContextRunner host() {
        return new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                DataSourceAutoConfiguration.class,
                TenantStatementVerifierAutoConfiguration.class,
                HibernateJpaAutoConfiguration.class,
                JpaPersistenceAutoConfiguration.class))
            .withPropertyValues(
                "spring.datasource.url=" + (postgres ? url
                    : "jdbc:h2:mem:late-writes-" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1"),
                "spring.datasource.username=" + (postgres ? System.getenv("BRIX_P0_POSTGRES_USER") : "sa"),
                "spring.datasource.password=" + (postgres ? System.getenv("BRIX_P0_POSTGRES_PASSWORD") : ""),
                "spring.datasource.hikari.maximum-pool-size=" + POOL_SIZE,
                "spring.jpa.hibernate.ddl-auto=none")
            .withBean(BestEffortEventSender.class, () -> sent::add)
            .withBean(IdGeneratorCapability.class, this::numericIds);
    }

    private void run(ApplicationContextRunner host, Consumer<ApplicationContext> work) {
        host.run(context -> {
            assertNull(context.getStartupFailure());
            createTables(jdbc(context));
            try {
                work.accept(context);
            } finally {
                dropTables(jdbc(context));
            }
        });
    }

    /** Runs {@code work} as the runtime runs a task's attempt that has {@code left} to go. */
    private static <T> T inCall(Duration left, Supplier<T> work) {
        return RuntimeInvocations.within(new RuntimeInvocation(CallerIdentity.service(OWNER),
            RuntimeInvocation.Kind.TASK, Set.of(), InvocationScope.platform(), AccessDecision.none(), Optional.empty(),
            Instant.now().plus(left), CancellationSignal.none(), 0), work);
    }

    /** Has another module do an operation that takes {@code operation} and records its outcome past the deadline. */
    private static void recordOnceTheTimeIsUp(ApplicationContext context, PlatformAudit audit, Duration time,
            Duration operation) {
        inCall(time, () -> {
            String outcome = outcomeOf(() -> anotherModule(context).required(() -> {
                pause(operation);
                return jdbc(context).queryForObject("SELECT 1", Integer.class);
            }));
            pause(time);
            whileOthersHoldEveryConnectionForNewWork(context, interrupted(() -> audit.record(outcome)));
            return null;
        });
    }

    /** Runs {@code work} once the time of its call is up, as a handler that was given up on and goes on. */
    private static void inCallThatRanOutOfTime(Runnable work) {
        inCall(SHORT, () -> {
            pause(SHORT.multipliedBy(2));
            work.run();
            return null;
        });
    }

    /** Runs {@code record} on a thread that was interrupted before, as a watchdog does, which still is afterwards. */
    private static Runnable interrupted(Runnable record) {
        return () -> {
            Thread.currentThread().interrupt();
            try {
                record.run();
            } finally {
                assertTrue(Thread.interrupted(), "whoever is asked to stop learns of it after the record");
            }
        };
    }

    private static UnitOfWork anotherModule(ApplicationContext context) {
        return context.getBean(OwnerPersistenceProvider.class).forOwner(OWNER).orElseThrow().unitOfWork();
    }

    /** The platform audit as an operational module gets it: the runtime runs each call in the owner's unit of work. */
    private PlatformAudit platformAudit(ApplicationContext context) {
        OwnerPersistenceProvider owners = context.getBean(OwnerPersistenceProvider.class);
        DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry();
        InternalContractBinder binder = new InternalContractBinder(registry, registry, getClass().getClassLoader(),
            owner -> "platform-audit".equals(owner) ? owners.forOwner(OWNER) : Optional.empty(),
            new ContractWrites(() -> null, JsonMapper.builder().build()));
        binder.bindPlugin(PluginRuntimeDescriptor.builder("platform-audit", "3.2.0", BrixRange.parse(">=3.2.0 <4.0.0"))
                .providedInternalContract(new PluginRuntimeDescriptor.ProvidedInternalContract(
                    "brix.internal.platform.audit", PlatformAudit.class.getName(), "1.1.0", "test.audit.provider",
                    "platform-audit", Set.of()))
                .build(),
            bootstrap -> bootstrap.bind("brix.internal.platform.audit", PlatformAudit.class,
                bound -> outcome -> jdbc(context).update("INSERT INTO platform_records (id, outcome) VALUES (?, ?)",
                    ids.getAndIncrement(), outcome)),
            Set.of());
        binder.activateAndFreeze();
        return binder.require(new OperationalModuleDescriptor.RequiredInternalContract("brix.internal.platform.audit",
            PlatformAudit.class.getName(), BrixRange.parse(">=1.0.0 <2.0.0"), true, "test.audit.allowlist"),
            PlatformAudit.class);
    }

    private static void recordThroughBothCustodians(ApplicationContext context) {
        recordAPolicyUse(context);
        context.getBean(MessageOperationAudit.class).record(MessageOperation.of(MessageOperationAudit.REPLAYED,
            "event-1", "platform-audit.identity-locked", "ops-alice", "projection fixed"));
    }

    private static Object recordAPolicyUse(ApplicationContext context) {
        context.getBean(PolicyAuditWriter.class).record(new PolicyUseRecord(TenantAccessPolicy.LOGIN_TENANT_DISCOVERY,
            5L, "SELF", List.of(910001L), Map.of("entry", "login"), true, null, "0af7651916cd43dd8448eb211c80319c",
            "203.0.113.0/24", null));
        return null;
    }

    private static Object sendACommand(ApplicationContext context) {
        return context.getBean(OwnerPersistenceProvider.class).commandBusFor(OWNER).orElseThrow()
            .send(new OutgoingCommand(CommandType.of("stock.hold", "1.1.0", Reserve.class), new Reserve("sku-1"),
                UUID.randomUUID().toString(), null, null, null));
    }

    private static Optional<SentCommand> statusOfACommand(ApplicationContext context) {
        return context.getBean(OwnerPersistenceProvider.class).commandBusFor(OWNER).orElseThrow().sent("command-1");
    }

    private static Object publishABestEffortEvent(ApplicationContext context) {
        context.getBean(OwnerPersistenceProvider.class).eventBusFor(OWNER).orElseThrow()
            .publishIntegration(new PayloadHostSettingsTest.ChargeNoticedEvent());
        return null;
    }

    /** Runs {@code work} while as many other calls as the pool lets begin hold a connection each. */
    private static void whileOthersHoldEveryConnectionForNewWork(ApplicationContext context, Runnable work) {
        CountDownLatch holding = new CountDownLatch(NEW_WORK);
        CountDownLatch release = new CountDownLatch(1);
        TransactionTemplate transactions = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        ExecutorService others = Executors.newFixedThreadPool(NEW_WORK);
        try {
            for (int call = 0; call < NEW_WORK; call++) {
                others.submit(() -> transactions.execute(status -> {
                    jdbc(context).queryForObject("SELECT 1", Integer.class);
                    holding.countDown();
                    return await(release);
                }));
            }
            assertTrue(await(holding), "every connection for new work is taken");
            work.run();
        } finally {
            release.countDown();
            others.shutdown();
        }
    }

    /** Runs {@code work} while another transaction holds the row that {@link #statementThatWaits} updates. */
    private static void holdingTheRow(JdbcTemplate jdbc, Runnable work) {
        try (Connection other = jdbc.getDataSource().getConnection(); Statement lock = other.createStatement()) {
            other.setAutoCommit(false);
            lock.execute("SELECT id FROM platform_records WHERE id = 0 FOR UPDATE");
            work.run();
            other.rollback();
        } catch (SQLException failure) {
            throw new IllegalStateException(failure);
        }
    }

    /** Waits for the held row, or for itself on H2, whose lock waits end with their own timeout and with nothing else. */
    private String statementThatWaits() {
        return postgres ? "UPDATE platform_records SET outcome = 'late' WHERE id = 0"
            : "SELECT MAX(MOD(X, 7)) FROM SYSTEM_RANGE(1, 1000000000000)";
    }

    private static String outcomeOf(Supplier<?> operation) {
        try {
            operation.get();
            return "succeeded";
        } catch (BrixException failure) {
            return failure.errorCode().wireCode();
        }
    }

    /** The code {@code work} fails with, and the reason where it names one. */
    private static String codeOf(Supplier<?> work) {
        BrixException failure = assertThrows(BrixException.class, work::get);
        Object reason = failure.safeParameters().get("reason");
        return failure.errorCode().wireCode() + (reason == null || failure.errorCode().wireCode().startsWith("event.")
            ? "" : " " + reason);
    }

    private static JdbcTemplate jdbc(ApplicationContext context) {
        return new JdbcTemplate(context.getBean(DataSource.class));
    }

    private static int rows(ApplicationContext context, String table) {
        return jdbc(context).queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    }

    private static boolean await(CountDownLatch latch) {
        try {
            return latch.await(30, TimeUnit.SECONDS);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static void pause(Duration time) {
        try {
            Thread.sleep(time.toMillis());
        } catch (InterruptedException stopped) {
            throw new IllegalStateException(stopped);
        }
    }

    private void createTables(JdbcTemplate jdbc) {
        dropTables(jdbc);
        String json = postgres ? "JSONB" : "JSON";
        jdbc.execute("CREATE TABLE platform_records (id BIGINT PRIMARY KEY, outcome VARCHAR(64) NOT NULL)");
        jdbc.execute("CREATE TABLE " + OUTBOX + " (message_id VARCHAR(64) PRIMARY KEY,"
            + " event_id VARCHAR(64) NOT NULL, message_kind VARCHAR(20) NOT NULL, message_type VARCHAR(128) NOT NULL,"
            + " event_type VARCHAR(128) NOT NULL, schema_version VARCHAR(16) NOT NULL, tenant_id BIGINT,"
            + " partition_key VARCHAR(128) NOT NULL,"
            + " payload " + (postgres ? "JSONB" : "VARCHAR(4000)") + " NOT NULL, reliability VARCHAR(20) NOT NULL,"
            + " producer_plugin_id VARCHAR(128) NOT NULL, scope VARCHAR(20) NOT NULL,"
            + " correlation_id VARCHAR(128) NOT NULL, causation_id VARCHAR(128), traceparent VARCHAR(128),"
            + " tracestate VARCHAR(512), status VARCHAR(20) NOT NULL, occurred_at TIMESTAMP WITH TIME ZONE NOT NULL,"
            + " available_at TIMESTAMP WITH TIME ZONE NOT NULL, attempt_count INTEGER NOT NULL,"
            + " claim_owner VARCHAR(128), claim_until TIMESTAMP WITH TIME ZONE, published_at TIMESTAMP WITH TIME ZONE,"
            + " last_error_code VARCHAR(128), created_at TIMESTAMP WITH TIME ZONE NOT NULL)");
        jdbc.execute("CREATE TABLE " + AUDIT + " (id BIGINT PRIMARY KEY, operator_identity_id BIGINT,"
            + " action VARCHAR(64) NOT NULL, resource_type VARCHAR(64) NOT NULL, resource_id VARCHAR(128),"
            + " affected_tenants " + json + " NOT NULL, description VARCHAR(1000), context " + json + ","
            + " success BOOLEAN NOT NULL, error_code VARCHAR(64),"
            + " created_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP NOT NULL,"
            + " execution_identity VARCHAR(128), reason_code VARCHAR(64), trace_id VARCHAR(64),"
            + " source_ip VARCHAR(64), user_agent VARCHAR(256),"
            + " writer VARCHAR(64) DEFAULT 'platform-identity' NOT NULL)");
        jdbc.update("INSERT INTO platform_records (id, outcome) VALUES (0, 'held')");
    }

    private static void dropTables(JdbcTemplate jdbc) {
        for (String table : List.of("platform_records", OUTBOX, AUDIT)) {
            jdbc.execute("DROP TABLE IF EXISTS " + table);
        }
    }

    /** Numeric ids, as the Snowflake strategy of the host's generator produces them. */
    private IdGeneratorCapability numericIds() {
        return new IdGeneratorCapability() {
            @Override
            public String generate() {
                return Long.toString(ids.getAndIncrement());
            }

            @Override
            public String generate(String prefix) {
                return prefix + generate();
            }

            @Override
            public List<String> generateBatch(int count) {
                return generateBatch("", count);
            }

            @Override
            public List<String> generateBatch(String prefix, int count) {
                return IntStream.range(0, count).mapToObj(id -> generate(prefix)).toList();
            }
        };
    }
}
