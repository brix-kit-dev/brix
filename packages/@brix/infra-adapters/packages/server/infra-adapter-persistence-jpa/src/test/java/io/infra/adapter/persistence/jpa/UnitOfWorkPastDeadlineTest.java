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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.sql.Connection;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Function;
import java.util.function.Supplier;

import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;

import com.zaxxer.hikari.HikariDataSource;
import org.hibernate.cfg.AvailableSettings;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.orm.jpa.persistenceunit.PersistenceManagedTypes;
import org.springframework.orm.jpa.vendor.HibernateJpaDialect;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.transaction.support.TransactionSynchronizationUtils;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import io.infra.adapter.persistence.jpa.fixture.ForeignNote;
import io.infra.adapter.persistence.jpa.fixture.ForeignNoteRepository;
import io.infra.adapter.persistence.jpa.fixture.OwnedNote;
import io.infra.adapter.persistence.jpa.fixture.OwnedNoteRepository;
import io.runtime.orchestrator.endpoint.DefaultPluginEndpointDispatcher;
import io.runtime.orchestrator.endpoint.EndpointAccessPolicy;
import io.runtime.orchestrator.endpoint.EndpointDeadlineExceededException;
import io.runtime.orchestrator.endpoint.EndpointMetrics;
import io.runtime.orchestrator.endpoint.EndpointPolicies;
import io.runtime.orchestrator.endpoint.EndpointRoute;
import io.runtime.orchestrator.endpoint.EndpointTracing;
import io.runtime.orchestrator.endpoint.TenantGrantTable;
import io.runtime.orchestrator.event.DeliveryDeadline;
import io.runtime.orchestrator.event.EventDelivery;
import io.runtime.orchestrator.event.EventDeliveryException;
import io.runtime.orchestrator.event.SubscriptionDelivery;
import io.runtime.orchestrator.invocation.RunningCall;
import io.runtime.orchestrator.persistence.OwnerPersistenceProvider;
import io.runtime.orchestrator.persistence.OwnerUnitOfWorkEndpointBoundary;
import io.runtime.sdk.capability.PersistenceCapability;
import io.runtime.sdk.capability.PersistenceCapabilityException;
import io.runtime.sdk.capability.PersistenceCapabilityException.Code;
import io.runtime.sdk.error.ErrorCategory;
import io.runtime.sdk.plugin.EndpointHandler;
import io.runtime.sdk.plugin.EndpointInvocation;

