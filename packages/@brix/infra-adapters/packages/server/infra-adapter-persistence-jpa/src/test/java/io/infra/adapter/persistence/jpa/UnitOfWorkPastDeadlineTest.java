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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.sql.Connection;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;

import com.zaxxer.hikari.HikariDataSource;
import org.hibernate.cfg.AvailableSettings;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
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
import io.infra.adapter.persistence.jpa.fixture.OwnedNote;
import io.infra.adapter.persistence.jpa.fixture.OwnedNoteRepository;
import io.runtime.orchestrator.endpoint.DefaultPluginEndpointDispatcher;
import io.runtime.orchestrator.endpoint.EndpointAccessPolicy;
import io.runtime.orchestrator.endpoint.EndpointContract;
import io.runtime.orchestrator.endpoint.EndpointRoute;
import io.runtime.orchestrator.persistence.OwnerPersistenceProvider;
import io.runtime.orchestrator.persistence.OwnerUnitOfWorkEndpointBoundary;
import io.runtime.sdk.capability.PersistenceCapability;
import io.runtime.sdk.capability.PersistenceCapabilityException;
import io.runtime.sdk.capability.PersistenceCapabilityException.Code;
import io.runtime.sdk.error.ErrorCategory;
import io.runtime.sdk.plugin.TypedEndpointHandler;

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
 * endpoint answers 500; only JPQL queries and statements the database cancels said {@code persistence.timeout}, 504.
 * A unit of work that holds no connection yet appears only where no connection is asked for: asking for one after the
 * deadline still reads as the database out of reach, which the second point of queue item 41 changes.</p>
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class UnitOfWorkPastDeadlineTest {

    private static final String OWNER = "owner-a";
    private static final Duration DEADLINE = Duration.ofMillis(800);
    private static final Duration PAST_IT = Duration.ofMillis(1300);
    private static final String PATH = "/api/test/notes";

    private HikariDataSource pool;
    private ConnectionAcquisition acquisition;
    private EntityManagerFactory entityManagerFactory;
    private OwnerPersistenceValidator validator;
    private JpaOwnerPersistence persistence;
    private OwnerUnitOfWork unitOfWork;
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
        EntityManager shared = SharedEntityManagerCreator.createSharedEntityManager(entityManagerFactory);
        PersistenceFailureTranslator translator = new PersistenceFailureTranslator(new HibernateJpaDialect());
        unitOfWork = new OwnerUnitOfWork(OWNER, entityManagerFactory, shared, transactionManager,
            JpaTestEnvironment.TRANSACTION_TIMEOUT, translator, OwnerTenantTables.none(OWNER));
        validator = OwnerPersistenceValidator.create(OWNER, Set.of(OwnedNote.class, ForeignNote.class),
            entityManagerFactory, pool, true, JpaTestEnvironment.GLOBAL_TABLES, Set.of());
        persistence = new JpaOwnerPersistence(OWNER, type -> OWNER, shared, validator, unitOfWork, translator);
        notes = persistence.repository(OwnedNoteRepository.class);
        unitOfWork.required(() -> notes.save(new OwnedNote(1L, "n-1", "committed")));
        unitOfWork.required(() -> notes.save(new OwnedNote(2L, "n-2", "committed")));
    }

    @AfterAll
    void close() {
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
        assertTimeout(failure(() -> unitOfWork.requiredWithin(DEADLINE, () -> {
            pauseUntil(System.nanoTime());
            return notes.findByCode("n-2");
        })));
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
    void anEndpointWhoseHandlerWritesPastItsDeadlineFailsWithATimeout() {
        // The runtime answers a DEADLINE_EXCEEDED failure 504 (EndpointFailures); it answered this one 500 before.
        DefaultPluginEndpointDispatcher dispatcher = dispatcher(invocation -> {
            long started = System.nanoTime();
            notes.findByCode("n-1");
            pauseUntil(started);
            notes.saveAndFlush(new OwnedNote(4L, "n-4", "late"));
            return CompletableFuture.completedFuture(Map.of("id", 4));
        });

        PersistenceCapabilityException late = assertThrows(PersistenceCapabilityException.class,
            () -> dispatcher.invoke("POST", PATH, Map.of(), Map.of(), Map.of()));

        assertTimeout(late);
        assertEquals(Optional.empty(), unitOfWork.readOnly(() -> notes.findById(4L)));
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

    private static PersistenceCapabilityException failure(Supplier<Object> work) {
        return assertThrows(PersistenceCapabilityException.class, work::get);
    }

    private static void assertTimeout(PersistenceCapabilityException failure) {
        assertEquals(Code.TIMEOUT, failure.code(), () -> "failed with " + failure.code() + ": " + chain(failure));
        assertEquals(ErrorCategory.DEADLINE_EXCEEDED, failure.code().category());
        assertEquals(Map.of("owner", OWNER), failure.safeParameters());
    }

    private String textOf(String code) {
        return unitOfWork.readOnly(() -> notes.findByCode(code).orElseThrow().getText());
    }

    private DefaultPluginEndpointDispatcher dispatcher(TypedEndpointHandler<JsonNode, Map<String, Integer>> handler) {
        OwnerPersistenceProvider host = new OwnerPersistenceProvider() {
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
        DefaultPluginEndpointDispatcher dispatcher = new DefaultPluginEndpointDispatcher(DEADLINE,
            new OwnerUnitOfWorkEndpointBoundary(host), JsonMapper.builder().build());
        EndpointAccessPolicy anonymous = EndpointAccessPolicy.fromDeclaration(
            Map.of("mode", "anonymous"), Map.of("policyRef", "test-public"), Map.of("mode", "forbidden"));
        dispatcher.replaceSnapshot(List.of(new EndpointRoute(OWNER, "test.notes.create.v1", "POST", PATH, anonymous,
            handler, EndpointContract.none())));
        return dispatcher;
    }

    /** Waits until {@link #PAST_IT} after {@code started}, a {@link System#nanoTime()} value taken in the work. */
    private static void pauseUntil(long started) {
        long left = PAST_IT.toNanos() - (System.nanoTime() - started);
        if (left <= 0) {
            return;
        }
        try {
            TimeUnit.NANOSECONDS.sleep(left);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(interrupted);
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
