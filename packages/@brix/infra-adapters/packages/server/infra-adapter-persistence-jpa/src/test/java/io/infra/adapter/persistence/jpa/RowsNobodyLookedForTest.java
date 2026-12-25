/*
 * Copyright 2026 Brix Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.persistence.jpa;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;

import com.zaxxer.hikari.HikariDataSource;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.engine.spi.SessionImplementor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.orm.jpa.persistenceunit.PersistenceManagedTypes;
import org.springframework.orm.jpa.vendor.HibernateJpaDialect;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;

import io.infra.adapter.persistence.jpa.fixture.OwnedNote;
import io.infra.adapter.persistence.jpa.fixture.OwnedNoteRepository;
import io.runtime.sdk.capability.PersistenceCapabilityException;

/**
 * A repository says that a row is not there only when the database was asked (review of 2026-12-25, finding 10; waits
 * and connections design §3.6, point 52c). A connection that broke read as a missing row: Hibernate's lookup by id
 * swallows the failure of its statement when the transaction can only roll back, which on PostgreSQL the failure itself
 * makes of it. Of 600 commands to cancel an order, three were rejected for good because "there is no such order".
 *
 * <p>Wired as the host wires it, on H2 by default, on PostgreSQL when {@code BRIX_P0_POSTGRES_URL},
 * {@code BRIX_P0_POSTGRES_USER} and {@code BRIX_P0_POSTGRES_PASSWORD} point at a throwaway database.</p>
 */
class RowsNobodyLookedForTest {

    private static final String OWNER = "owner-a";
    private static final long THERE = 1L;
    private static final long NOT_THERE = 99L;

    private final String url = System.getenv("BRIX_P0_POSTGRES_URL");
    private final boolean postgres = url != null && !url.isBlank();

    private HikariDataSource pool;
    private ConnectionAcquisition acquisition;
    private EntityManagerFactory entityManagerFactory;
    private EntityManager shared;
    private OwnerPersistenceValidator validator;
    private OwnerUnitOfWork unitOfWork;
    private OwnedNoteRepository notes;

