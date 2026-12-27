package io.infra.adapter.persistence.jpa.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import jakarta.persistence.EntityManagerFactory;

import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import io.infra.adapter.persistence.jpa.config.tenant.TenantRecord;
import io.infra.adapter.persistence.jpa.config.tenant.TenantRecordRepository;
import io.runtime.orchestrator.persistence.TenantScope;
import io.runtime.orchestrator.persistence.TenantScopes;
import io.runtime.sdk.capability.PersistenceCapability;

/**
 * Two units of work that change the same rows wait for each other instead of deadlocking, whatever the order each read
 * the rows in, because a flush writes them in the order of their ids (standard-link plan item 10 of 22). On H2 by
 * default, on PostgreSQL when {@code BRIX_P0_POSTGRES_URL}, {@code BRIX_P0_POSTGRES_USER} and
 * {@code BRIX_P0_POSTGRES_PASSWORD} point at a throwaway database.
 */
class FlushOrderAutoConfigurationTest {

    private static final TenantScope TENANT = TenantScope.tenant(7L);
    private static final String POSTGRES = System.getenv("BRIX_P0_POSTGRES_URL");

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(
            DataSourceAutoConfiguration.class,
            TenantStatementVerifierAutoConfiguration.class,
            HibernateJpaAutoConfiguration.class,
            JpaPersistenceAutoConfiguration.class))
        .withUserConfiguration(JpaPersistenceAutoConfigurationTest.OwnerModuleConfiguration.class)
        .withPropertyValues(POSTGRES == null || POSTGRES.isBlank()
            ? new String[] {"spring.datasource.url=jdbc:h2:mem:flush-" + UUID.randomUUID()
                + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000"}
            : new String[] {"spring.datasource.url=" + POSTGRES,
                "spring.datasource.username=" + System.getenv("BRIX_P0_POSTGRES_USER"),
                "spring.datasource.password=" + System.getenv("BRIX_P0_POSTGRES_PASSWORD")})
        .withPropertyValues("spring.jpa.hibernate.ddl-auto=create-drop");

    @Test
    void aFlushWritesTheChangedRowsInTheOrderOfTheirIds() {
        runner.run(context -> {
            assertNull(context.getStartupFailure());
            PersistenceCapability persistence = context.getBean(
                JpaPersistenceAutoConfigurationTest.OwnerModuleConfiguration.InjectedPersistence.class).persistence();
            TenantRecordRepository records = persistence.repository(TenantRecordRepository.class);
            required(persistence, () -> records.saveAll(List.of(record(1L, "new"), record(2L, "new"))));
            CountDownLatch firstRowLocked = new CountDownLatch(1);
            CountDownLatch bothChanged = new CountDownLatch(1);
            ExecutorService threads = Executors.newFixedThreadPool(2);
            try {
                Future<?> one = threads.submit(() -> required(persistence, () -> {
                    records.saveAndFlush(record(1L, "one"));
                    firstRowLocked.countDown();
                    assertTrue(bothChanged.await(20, TimeUnit.SECONDS));
                    Thread.sleep(500); // the other unit of work flushes: it waits for the first row
                    return records.saveAndFlush(record(2L, "one"));
                }));
                assertTrue(firstRowLocked.await(20, TimeUnit.SECONDS));
                Future<?> other = threads.submit(() -> required(persistence, () -> {
                    records.save(record(2L, "other"));
                    records.save(record(1L, "other"));
                    bothChanged.countDown();
                    return null;
                }));

                one.get(30, TimeUnit.SECONDS);
                other.get(30, TimeUnit.SECONDS);
            } finally {
                threads.shutdownNow();
            }
            assertEquals(List.of("other", "other"), required(persistence,
                () -> records.findAll().stream().map(TenantRecord::getLabel).toList()));
            // On a slow machine the two may miss each other.
            assertTrue(ordersUpdates(context.getBean(EntityManagerFactory.class)));
        });
    }

    @Test
    void aHostsOwnSettingStays() {
        runner.withPropertyValues("spring.jpa.properties.hibernate.order_updates=false").run(context -> {
            assertNull(context.getStartupFailure());
            assertFalse(ordersUpdates(context.getBean(EntityManagerFactory.class)));
        });
    }

    private static boolean ordersUpdates(EntityManagerFactory factory) {
        return factory.unwrap(SessionFactoryImplementor.class).getSessionFactoryOptions().isOrderUpdatesEnabled();
    }

    private static <T> T required(PersistenceCapability persistence, java.util.concurrent.Callable<T> work) {
        return TenantScopes.within(TENANT, () -> persistence.unitOfWork().required(() -> {
            try {
                return work.call();
            } catch (RuntimeException failure) {
                throw failure;
            } catch (Exception failure) {
                throw new IllegalStateException(failure);
            }
        }));
    }

    private static TenantRecord record(Long id, String label) {
        return new TenantRecord(id, 7L, label);
    }
}
