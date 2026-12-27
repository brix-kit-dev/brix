/*
 * Copyright 2026 Brix Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.infra.adapter.persistence.jpa;

import static io.infra.adapter.persistence.jpa.TestEndpointCalls.EMPTY_OBJECT;
import static io.infra.adapter.persistence.jpa.TestEndpointCalls.NO_TRACE;
import static io.infra.adapter.persistence.jpa.TestEndpointCalls.typed;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.IntStream;

import javax.sql.DataSource;

import jakarta.persistence.EntityManagerFactory;

import com.zaxxer.hikari.HikariDataSource;
import org.hibernate.cfg.AvailableSettings;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.orm.jpa.persistenceunit.PersistenceManagedTypes;
import org.springframework.orm.jpa.vendor.HibernateJpaDialect;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import io.infra.adapter.persistence.jpa.custodial.PolicyAuditRow;
import io.runtime.manifest.loader.PluginManifestLoader;
import io.runtime.orchestrator.command.OutgoingCommand;
import io.runtime.orchestrator.endpoint.DefaultPluginEndpointDispatcher;
import io.runtime.orchestrator.endpoint.EndpointAccessPolicy;
import io.runtime.orchestrator.endpoint.EndpointMetrics;
import io.runtime.orchestrator.endpoint.EndpointPolicies;
import io.runtime.orchestrator.endpoint.EndpointRoute;
import io.runtime.orchestrator.endpoint.EndpointTracing;
import io.runtime.orchestrator.endpoint.TenantGrantTable;
import io.runtime.orchestrator.event.Failures;
import io.runtime.orchestrator.persistence.OwnerPersistenceProvider;
import io.runtime.orchestrator.persistence.OwnerUnitOfWorkEndpointBoundary;
import io.runtime.orchestrator.persistence.PolicyUseRecord;
import io.runtime.orchestrator.persistence.TenantAccessPolicy;
import io.runtime.sdk.capability.CommandSubmitException;
import io.runtime.sdk.capability.IdGeneratorCapability;
import io.runtime.sdk.capability.PersistenceCapability;
import io.runtime.sdk.capability.PersistenceCapabilityException;
import io.runtime.sdk.capability.UnitOfWork;
import io.runtime.sdk.command.CommandType;
import io.runtime.sdk.error.BrixException;
import io.runtime.sdk.error.PolicyAuditException;
import io.runtime.sdk.event.EventScope;
import io.runtime.sdk.event.IntegrationEvent;
import io.runtime.sdk.plugin.EndpointHandler;
import io.runtime.sdk.plugin.EndpointInvocation;
import io.runtime.sdk.plugin.TraceContext;

/**
 * A write of the platform's own, a command's outbox row or the policy audit's record, says {@code unavailable} when the
 * database is out of reach, so an endpoint answers it 503, as it answers a repository that met the same (standard-link
 * plan queue item 42, D273). Wired as the host wires it: a Hikari pool, Hibernate on {@link ConnectionAcquisition}'s
 * lazy data source, the transaction manager and both writers on the pool. On H2 by default, on PostgreSQL when
 * {@code BRIX_P0_POSTGRES_URL}, {@code BRIX_P0_POSTGRES_USER} and {@code BRIX_P0_POSTGRES_PASSWORD} point at a
 * throwaway database.
 *
 * <p>The wiring decides what the failure looks like. A unit of work, and the audit's own transaction, begin without a
 * connection, and their first statement asks the pool for one: a pool that has none to give fails that statement. A
 * write outside any transaction asks first and gets another exception, the only one of the two that the reasons knew
 * before item 42; the failed statement was {@code failure}, which an endpoint answers 500.</p>
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PlatformWriteOutOfReachTest {

    private static final String OWNER = "test-owner";
    private static final String OUTBOX = "out_of_reach_outbox";
    /** The table and the actions test-owner's manifest registers for the policy audit. */
    private static final String AUDIT = "test_policy_audit";
    /** Ends a wait for a connection before the pool's own timeout does. */
    private static final Duration DEADLINE = Duration.ofMillis(300);
    private static final Duration POOL_TIMEOUT = Duration.ofMillis(600);
    private static final Duration AMPLE = Duration.ofSeconds(10);
    private static final String PATH = "/api/test/stock";

    private final AtomicLong ids = new AtomicLong(1);
    private JdbcTemplate database;
    private Gate gate;
    private HikariDataSource pool;
    private ConnectionAcquisition acquisition;
    private EntityManagerFactory entityManagerFactory;
    private OwnerUnitOfWork unitOfWork;
    private OwnerCommandBus commands;
    private OwnerOutboxEventBus events;
    private JdbcPolicyAuditWriter audit;

    /** A stock unit. */
    record Reserve(String sku) {
    }

    /** An event test-owner's manifest declares. */
    static final class StockHeld extends IntegrationEvent {
        StockHeld() {
            super(EventScope.PLATFORM);
        }

        @Override
        public String eventTypeId() {
            return "MemberAccepted";
        }

        @Override
        public String getRoutingKey() {
            return "member-7";
        }

        @Override
        public Object payload() {
            return Map.of("memberId", 7);
        }
    }

    @BeforeAll
    void open() {
        String url = System.getenv("BRIX_P0_POSTGRES_URL");
        boolean postgres = url != null && !url.isBlank();
        DriverManagerDataSource server = postgres
            ? new DriverManagerDataSource(url, System.getenv("BRIX_P0_POSTGRES_USER"),
                System.getenv("BRIX_P0_POSTGRES_PASSWORD"))
            : new DriverManagerDataSource("jdbc:h2:mem:out-of-reach-" + UUID.randomUUID()
                + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
        database = new JdbcTemplate(server);
        createTables(postgres ? "JSONB" : "JSON", postgres ? "JSONB" : "VARCHAR(4000)");
        gate = new Gate(server);
        pool = new HikariDataSource();
        pool.setDataSource(gate);
        pool.setMaximumPoolSize(2);
        pool.setMinimumIdle(0);
        pool.setConnectionTimeout(POOL_TIMEOUT.toMillis());
        acquisition = new ConnectionAcquisition();
        LocalContainerEntityManagerFactoryBean factory = new LocalContainerEntityManagerFactoryBean();
        factory.setDataSource(pool);
        factory.setManagedTypes(PersistenceManagedTypes.of(List.of(PolicyAuditRow.class.getName()), List.of()));
        factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
        factory.setJpaPropertyMap(Map.of(AvailableSettings.JAKARTA_NON_JTA_DATASOURCE, acquisition.lazy(pool)));
        factory.afterPropertiesSet();
        entityManagerFactory = factory.getObject();
        JpaTransactionManager transactions = new JpaTransactionManager(entityManagerFactory);
        unitOfWork = new OwnerUnitOfWork(OWNER, entityManagerFactory,
            SharedEntityManagerCreator.createSharedEntityManager(entityManagerFactory), transactions,
            JpaTestEnvironment.TRANSACTION_TIMEOUT, new PersistenceFailureTranslator(new HibernateJpaDialect()),
            OwnerTenantTables.none(OWNER));
        commands = new OwnerCommandBus(OWNER, OUTBOX, pool, transactions, AMPLE, Clock.systemUTC());
        ClassLoader classes = getClass().getClassLoader();
        events = new OwnerOutboxEventBus(OWNER, OUTBOX, new PluginManifestLoader()
            .loadActiveFromClasspath(PlatformWriteOutOfReachTest.class).getEvents().getPublishes(), classes, pool,
            Clock.systemUTC(), () -> null);
        audit = new JdbcPolicyAuditWriter(new OwnerDirectory(getClass().getClassLoader(), new PluginManifestLoader()),
            entityManagerFactory, transactions, pool, this::numericIds);
        // The writers read the database's product once, on their first write.
        unitOfWork.required(this::sendACommand);
        unitOfWork.required(this::publishAnEvent);
        recordAPolicyUse();
    }

    @BeforeEach
    void empty() {
        database.update("DELETE FROM " + OUTBOX);
        database.update("DELETE FROM " + AUDIT);
    }

    @AfterAll
    void close() {
        entityManagerFactory.close();
        acquisition.close();
        pool.close();
        dropTables();
    }

    @Test
    void aCommandThatIsTheFirstStatementOfAUnitOfWorkWhileThePoolHasNoConnectionToGive() throws Exception {
        whileThePoolIsExhausted(() -> {
            // Whichever ends the wait: the unit of work's deadline, or the pool's own timeout.
            assertUnavailable(() -> unitOfWork.requiredWithin(DEADLINE, this::sendACommand));
            assertUnavailable(() -> unitOfWork.required(this::sendACommand));
            assertUnavailable(() -> ConnectionAcquisition.within(DEADLINE, this::sendACommand));
            assertUnavailable(this::sendACommand);
        });
        assertWrittenOnlyNow();
    }

    @Test
    void aPolicyUseRecordedWhileThePoolHasNoConnectionToGive() throws Exception {
        whileThePoolIsExhausted(() -> {
            // As at a sign-in, outside any unit of work, and as a delivery does, inside its subscriber's.
            assertUnavailable(() -> ConnectionAcquisition.within(DEADLINE, this::recordAPolicyUse));
            assertUnavailable(this::recordAPolicyUse);
            assertUnavailable(() -> unitOfWork.requiredWithin(DEADLINE, this::recordAPolicyUse));
        });
        assertWrittenOnlyNow();
    }

    @Test
    void bothWhileTheDatabaseRefusesConnections() {
        // Not reachable, out of connections, starting up.
        for (String sqlState : List.of("08001", "53300", "57P03")) {
            gate.refusing = sqlState;
            try {
                pool.getHikariPoolMXBean().softEvictConnections();
                assertUnavailable(() -> unitOfWork.requiredWithin(AMPLE, this::sendACommand));
                assertUnavailable(() -> ConnectionAcquisition.within(AMPLE, this::recordAPolicyUse));
            } finally {
                gate.refusing = null;
                awaitAConnection();
            }
        }
        assertWrittenOnlyNow();
    }

    @Test
    void anEventPublishedWhileThePoolHasNoConnectionToGive() throws Exception {
        // Standard-link plan §11.1, item 17 of the 22, D413: a handler that caught it caught a JDBC exception.
        whileThePoolIsExhausted(() -> {
            AtomicReference<RuntimeException> caught = new AtomicReference<>();
            PersistenceCapabilityException refused = assertThrows(PersistenceCapabilityException.class,
                () -> unitOfWork.requiredWithin(DEADLINE, () -> {
                    try {
                        return publishAnEvent();
                    } catch (RuntimeException failure) {
                        caught.set(failure);
                        throw failure;
                    }
                }));
            assertSame(caught.get(), refused);
            assertEquals(PersistenceCapabilityException.Code.UNAVAILABLE, refused.code());
        });
        assertWrittenOnlyNow();
    }

    @Test
    void anEventPublishedTwiceIsNoDuplicateAmongThePluginsData() {
        // The outbox has a row with its id already. A handler of a command that lets this out does not reject it (D413).
        StockHeld event = new StockHeld();
        PersistenceCapabilityException refused = assertThrows(PersistenceCapabilityException.class,
            () -> unitOfWork.required(() -> {
                events.publishIntegration(event);
                events.publishIntegration(event);
                return null;
            }));

        assertEquals(PersistenceCapabilityException.Code.DATA_INTEGRITY_VIOLATION, refused.code());
    }

    @Test
    void anEndpointWhoseHandlerSendsACommandThenIsAnswered503() throws Exception {
        List<String> answered = new ArrayList<>();
        DefaultPluginEndpointDispatcher dispatcher = dispatcher(answered, invocation -> {
            sendACommand();
            return CompletableFuture.completedFuture(Map.of("queued", 1));
        });

        whileThePoolIsExhausted(() -> assertThrows(CommandSubmitException.class,
            () -> dispatcher.invoke("POST", PATH, EMPTY_OBJECT, Map.of(), Map.of(), NO_TRACE)));
        dispatcher.invoke("POST", PATH, EMPTY_OBJECT, Map.of(), Map.of(), NO_TRACE);

        // It was 500 before item 42.
        assertEquals(List.of("503 command.outbox_append_failed", "200 null"), answered);
        assertEquals(1, rows(OUTBOX), "only the second call's command");
    }

    private Object sendACommand() {
        return commands.send(new OutgoingCommand(CommandType.of("stock.hold", "1.1.0", Reserve.class),
            new Reserve("sku-1"), UUID.randomUUID().toString(), null, null, null));
    }

    private Object publishAnEvent() {
        events.publishIntegration(new StockHeld());
        return null;
    }

    private Object recordAPolicyUse() {
        audit.record(new PolicyUseRecord(TenantAccessPolicy.LOGIN_TENANT_DISCOVERY, 5L, "SELF", List.of(910001L),
            Map.of("entry", "login"), true, null, "0af7651916cd43dd8448eb211c80319c", "203.0.113.0/24", null));
        return null;
    }

    /** Runs {@code work} while other callers hold every connection of the pool. */
    private void whileThePoolIsExhausted(Runnable work) throws SQLException {
        List<Connection> taken = new ArrayList<>();
        try {
            for (int connection = 0; connection < pool.getMaximumPoolSize(); connection++) {
                taken.add(pool.getConnection());
            }
            work.run();
        } finally {
            for (Connection connection : taken) {
                connection.close();
            }
        }
    }

    /** Waits until the pool asks the database again: after refusals Hikari pauses, for up to five seconds. */
    private void awaitAConnection() {
        long until = System.nanoTime() + AMPLE.toNanos();
        while (true) {
            try (Connection back = pool.getConnection()) {
                return;
            } catch (SQLException notYet) {
                if (System.nanoTime() - until >= 0) {
                    throw new AssertionError("the pool did not recover in " + AMPLE, notYet);
                }
            }
        }
    }

    private static void assertUnavailable(Supplier<Object> write) {
        BrixException refused = assertThrows(BrixException.class, write::get);
        assertEquals(refused instanceof CommandSubmitException
                ? CommandSubmitException.Code.OUTBOX_APPEND_FAILED : PolicyAuditException.Code.POLICY_USE_WRITE_FAILED,
            refused.errorCode());
        assertEquals("unavailable", refused.safeParameters().get("reason"),
            () -> refused + " <- " + refused.getCause());
        // What the deliveries of events and commands go by: they wait for the database then (D413).
        assertTrue(Failures.carries(refused, PersistenceCapabilityException.Code.UNAVAILABLE));
    }

    /** The refused writes left nothing behind, and both are written once the database is there again. */
    private void assertWrittenOnlyNow() {
        assertEquals(0, rows(OUTBOX) + rows(AUDIT));
        unitOfWork.requiredWithin(AMPLE, () -> {
            recordAPolicyUse();
            return sendACommand();
        });
        assertEquals(List.of(1, 1), List.of(rows(OUTBOX), rows(AUDIT)));
    }

    private int rows(String table) {
        return database.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    }

    /** The host's dispatcher with one endpoint of this owner; records the status and the code it answers. */
    private DefaultPluginEndpointDispatcher dispatcher(List<String> answered,
            Function<EndpointInvocation<JsonNode>, CompletionStage<Map<String, Integer>>> work) {
        // Convergence list point 45k-2b-3: a class that names its request type; the runtime starts no lambda.
        EndpointHandler<JsonNode, Map<String, Integer>> handler = typed(work);
        EndpointTracing tracing = (route, caller) -> {
            TraceContext trace = EndpointTracing.EndpointSpan.untraced().trace();
            return new EndpointTracing.EndpointSpan() {
                @Override
                public TraceContext trace() {
                    return trace;
                }

                @Override
                public void finished(int status, String errorCode) {
                    answered.add(status + " " + errorCode);
                }

                @Override
                public void close() {
                }
            };
        };
        OwnerPersistenceProvider owners = new OwnerPersistenceProvider() {
            @Override
            public Optional<PersistenceCapability> forOwner(String ownerModuleId) {
                return Optional.of(new PersistenceCapability() {
                    @Override
                    public <R> R repository(Class<R> repositoryType) {
                        throw new UnsupportedOperationException("the endpoint only sends a command");
                    }

                    @Override
                    public UnitOfWork unitOfWork() {
                        return unitOfWork;
                    }
                });
            }

            @Override
            public <T> T readWrite(String ownerModuleId, Duration timeout, Supplier<T> work) {
                // As the host's OwnerPersistenceUnits does.
                return unitOfWork.requiredWithin(timeout, work);
            }
        };
        DefaultPluginEndpointDispatcher dispatcher = new DefaultPluginEndpointDispatcher(
            EndpointPolicies.Limits.defaults(AMPLE), new OwnerUnitOfWorkEndpointBoundary(owners),
            JsonMapper.builder().build(), tracing, EndpointMetrics.NOOP, () -> null);
        EndpointAccessPolicy anonymous = EndpointAccessPolicy.fromDeclaration(
            Map.of("mode", "anonymous", "policyRef", "approved-anonymous"),
            Map.of("resourcePolicyRef", "public-data"), Map.of("mode", "forbidden"));
        dispatcher.replaceSnapshot(List.of(new EndpointRoute(OWNER, "test.stock.hold.v1", "POST", PATH, anonymous,
            handler, TestEndpointSchemas.any())), TenantGrantTable.empty());
        return dispatcher;
    }

    private void createTables(String json, String payload) {
        dropTables();
        database.execute("CREATE TABLE " + OUTBOX + " (message_id VARCHAR(64) PRIMARY KEY,"
            + " event_id VARCHAR(64) NOT NULL, message_kind VARCHAR(20) NOT NULL, message_type VARCHAR(128) NOT NULL,"
            + " event_type VARCHAR(128) NOT NULL, schema_version VARCHAR(16) NOT NULL, tenant_id BIGINT,"
            + " partition_key VARCHAR(128) NOT NULL,"
            + " payload " + payload + " NOT NULL, reliability VARCHAR(20) NOT NULL,"
            + " producer_plugin_id VARCHAR(128) NOT NULL, scope VARCHAR(20) NOT NULL,"
            + " correlation_id VARCHAR(128) NOT NULL, causation_id VARCHAR(128), traceparent VARCHAR(128),"
            + " tracestate VARCHAR(512), status VARCHAR(20) NOT NULL, occurred_at TIMESTAMP WITH TIME ZONE NOT NULL,"
            + " available_at TIMESTAMP WITH TIME ZONE NOT NULL, attempt_count INTEGER NOT NULL,"
            + " claim_owner VARCHAR(128), claim_until TIMESTAMP WITH TIME ZONE, published_at TIMESTAMP WITH TIME ZONE,"
            + " last_error_code VARCHAR(128), created_at TIMESTAMP WITH TIME ZONE NOT NULL)");
        database.execute("CREATE TABLE " + AUDIT + " (id BIGINT PRIMARY KEY, operator_identity_id BIGINT,"
            + " action VARCHAR(64) NOT NULL, resource_type VARCHAR(64) NOT NULL, resource_id VARCHAR(128),"
            + " affected_tenants " + json + " NOT NULL, description VARCHAR(1000), context " + json + ","
            + " success BOOLEAN NOT NULL, error_code VARCHAR(64),"
            + " created_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP NOT NULL,"
            + " execution_identity VARCHAR(128), reason_code VARCHAR(64), trace_id VARCHAR(64),"
            + " source_ip VARCHAR(64), user_agent VARCHAR(256),"
            + " writer VARCHAR(64) DEFAULT 'platform-identity' NOT NULL)");
    }

    private void dropTables() {
        database.execute("DROP TABLE IF EXISTS " + OUTBOX);
        database.execute("DROP TABLE IF EXISTS " + AUDIT);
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

    /** The database, which refuses new connections with a SQL state while one is set. */
    private static final class Gate extends DelegatingDataSource {

        private volatile String refusing;

        Gate(DataSource database) {
            super(database);
        }

        @Override
        public Connection getConnection() throws SQLException {
            String sqlState = refusing;
            if (sqlState != null) {
                throw new SQLException("the database refuses the connection", sqlState);
            }
            return super.getConnection();
        }
    }
}