    @BeforeEach
    void open() {
        pool = new HikariDataSource();
        pool.setJdbcUrl(postgres ? url
            : "jdbc:h2:mem:not-looked-for-" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
        if (postgres) {
            pool.setUsername(System.getenv("BRIX_P0_POSTGRES_USER"));
            pool.setPassword(System.getenv("BRIX_P0_POSTGRES_PASSWORD"));
        }
        pool.setMaximumPoolSize(3);
        acquisition = new ConnectionAcquisition();
        LocalContainerEntityManagerFactoryBean factory = new LocalContainerEntityManagerFactoryBean();
        factory.setDataSource(pool);
        factory.setManagedTypes(PersistenceManagedTypes.of(List.of(OwnedNote.class.getName()), List.of()));
        factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
        factory.setJpaPropertyMap(Map.of(
            AvailableSettings.HBM2DDL_AUTO, "create-drop",
            AvailableSettings.JAKARTA_NON_JTA_DATASOURCE, acquisition.lazy(pool)));
        factory.afterPropertiesSet();
        entityManagerFactory = factory.getObject();
        shared = SharedEntityManagerCreator.createSharedEntityManager(entityManagerFactory);
        PersistenceFailureTranslator translator = new PersistenceFailureTranslator(new HibernateJpaDialect());
        validator = OwnerPersistenceValidator.create(OWNER, Set.of(OwnedNote.class), entityManagerFactory, pool,
            JpaTestEnvironment.GLOBAL_TABLES, Map.of());
        unitOfWork = new OwnerUnitOfWork(OWNER, entityManagerFactory, shared,
            new JpaTransactionManager(entityManagerFactory), JpaTestEnvironment.TRANSACTION_TIMEOUT, translator,
            validator.tenantTables());
        notes = new JpaOwnerPersistence(OWNER, type -> OWNER, shared, validator, unitOfWork, translator)
            .repository(OwnedNoteRepository.class);
        unitOfWork.required(() -> notes.save(new OwnedNote(THERE, "n-1", "committed")));
    }

    @AfterEach
    void close() {
        validator.close();
        entityManagerFactory.close();
        acquisition.close();
        pool.close();
    }

    @Test
    void aRowIsNotMissingBecauseTheConnectionBroke() {
        assumeTrue(postgres, "H2 has no way to end another session's connection");

        lookupsOf(THERE).forEach((name, lookup) -> {
            String answer = whatTheHandlerSees(this::endThisSession, lookup);
            assertEquals("persistence.unavailable", answer, name);
        });

        assertTrue(unitOfWork.readOnly(() -> notes.findById(THERE)).isPresent(), "the pool has a new connection");
    }

    @Test
    void nothingIsMissingInATransactionThatAFailureBroke() {
        Runnable aFailureTheHandlerCatches = () -> assertEquals("persistence.unique_constraint_violation",
            seen(() -> notes.saveAndFlush(new OwnedNote(2L, "n-1", "the code is taken"))));

        // On H2 the transaction goes on after the failure, and a query writes the row that was refused once more first.
        Set<String> failures = postgres ? Set.of("persistence.failure")
            : Set.of("persistence.failure", "persistence.unique_constraint_violation");
        lookupsOf(NOT_THERE).forEach((name, lookup) -> {
            String answer = whatTheHandlerSees(aFailureTheHandlerCatches, lookup);
            assertTrue(failures.contains(answer), name + ": " + answer);
        });
    }

    @Test
    void aUnitOfWorkThatCanOnlyRollBackAnswersWhatItFindsAndFailsOtherwise() {
        // As after an optimistic lock conflict that the handler caught: the database would still answer here, but the
        // unit of work cannot tell this from a lookup that failed.
        Runnable doomed = () -> shared.unwrap(SessionImplementor.class).accessTransaction().markRollbackOnly();

        lookupsOf(NOT_THERE).forEach((name, lookup) ->
            assertEquals("persistence.failure", whatTheHandlerSees(doomed, lookup), name));

        lookupsOf(THERE).forEach((name, lookup) -> {
            String answer = whatTheHandlerSees(doomed, lookup);
            // A list does not say which rows it lacks.
            assertEquals(name.equals("findAllById"), answer.equals("persistence.failure"), name + ": " + answer);
        });
    }

    @Test
    void aRowIsMissingWhenTheDatabaseSaysSo() {
        lookupsOf(NOT_THERE).forEach((name, lookup) ->
            assertTrue(Set.of("Optional.empty", "false", "[]").contains(seen(() -> unitOfWork.required(lookup))), name));
    }

    /** What a handler asks for a row with, by id and otherwise. */
    private Map<String, Supplier<?>> lookupsOf(long id) {
        Map<String, Supplier<?>> lookups = new LinkedHashMap<>();
        lookups.put("findById", () -> notes.findById(id));
        lookups.put("existsById", () -> notes.existsById(id));
        lookups.put("findAllById", () -> notes.findAllById(List.of(id)));
        lookups.put("findByCode", () -> notes.findByCode("n-" + id));
        return lookups;
    }

    /** What {@code lookup} tells a handler in a unit of work in which {@code before} happened. */
    private String whatTheHandlerSees(Runnable before, Supplier<?> lookup) {
        AtomicReference<String> answer = new AtomicReference<>();
        seen(() -> unitOfWork.required(() -> {
            before.run();
            answer.set(seen(lookup));
            return null;
        }));
        return answer.get();
    }

    /** The answer, or the code of the failure. */
    private static String seen(Supplier<?> call) {
        try {
            return String.valueOf(call.get());
        } catch (PersistenceCapabilityException failure) {
            return failure.code().wireCode();
        }
    }

    /** Ends the database session of the current unit of work, as a restart of the database or a failover does. */
    private void endThisSession() {
        Integer session = new JdbcTemplate(pool).queryForObject("SELECT pg_backend_pid()", Integer.class);
        try (Connection other = pool.getConnection();
                PreparedStatement end = other.prepareStatement("SELECT pg_terminate_backend(?, 10000)")) {
            end.setInt(1, session);
            try (ResultSet ended = end.executeQuery()) {
                assertTrue(ended.next() && ended.getBoolean(1), "the session ended");
            }
        } catch (SQLException failure) {
            throw new IllegalStateException(failure);
        }
    }
}
