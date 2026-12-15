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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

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

import io.infra.adapter.persistence.jpa.fixture.ForeignNote;
import io.infra.adapter.persistence.jpa.fixture.ForeignNoteRepository;
import io.infra.adapter.persistence.jpa.fixture.OwnedNote;
import io.infra.adapter.persistence.jpa.fixture.OwnedNoteRepository;

/**
 * More callers than the pool has connections, each of which needs a second one while it holds its first: all of them
 * are served, one after the other (query design §5.8 item 6; standard-link plan queue item 43, D275). Wired as the
 * host wires it: a Hikari pool, Hibernate on {@link ConnectionAcquisition}'s lazy data source, the transaction manager
 * on the pool. On H2 by default, on PostgreSQL when {@code BRIX_P0_POSTGRES_URL}, {@code BRIX_P0_POSTGRES_USER} and
 * {@code BRIX_P0_POSTGRES_PASSWORD} point at a throwaway database.
 *
 * <p>Before item 43 the callers that came first took every connection and then waited for each other's until their
 * deadlines: in a run of 12 s against a pool of 20, 30 callers got 147 answers and 3,484 refusals.</p>
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class NestedUnitsOfWorkTest {

    private static final String OWNER = "owner-a";
    private static final String OTHER_OWNER = "owner-b";
    private static final int POOL_SIZE = 6;
    /** One query inside a request, or a read through a contract: new work leaves three of the six connections. */
    private static final int QUERY_CHAIN = 1;
    private static final Duration DEADLINE = Duration.ofSeconds(4);

    private final ExecutorService threads = Executors.newCachedThreadPool();
    private HikariDataSource pool;
    private ConnectionAcquisition acquisition;
    private EntityManagerFactory entityManagerFactory;
    private OwnerPersistenceValidator validator;
    private OwnerPersistenceValidator otherValidator;
    private OwnerUnitOfWork unitOfWork;
    private OwnerUnitOfWork othersUnitOfWork;
    private OwnedNoteRepository notes;
    private ForeignNoteRepository othersNotes;

    @BeforeAll
    void open() {
        String url = System.getenv("BRIX_P0_POSTGRES_URL");
        pool = new HikariDataSource();
        if (url != null && !url.isBlank()) {
            pool.setJdbcUrl(url);
            pool.setUsername(System.getenv("BRIX_P0_POSTGRES_USER"));
            pool.setPassword(System.getenv("BRIX_P0_POSTGRES_PASSWORD"));
        } else {
            pool.setJdbcUrl("jdbc:h2:mem:nested-" + UUID.randomUUID()
                + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=30000");
        }
        pool.setMaximumPoolSize(POOL_SIZE);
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
        JpaTransactionManager transactions = new JpaTransactionManager(entityManagerFactory);
        EntityManager shared = SharedEntityManagerCreator.createSharedEntityManager(entityManagerFactory);
        PersistenceFailureTranslator translator = new PersistenceFailureTranslator(new HibernateJpaDialect());
        unitOfWork = new OwnerUnitOfWork(OWNER, entityManagerFactory, shared, transactions,
            JpaTestEnvironment.TRANSACTION_TIMEOUT, translator, OwnerTenantTables.none(OWNER));
        othersUnitOfWork = new OwnerUnitOfWork(OTHER_OWNER, entityManagerFactory, shared, transactions,
            JpaTestEnvironment.TRANSACTION_TIMEOUT, translator, OwnerTenantTables.none(OTHER_OWNER));
        validator = OwnerPersistenceValidator.create(OWNER, Set.of(OwnedNote.class), entityManagerFactory, pool, true,
            JpaTestEnvironment.GLOBAL_TABLES, Set.of());
        otherValidator = OwnerPersistenceValidator.create(OTHER_OWNER, Set.of(ForeignNote.class), entityManagerFactory,
            pool, true, JpaTestEnvironment.GLOBAL_TABLES, Set.of());
        notes = new JpaOwnerPersistence(OWNER, type -> OWNER, shared, validator, unitOfWork, translator)
            .repository(OwnedNoteRepository.class);
        othersNotes = new JpaOwnerPersistence(OTHER_OWNER, type -> OTHER_OWNER, shared, otherValidator,
            othersUnitOfWork, translator).repository(ForeignNoteRepository.class);
        unitOfWork.required(() -> notes.save(new OwnedNote(1L, "n-1", "committed")));
        othersUnitOfWork.required(() -> othersNotes.save(new ForeignNote(1L, "the other owner's")));
        acquisition.keep(new ConnectionReserve(POOL_SIZE, Duration.ofSeconds(30), QUERY_CHAIN));
    }

    @AfterAll
    void close() {
        threads.shutdownNow();
        otherValidator.close();
        validator.close();
        entityManagerFactory.close();
        acquisition.close();
        pool.close();
    }

    @Test
    void everyCallerGetsTheSecondConnectionItsQueryNeeds() throws Exception {
        // Holding its first connection, each caller waits until as many hold one as the pool has, or for 300 ms.
        CyclicBarrier allHoldOne = new CyclicBarrier(POOL_SIZE);
        List<Future<String>> answers = new ArrayList<>();
        for (int caller = 0; caller < 4 * POOL_SIZE; caller++) {
            answers.add(threads.submit(() -> unitOfWork.requiredWithin(DEADLINE, () -> {
                notes.findById(1L).orElseThrow();
                gatherOr(allHoldOne, Duration.ofMillis(300));
                return othersUnitOfWork.readOnlyWithin(DEADLINE, () -> othersNotes.findById(1L).orElseThrow().getLabel());
            })));
        }

        for (Future<String> answer : answers) {
            assertEquals("the other owner's", answer.get(30, TimeUnit.SECONDS));
        }
        assertEquals(0, acquisition.waiting());
        assertEquals(0, pool.getHikariPoolMXBean().getActiveConnections());
    }

    @Test
    void theHolderOfARowGetsTheConnectionItsQueryNeedsWhileOthersWaitForTheRow() throws Exception {
        // The row is the other owner's. Its holder is at work for that owner and then asks this one a question; the
        // others are at work for this owner and write the row through the other owner, on a second connection each.
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch othersWait = new CountDownLatch(1);
        Future<String> holder = threads.submit(() -> othersUnitOfWork.requiredWithin(DEADLINE, () -> {
            relabel("the holder's");
            locked.countDown();
            await(othersWait);
            return unitOfWork.readOnlyWithin(DEADLINE, () -> notes.findById(1L).orElseThrow().getText());
        }));
        assertTrue(locked.await(10, TimeUnit.SECONDS));
        List<Future<Object>> writers = new ArrayList<>();
        for (int caller = 0; caller < 2; caller++) {
            String label = "caller " + caller;
            writers.add(threads.submit((Callable<Object>) () -> unitOfWork.requiredWithin(DEADLINE, () -> {
                notes.findById(1L).orElseThrow();
                return othersUnitOfWork.requiredWithin(DEADLINE, () -> relabel(label));
            })));
        }
        // One waits for the row with two connections, the other with one for its second: the last two are kept for reads.
        awaitTrue(() -> acquisition.waiting() == 1 && pool.getHikariPoolMXBean().getActiveConnections() == 4);
        othersWait.countDown();

        assertEquals("committed", holder.get(30, TimeUnit.SECONDS));
        for (Future<Object> writer : writers) {
            writer.get(30, TimeUnit.SECONDS);
        }
        assertTrue(othersUnitOfWork.readOnly(() -> othersNotes.findById(1L).orElseThrow().getLabel())
            .startsWith("caller "));
        othersUnitOfWork.required(() -> relabel("the other owner's"));
    }

    /** Writes the other owner's row at once, so that it is locked until the unit of work ends. */
    private Object relabel(String label) {
        othersNotes.saveAndFlush(new ForeignNote(1L, label));
        return null;
    }

    private static void gatherOr(CyclicBarrier barrier, Duration wait) {
        try {
            barrier.await(wait.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException | BrokenBarrierException enough) {
            // Fewer hold one at a time: the rest have not been let on yet.
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(10, TimeUnit.SECONDS));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private static void awaitTrue(Callable<Boolean> condition) throws Exception {
        long end = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (!condition.call()) {
            assertTrue(System.nanoTime() < end, "not reached in 10 s");
            Thread.sleep(5);
        }
    }
}
