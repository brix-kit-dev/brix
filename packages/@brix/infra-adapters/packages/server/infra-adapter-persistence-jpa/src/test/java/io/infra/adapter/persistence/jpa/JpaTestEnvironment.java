/*
 * Copyright 2026 Brix Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.persistence.jpa;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import javax.sql.DataSource;

import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;

import org.h2.jdbcx.JdbcDataSource;
import org.hibernate.cfg.AvailableSettings;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.orm.jpa.persistenceunit.PersistenceManagedTypes;
import org.springframework.orm.jpa.vendor.HibernateJpaDialect;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.transaction.support.TransactionTemplate;

import io.infra.adapter.persistence.jpa.fixture.ForeignNote;
import io.infra.adapter.persistence.jpa.fixture.OwnedNote;
import io.runtime.orchestrator.persistence.TenantIsolationRegister;

/**
 * A shared JPA persistence unit on an in-memory database, set up the way the host sets it up.
 */
final class JpaTestEnvironment implements AutoCloseable {

    static final Duration TRANSACTION_TIMEOUT = Duration.ofSeconds(5);

    /** Fixture tables without tenant_id; production only accepts the global tables of multi-tenant §6.1. */
    static final Set<String> GLOBAL_TABLES = Stream.concat(
            TenantIsolationRegister.GLOBAL_TABLES.stream(),
            Stream.of("owned_note", "foreign_note", "linked_note", "pinned_note", "generated_note", "formula_note"))
        .collect(Collectors.toUnmodifiableSet());

    final DataSource dataSource;
    final EntityManagerFactory entityManagerFactory;
    final JpaTransactionManager transactionManager;
    final EntityManager sharedEntityManager;
    final PersistenceFailureTranslator failureTranslator;

    JpaTestEnvironment() {
        JdbcDataSource h2 = new JdbcDataSource();
        h2.setURL("jdbc:h2:mem:owner-" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
        this.dataSource = h2;
        LocalContainerEntityManagerFactoryBean factory = new LocalContainerEntityManagerFactoryBean();
        factory.setDataSource(dataSource);
        factory.setManagedTypes(PersistenceManagedTypes.of(
            List.of(OwnedNote.class.getName(), ForeignNote.class.getName()),
            List.of()));
        factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
        factory.setJpaPropertyMap(Map.of(AvailableSettings.HBM2DDL_AUTO, "create-drop"));
        factory.afterPropertiesSet();
        this.entityManagerFactory = factory.getObject();
        this.transactionManager = new JpaTransactionManager(entityManagerFactory);
        this.sharedEntityManager = SharedEntityManagerCreator.createSharedEntityManager(entityManagerFactory);
        this.failureTranslator = new PersistenceFailureTranslator(new HibernateJpaDialect());
    }

    /** The unit of work of an owner that maps no table. */
    OwnerUnitOfWork unitOfWork(String ownerId) {
        return unitOfWork(ownerId, OwnerTenantTables.none(ownerId));
    }

    private OwnerUnitOfWork unitOfWork(String ownerId, OwnerTenantTables tables) {
        return new OwnerUnitOfWork(
            ownerId,
            entityManagerFactory,
            sharedEntityManager,
            transactionManager,
            TRANSACTION_TIMEOUT,
            failureTranslator,
            tables);
    }

    JpaOwnerPersistence persistence(String ownerId, Set<Class<?>> ownerTypes) {
        OwnerPersistenceValidator validator = OwnerPersistenceValidator.create(
            ownerId, ownerTypes, entityManagerFactory, dataSource, true, GLOBAL_TABLES, Set.of());
        return new JpaOwnerPersistence(
            ownerId,
            type -> ownerId,
            sharedEntityManager,
            validator,
            unitOfWork(ownerId, validator.tenantTables()),
            failureTranslator);
    }

    long count(Class<?> entity) {
        // This environment has no statement verifier: it would refuse a statement outside a unit of work.
        return new TransactionTemplate(transactionManager).execute(status -> sharedEntityManager
            .createQuery("select count(e) from " + entity.getSimpleName() + " e", Long.class)
            .getSingleResult());
    }

    @Override
    public void close() {
        entityManagerFactory.close();
    }
}