/**
 * A unit of work past its deadline fails with {@code persistence.timeout}, whichever statement meets the deadline and
 * whichever layer notices (standard-link plan queue item 41, D272). Wired as the host wires it: a Hikari pool,
 * Hibernate on {@link ConnectionAcquisition}'s lazy data source, the transaction manager on the pool. On H2 by
 * default, on PostgreSQL when {@code BRIX_P0_POSTGRES_URL}, {@code BRIX_P0_POSTGRES_USER} and
 * {@code BRIX_P0_POSTGRES_PASSWORD} point at a throwaway database.
 *
 * <p>The deadline is 800 ms, so connection waits end at 0.8 s, and the transaction Spring and Hibernate count in whole
 * seconds lasts 1 s. Work here meets its deadline at 1.3 s, after both. Before item 41 the statements Hibernate
 * prepares, its flush, and Spring Data's derived queries failed there with {@code persistence.failure}, which an
 * endpoint answers 500; only JPQL queries and statements the database cancels said {@code persistence.timeout},
 * 504.</p>
 *
 * <p>A unit of work that holds no connection yet asks for its first one at 1.3 s and is refused. Before item 41 that
 * read as the database out of reach, {@code persistence.unavailable}, which an endpoint answers 503 and a delivery
 * waits for without spending an attempt. A connection asked for in time that the pool does not give by the deadline
 * still reads so.</p>
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class UnitOfWorkPastDeadlineTest {

    private static final String OWNER = "owner-a";
    private static final String OTHER_OWNER = "owner-b";
    private static final Duration DEADLINE = Duration.ofMillis(800);
    private static final Duration PAST_IT = Duration.ofMillis(1300);
    private static final String PATH = "/api/test/notes";

    private HikariDataSource pool;
    private ConnectionAcquisition acquisition;
    private EntityManagerFactory entityManagerFactory;
    private OwnerPersistenceValidator validator;
    private JpaOwnerPersistence persistence;
    private OwnerUnitOfWork unitOfWork;
    private OwnerPersistenceValidator otherValidator;
    private JpaOwnerPersistence otherOwner;
    private EntityManager shared;
    private OwnedNoteRepository notes;
    private boolean postgres;

    @BeforeAll
    void open() {
        String url = System.getenv("BRIX_P0_POSTGRES_URL");
        postgres = url != null && !url.isBlank();
        pool = new HikariDataSource();
        if (postgres) {
            pool.setJdbcUrl(url);
            pool.setUsername(System.getenv("BRIX_P0_POSTGRES_USER"));
            pool.setPassword(System.getenv("BRIX_P0_POSTGRES_PASSWORD"));
        } else {
            pool.setJdbcUrl("jdbc:h2:mem:past-deadline-" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
        }
        pool.setMaximumPoolSize(4);
        acquisition = new ConnectionAcquisition();
        LocalContainerEntityManagerFactoryBean factory = new LocalContainerEntityManagerFactoryBean();
        factory.setDataSource(pool);
        factory.setManagedTypes(PersistenceManagedTypes.of(
            List.of(OwnedNote.class.getName(), ForeignNote.class.getName()), List.of()));
        factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
        factory.setJpaPropertyMap(Map.of(
            AvailableSettings.HBM2DDL_AUTO, "create-drop",
            AvailableSettings.JAKARTA_NON_JTA_DATASOURCE, acquisition.lazy(pool)));
        factory.afterPropertiesSet();
        entityManagerFactory = factory.getObject();
        JpaTransactionManager transactionManager = new JpaTransactionManager(entityManagerFactory);
        shared = SharedEntityManagerCreator.createSharedEntityManager(entityManagerFactory);
        PersistenceFailureTranslator translator = new PersistenceFailureTranslator(new HibernateJpaDialect());
        validator = OwnerPersistenceValidator.create(OWNER, Set.of(OwnedNote.class), entityManagerFactory, pool,
            JpaTestEnvironment.GLOBAL_TABLES, Map.of());
        unitOfWork = new OwnerUnitOfWork(OWNER, entityManagerFactory, shared, transactionManager,
            JpaTestEnvironment.TRANSACTION_TIMEOUT, translator, validator.tenantTables());
        persistence = new JpaOwnerPersistence(OWNER, type -> OWNER, shared, validator, unitOfWork, translator);
        otherValidator = OwnerPersistenceValidator.create(OTHER_OWNER, Set.of(ForeignNote.class), entityManagerFactory,
            pool, JpaTestEnvironment.GLOBAL_TABLES, Map.of());
        otherOwner = new JpaOwnerPersistence(OTHER_OWNER, type -> OTHER_OWNER, shared, otherValidator,
            new OwnerUnitOfWork(OTHER_OWNER, entityManagerFactory, shared, transactionManager,
                JpaTestEnvironment.TRANSACTION_TIMEOUT, translator, otherValidator.tenantTables()), translator);
        notes = persistence.repository(OwnedNoteRepository.class);
        unitOfWork.required(() -> notes.save(new OwnedNote(1L, "n-1", "committed")));
        unitOfWork.required(() -> notes.save(new OwnedNote(2L, "n-2", "committed")));
    }

    @AfterAll
    void close() {
        otherValidator.close();
        validator.close();
        entityManagerFactory.close();
        acquisition.close();
        pool.close();
    }

    @Test
    void aSaveFlushedPastTheDeadlineIsATimeout() {
        // Hibernate refuses to prepare the insert.
        assertTimeout(pastTheDeadline(() -> {
            notes.save(new OwnedNote(3L, "n-3", "late"));
            notes.flush();
            return null;
        }));
        assertEquals(Optional.empty(), unitOfWork.readOnly(() -> notes.findById(3L)));
    }

    @Test
    void aLookupByIdPastTheDeadlineIsATimeout() {
        // Hibernate refuses to prepare the select of a row the session has not loaded.
        assertTimeout(pastTheDeadline(() -> notes.findById(2L)));
    }

    @Test
    void aDerivedQueryPastTheDeadlineIsATimeout() {
        // Spring refuses to create the query, and Spring Data wraps that as if the query's JPQL were wrong.
        assertTimeout(pastTheDeadline(() -> notes.findByCode("n-2")));
    }

    @Test
    void aDerivedQueryThatIsTheFirstStatementPastTheDeadlineIsATimeout() {
        // Spring refuses before any connection is asked for.
        assertTimeout(firstPastTheDeadline(() -> notes.findByCode("n-2")));
    }

    @Test
    void aFirstStatementThatAsksForItsConnectionPastTheDeadlineIsATimeout() {
        // Hibernate's statements and the platform's own JDBC writes, which share the unit of work's connection.
        assertTimeout(firstPastTheDeadline(() -> notes.findById(2L)));
        assertTimeout(firstPastTheDeadline(() -> notes.saveAndFlush(new OwnedNote(5L, "n-5", "late"))));
        assertTimeout(firstPastTheDeadline(() -> new JdbcTemplate(pool)
            .update("update owned_note set note_text = 'late' where id = 2")));
        assertTimeout(failure(() -> unitOfWork.readOnlyWithin(DEADLINE, () -> {
            pauseUntil(System.nanoTime());
            return notes.findById(2L);
        })));
        assertEquals(Optional.empty(), unitOfWork.readOnly(() -> notes.findById(5L)));
        assertEquals("committed", textOf("n-2"));
    }

    @Test
    void aFirstStatementThatIsTheFlushAtTheCommitPastTheDeadlineIsATimeout() {
        // An entity persisted with its id needs no statement before the flush, so the commit asks for the connection.
        assertTimeout(failure(() -> unitOfWork.requiredWithin(DEADLINE, () -> {
            shared.persist(new OwnedNote(6L, "n-6", "late"));
            pauseUntil(System.nanoTime());
            return null;
        })));
        assertEquals(Optional.empty(), unitOfWork.readOnly(() -> notes.findById(6L)));
    }

    @Test
    void aConnectionIsRefusedAtTheExactDeadlineWhereSpringAndHibernateCountWholeSeconds() {
        // 1.2 s, so Spring and Hibernate would go on until 2 s: at 1.3 s only the refusal tells, for a query too.
        Duration deadline = Duration.ofMillis(1200);
        for (Supplier<Object> late : List.<Supplier<Object>>of(
                () -> notes.findById(2L), () -> notes.findByCode("n-2"), () -> notes.findByText("committed"))) {
            assertTimeout(failure(() -> unitOfWork.requiredWithin(deadline, () -> {
                pauseUntil(System.nanoTime());
                return late.get();
            })));
        }
    }

    @Test
    void aDeliveryWhoseHandlerReachesAnotherOwnerPastItsDeadlineSpendsAnAttempt() {
        // The delivery's unit of work holds a connection from its inbox record on. The other owner's is a new one, with
        // a timeout of its own that has hardly begun, so the refusal itself has to say that the time is up.
        ForeignNoteRepository othersNotes = otherOwner.repository(ForeignNoteRepository.class);
        PersistenceCapabilityException late = failure(() -> DeliveryDeadline.inUnitOfWork(owners(), OWNER,
            Clock.systemUTC(), Clock.systemUTC().instant().plus(DEADLINE), () -> {
                long started = System.nanoTime();
                notes.findByCode("n-1");
                pauseUntil(started);
                return otherOwner.unitOfWork().required(() -> othersNotes.findById(1L));
            }));

        assertTimeout(late, OTHER_OWNER);
        assertEquals(EventDelivery.HANDLER_FAILED, deliveryFailure(late).errorCode());
    }

    @Test
    void aWaitForAConnectionThatTheDeadlineEndsIsStillTheDatabaseOutOfReach() throws Exception {
        // Asked for in time, and the pool had none to give, as when the database is down (plan D48): a delivery waits.
        List<Connection> taken = new ArrayList<>();
        try {
            for (int connection = 0; connection < pool.getMaximumPoolSize(); connection++) {
                taken.add(pool.getConnection());
            }

            PersistenceCapabilityException waited = failure(
                () -> unitOfWork.requiredWithin(DEADLINE, () -> notes.findById(2L)));

            assertEquals(Code.UNAVAILABLE, waited.code(), () -> "failed with " + waited.code() + ": " + chain(waited));
            assertEquals(SubscriptionDelivery.OWNER_UNAVAILABLE, deliveryFailure(waited).errorCode());
        } finally {
            for (Connection connection : taken) {
                connection.close();
            }
        }
    }

    @Test
    void aChangeFlushedAtTheCommitPastTheDeadlineIsATimeout() {
        // Changed in time; Hibernate refuses the flush at the commit.
        assertTimeout(failure(() -> unitOfWork.requiredWithin(DEADLINE, () -> {
            long started = System.nanoTime();
            notes.findByCode("n-1").orElseThrow().setText("flushed late");
            pauseUntil(started);
            return null;
        })));
        assertEquals("committed", textOf("n-1"));
    }

    @Test
    void changesFlushedBeforeAReadOnlySectionPastTheDeadlineAreATimeout() {
        assertTimeout(failure(() -> unitOfWork.requiredWithin(DEADLINE, () -> {
            long started = System.nanoTime();
            notes.findByCode("n-1").orElseThrow().setText("flushed before reading");
            pauseUntil(started);
            return unitOfWork.readOnly(() -> notes.count());
        })));
        assertEquals("committed", textOf("n-1"));
    }

    @Test
    void changesFlushedForACommitCallbackPastTheDeadlineAreATimeout() {
        // As the notification capability flushes before it sends, from a callback before the commit.
        assertTimeout(failure(() -> unitOfWork.requiredWithin(DEADLINE, () -> {
            long started = System.nanoTime();
            notes.findByCode("n-1").orElseThrow().setText("flushed for a callback");
            pauseUntil(started);
            TransactionSynchronizationUtils.triggerFlush();
            return null;
        })));
        assertEquals("committed", textOf("n-1"));
    }

    @Test
    void aJpqlQueryAndAnUpdatePastTheDeadlineAreATimeoutAsBefore() {
        // Spring refuses to create them, and Spring Data passes that on unwrapped.
        assertTimeout(pastTheDeadline(() -> notes.findByText("committed")));
        assertTimeout(pastTheDeadline(() -> notes.rename(2L, "renamed late")));
        assertEquals("committed", textOf("n-2"));
    }

    @Test
    void aFailureNoLayerCallsATimeoutIsOneOnlyPastTheDeadline() {
        // The deadline decides: the same usage error is a failure in time and a timeout after it.
        PersistenceCapabilityException inTime = failure(() -> unitOfWork.requiredWithin(DEADLINE, () -> {
            notes.findByCode("n-1");
            return notes.findById(null);
        }));
        assertEquals(Code.FAILURE, inTime.code());
        assertTimeout(pastTheDeadline(() -> notes.findById(null)));
    }

    @Test
    void aStatementTheDatabaseCancelsAtTheDeadlineIsATimeoutAsBefore() throws Exception {
        assumeTrue(postgres, "H2 ends a lock wait with its own lock timeout");
        try (Connection other = pool.getConnection()) {
            other.setAutoCommit(false);
            try (Statement lock = other.createStatement()) {
                lock.execute("select id from owned_note where id = 2 for update");
            }
            try {
                // The update waits for the row until the database cancels it at the transaction's timeout.
                PersistenceCapabilityException cancelled = failure(() -> unitOfWork.requiredWithin(DEADLINE, () -> {
                    notes.findByCode("n-1");
                    return notes.rename(2L, "blocked");
                }));
                assertTimeout(cancelled);
            } finally {
                other.rollback();
            }
        }
        assertEquals("committed", textOf("n-2"));
    }

    @Test
    void anEndpointWhoseHandlerWritesPastItsDeadlineIsAnswered504() {
        // It was answered 500 before item 41. From the deadline on the runtime says what the call ends with, and the
        // write's own failure is the cause (waits and connections design §2, D386).
        DefaultPluginEndpointDispatcher dispatcher = dispatcher(invocation -> {
            long started = System.nanoTime();
            notes.findByCode("n-1");
            pauseUntil(started);
            notes.saveAndFlush(new OwnedNote(4L, "n-4", "late"));
            return CompletableFuture.completedFuture(Map.of("id", 4));
        });

        assertTimeout(causeOf504(dispatcher));
        assertEquals(Optional.empty(), unitOfWork.readOnly(() -> notes.findById(4L)));
    }

    @Test
    void anEndpointWhoseHandlerFirstReachesTheDatabasePastItsDeadlineIsAnswered504() {
        // Answered 504 like any late handler; before, 503, as if the database could not be reached.
        DefaultPluginEndpointDispatcher dispatcher = dispatcher(invocation -> {
            pauseUntil(System.nanoTime());
            notes.findById(2L);
            return CompletableFuture.completedFuture(Map.of("id", 2));
        });

        assertTimeout(causeOf504(dispatcher));
    }

    @Test
    void whatARequestReadsBeforeItsEndpointWaitsFiveSecondsForAConnectionAtMost() throws Exception {
        // Waits and connections design §3.1 (D387): to check its token a request waited as long as the pool lets it, half
        // a minute, and was answered 500 then.
        List<Connection> taken = new ArrayList<>();
        try (RunningCall.Admission admission = RunningCall.admission()) {
            for (int connection = 0; connection < pool.getMaximumPoolSize(); connection++) {
                taken.add(pool.getConnection());
            }
            long started = System.nanoTime();

            PersistenceCapabilityException waited = failure(() -> unitOfWork.readOnly(() -> notes.findById(2L)));

            double seconds = (System.nanoTime() - started) / 1e9;
            assertEquals(Code.UNAVAILABLE, waited.code(), () -> "failed with " + waited.code() + ": " + chain(waited));
            assertTrue(seconds > 4.9 && seconds < 8, () -> "after " + seconds + " s");
            assertFalse(Thread.currentThread().isInterrupted(), "the thread goes on to answer the request");
        } finally {
            for (Connection connection : taken) {
                connection.close();
            }
        }
        assertEquals("committed", textOf("n-2"));
    }

    /** Runs {@code late} as the first statement of a unit of work past its deadline, which holds no connection yet. */
    private PersistenceCapabilityException firstPastTheDeadline(Supplier<Object> late) {
        return failure(() -> unitOfWork.requiredWithin(DEADLINE, () -> {
            pauseUntil(System.nanoTime());
            return late.get();
        }));
    }

    /** Runs {@code late} in a unit of work that held a connection in time and runs it after its deadline. */
    private PersistenceCapabilityException pastTheDeadline(Supplier<Object> late) {
        return failure(() -> unitOfWork.requiredWithin(DEADLINE, () -> {
            long started = System.nanoTime();
            notes.findByCode("n-1");
            pauseUntil(started);
            return late.get();
        }));
    }

    /** What the call ended with that {@code dispatcher} answers 504. */
    private static PersistenceCapabilityException causeOf504(DefaultPluginEndpointDispatcher dispatcher) {
        EndpointDeadlineExceededException late = assertThrows(EndpointDeadlineExceededException.class,
            () -> dispatcher.invoke("POST", PATH, EMPTY_OBJECT, Map.of(), Map.of(), NO_TRACE));
        return assertInstanceOf(PersistenceCapabilityException.class, late.getCause(), () -> chain(late));
    }

    private static PersistenceCapabilityException failure(Supplier<Object> work) {
        return assertThrows(PersistenceCapabilityException.class, work::get);
    }

    private static void assertTimeout(PersistenceCapabilityException failure) {
        assertTimeout(failure, OWNER);
    }

    private static void assertTimeout(PersistenceCapabilityException failure, String owner) {
        assertEquals(Code.TIMEOUT, failure.code(), () -> "failed with " + failure.code() + ": " + chain(failure));
        assertEquals(ErrorCategory.DEADLINE_EXCEEDED, failure.code().category());
        assertEquals(Map.of("owner", owner), failure.safeParameters());
    }

    /** What the delivery core makes of a handler that let {@code failure} out. */
    private static EventDeliveryException deliveryFailure(PersistenceCapabilityException failure) {
        return EventDeliveryException.whileHandling(EventDelivery.HANDLER_FAILED, EventDelivery.HANDLER_TIMED_OUT,
            "the handler failed", failure);
    }

    private String textOf(String code) {
        return unitOfWork.readOnly(() -> notes.findByCode(code).orElseThrow().getText());
    }

    /** This owner's persistence as the host hands it to the runtime. */
    private OwnerPersistenceProvider owners() {
        return new OwnerPersistenceProvider() {
            @Override
            public Optional<PersistenceCapability> forOwner(String ownerModuleId) {
                return OWNER.equals(ownerModuleId) ? Optional.of(persistence) : Optional.empty();
            }

            @Override
            public <T> T readWrite(String ownerModuleId, Duration timeout, Supplier<T> work) {
                // As the host's OwnerPersistenceUnits does.
                return unitOfWork.requiredWithin(timeout, work);
            }
        };
    }

    private DefaultPluginEndpointDispatcher dispatcher(
            Function<EndpointInvocation<JsonNode>, CompletionStage<Map<String, Integer>>> work) {
        // Convergence list point 45k-2b-3: a class that names its request type; the runtime starts no lambda.
        EndpointHandler<JsonNode, Map<String, Integer>> handler = typed(work);
        DefaultPluginEndpointDispatcher dispatcher = new DefaultPluginEndpointDispatcher(
            EndpointPolicies.Limits.defaults(DEADLINE), new OwnerUnitOfWorkEndpointBoundary(owners()),
            JsonMapper.builder().build(), EndpointTracing.NOOP, EndpointMetrics.NOOP, () -> null);
        EndpointAccessPolicy anonymous = EndpointAccessPolicy.fromDeclaration(
            Map.of("mode", "anonymous", "policyRef", "approved-anonymous"),
            Map.of("resourcePolicyRef", "public-data"), Map.of("mode", "forbidden"));
        dispatcher.replaceSnapshot(List.of(new EndpointRoute(OWNER, "test.notes.create.v1", "POST", PATH, anonymous,
            handler, TestEndpointSchemas.any())), TenantGrantTable.empty());
        return dispatcher;
    }

    /** Waits until {@link #PAST_IT} after {@code started}, a {@link System#nanoTime()} value taken in the work. */
    private static void pauseUntil(long started) {
        long left;
        while ((left = PAST_IT.toNanos() - (System.nanoTime() - started)) > 0) {
            // An endpoint's thread is interrupted at its deadline; this work takes no notice.
            LockSupport.parkNanos(left);
        }
    }

    private static String chain(Throwable failure) {
        StringBuilder text = new StringBuilder();
        for (Throwable cause = failure; cause != null && cause.getCause() != cause; cause = cause.getCause()) {
            text.append(" <- ").append(cause.getClass().getName()).append(": ").append(cause.getMessage());
        }
        return text.toString();
    }
}
