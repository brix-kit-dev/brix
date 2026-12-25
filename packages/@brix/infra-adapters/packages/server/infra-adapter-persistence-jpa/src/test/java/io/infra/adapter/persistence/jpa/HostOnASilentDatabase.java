/*
 * Copyright 2026 Brix Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.persistence.jpa;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;

import com.zaxxer.hikari.HikariDataSource;
import org.hibernate.cfg.AvailableSettings;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.orm.jpa.persistenceunit.PersistenceManagedTypes;
import org.springframework.orm.jpa.vendor.HibernateJpaDialect;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;

import io.infra.adapter.database.config.SilentDatabase;
import io.infra.adapter.persistence.jpa.fixture.OwnedNote;
import io.runtime.orchestrator.persistence.OwnerPersistenceProvider;
import io.runtime.sdk.capability.PersistenceCapability;

/**
 * Owners' units of work on one pool of the host's size, as a host has them, before a real PostgreSQL that can stop
 * answering. It needs {@code BRIX_P0_POSTGRES_URL}, {@code _USER} and {@code _PASSWORD}.
 */
final class HostOnASilentDatabase implements AutoCloseable {

    private static final int POOL_SIZE = 20;
    /** The connections that the pool keeps open after a quiet hour. */
    static final int IDLE = 5;
    /** What the pool leaves for new work: it keeps three connections for work that has begun. */
    static final int NEW_WORK = 17;

    private final SilentDatabase database = new SilentDatabase(System.getenv("BRIX_P0_POSTGRES_URL"));
    private final HikariDataSource pool = new HikariDataSource();
    private final ConnectionAcquisition acquisition = new ConnectionAcquisition();
    private final EntityManagerFactory entityManagerFactory;
    private final OwnerPersistenceValidator validator;
    private final OwnerPersistenceProvider owners;
    private final JdbcTemplate jdbc;

    /**
     * Opens the pool.
     *
     * @param owners the ids of the owners that have units of work
     */
    HostOnASilentDatabase(String... owners) throws IOException {
        pool.setJdbcUrl(database.url("socketTimeout=60", "cancelSignalTimeout=2"));
        pool.setUsername(System.getenv("BRIX_P0_POSTGRES_USER"));
        pool.setPassword(System.getenv("BRIX_P0_POSTGRES_PASSWORD"));
        pool.setMaximumPoolSize(POOL_SIZE);
        // All are open from the start. A pool that opens them on demand may open one too few for a crowd that asks at the
        // same moment, and one of them then waits until another one's goes back.
        pool.setMinimumIdle(POOL_SIZE);
        pool.setValidationTimeout(1000);
        LocalContainerEntityManagerFactoryBean factory = new LocalContainerEntityManagerFactoryBean();
        factory.setDataSource(pool);
        factory.setManagedTypes(PersistenceManagedTypes.of(List.of(OwnedNote.class.getName()), List.of()));
        factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
        factory.setJpaPropertyMap(Map.of(
            AvailableSettings.HBM2DDL_AUTO, "create-drop",
            AvailableSettings.JAKARTA_NON_JTA_DATASOURCE, acquisition.lazy(pool)));
        factory.afterPropertiesSet();
        entityManagerFactory = factory.getObject();
        jdbc = new JdbcTemplate(pool);
        validator = OwnerPersistenceValidator.create(owners[0], Set.of(OwnedNote.class), entityManagerFactory, pool,
            JpaTestEnvironment.GLOBAL_TABLES, Map.of());
        this.owners = provider(owners);
        acquisition.keep(new ConnectionReserve(POOL_SIZE, Duration.ofSeconds(30), 1));
    }

    /** What stands between the pool and the database. */
    SilentDatabase database() {
        return database;
    }

    HikariDataSource pool() {
        return pool;
    }

    OwnerPersistenceProvider owners() {
        return owners;
    }

    /** Joins the unit of work the thread is in, and takes a connection of its own outside any. */
    JdbcTemplate jdbc() {
        return jdbc;
    }

    /** Has the pool go back to the connections it keeps open after a quiet hour. */
    void afterAQuietHour() {
        pool.getHikariConfigMXBean().setMinimumIdle(IDLE);
        pool.getHikariPoolMXBean().softEvictConnections();
    }

    /**
     * Makes the database fall silent when the pool has gone back to its idle connections ({@link #afterAQuietHour}). A
     * connection that is just being opened then would keep the pool from opening another one until its read limit of a
     * minute has passed.
     */
    void fallSilentWhenIdle() throws InterruptedException {
        awaitPool(() -> pool.getHikariPoolMXBean().getIdleConnections() >= IDLE);
        database.fallSilent();
    }

    void awaitPool(BooleanSupplier until) throws InterruptedException {
        long end = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (!until.getAsBoolean()) {
            assertTrue(end - System.nanoTime() > 0, "the pool did not get there");
            Thread.sleep(20);
        }
    }

    private OwnerPersistenceProvider provider(String... ids) {
        EntityManager shared = SharedEntityManagerCreator.createSharedEntityManager(entityManagerFactory);
        JpaTransactionManager transactions = new JpaTransactionManager(entityManagerFactory);
        PersistenceFailureTranslator translator = new PersistenceFailureTranslator(new HibernateJpaDialect());
        Map<String, OwnerUnitOfWork> units = new ConcurrentHashMap<>();
        for (String id : ids) {
            units.put(id, new OwnerUnitOfWork(id, entityManagerFactory, shared, transactions, Duration.ofSeconds(30),
                translator, validator.tenantTables()));
        }
        return new OwnerPersistenceProvider() {
            @Override
            public Optional<PersistenceCapability> forOwner(String owner) {
                return units.containsKey(owner) ? Optional.of(new JpaOwnerPersistence(owner, type -> owner, shared,
                    validator, units.get(owner), translator)) : Optional.empty();
            }

            @Override
            public <T> T readOnly(String owner, Duration timeout, Supplier<T> work) {
                return units.get(owner).readOnlyWithin(timeout, work);
            }

            @Override
            public <T> T readWrite(String owner, Duration timeout, Supplier<T> work) {
                return units.get(owner).requiredWithin(timeout, work);
            }
        };
    }

    /** Closes the pool before its way to the database: a connection that goes says goodbye. */
    @Override
    public void close() throws IOException {
        validator.close();
        entityManagerFactory.close();
        acquisition.close();
        pool.close();
        database.close();
    }
}
