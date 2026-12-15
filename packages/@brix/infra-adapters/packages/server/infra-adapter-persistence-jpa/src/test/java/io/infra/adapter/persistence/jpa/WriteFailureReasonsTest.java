/*
 * Copyright 2026 Brix Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.persistence.jpa;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.sql.SQLException;
import java.sql.SQLRecoverableException;
import java.sql.SQLTransientConnectionException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.orm.jpa.vendor.HibernateJpaDialect;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.TransactionTimedOutException;

import io.runtime.sdk.capability.PersistenceCapabilityException;

/**
 * Standard-link plan queue item 38, D229: the policy audit and the command outbox say why a write of theirs failed, so
 * an endpoint can answer a database out of reach 503 and a write out of time 504, and the rest 500. Since queue item
 * 42, D273, {@link PersistenceFailureTranslator} tells, so that they and a repository never disagree.
 */
class WriteFailureReasonsTest {

    @Test
    void aFailedWriteSaysWhyFromTheFirstCauseThatTells() {
        Map<RuntimeException, String> expected = new LinkedHashMap<>();
        expected.put(new CannotGetJdbcConnectionException("no connection", new SQLException("refused", "08001")),
            WriteFailureReasons.UNAVAILABLE);
        expected.put(connectionLost(), WriteFailureReasons.UNAVAILABLE);
        expected.put(new CannotCreateTransactionException("no transaction"), WriteFailureReasons.UNAVAILABLE);
        expected.put(new QueryTimeoutException("statement timeout"), WriteFailureReasons.TIMEOUT);
        expected.put(new TransactionTimedOutException("transaction timeout"), WriteFailureReasons.TIMEOUT);
        expected.put(new DataIntegrityViolationException("check"), WriteFailureReasons.INTEGRITY);
        expected.put(new DuplicateKeyException("unique"), WriteFailureReasons.INTEGRITY);
        expected.put(new BadSqlGrammarException("insert", "INSERT", new SQLException("no table", "42P01")),
            WriteFailureReasons.FAILURE);
        expected.put(new IllegalStateException("anything else"), WriteFailureReasons.FAILURE);
        expected.put(new IllegalStateException("wrapped", new QueryTimeoutException("statement timeout")),
            WriteFailureReasons.TIMEOUT);
        expected.put(new IllegalStateException("wrapped twice", new RuntimeException(connectionLost())),
            WriteFailureReasons.UNAVAILABLE);

        assertReasons(expected);
        assertEquals("unavailable", WriteFailureReasons.UNAVAILABLE, "the endpoint answers this token 503");
        assertEquals("timeout", WriteFailureReasons.TIMEOUT, "the endpoint answers this token 504");
    }

    @Test
    void everyShapeOfADatabaseOutOfReachIsUnavailable() {
        Map<RuntimeException, String> expected = new LinkedHashMap<>();
        // What the first statement of a unit of work gets from a pool that has no connection to give, with the SQL
        // state of the database's refusal or with none: "failure", answered 500, before queue item 42.
        expected.put(new TransientDataAccessResourceException("insert",
            new SQLTransientConnectionException("no pooled connection became free before the deadline", "08001")),
            WriteFailureReasons.UNAVAILABLE);
        expected.put(new TransientDataAccessResourceException("insert",
            new SQLTransientConnectionException("Connection is not available, request timed out after 30000ms")),
            WriteFailureReasons.UNAVAILABLE);
        expected.put(new RecoverableDataAccessException("insert", new SQLRecoverableException("closed connection")),
            WriteFailureReasons.UNAVAILABLE);
        // The server goes away in the middle of the statement; Spring does not know every such SQL state.
        expected.put(new UncategorizedSQLException("insert", "INSERT", new SQLException("shutting down", "57P01")),
            WriteFailureReasons.UNAVAILABLE);
        // The rollback fails on the broken connection too, and its own error names no SQL state.
        TransactionSystemException rollback = new TransactionSystemException("Could not roll back",
            new SQLException("Connection is closed"));
        rollback.initApplicationException(connectionLost());
        expected.put(rollback, WriteFailureReasons.UNAVAILABLE);

        assertReasons(expected);
    }

    @Test
    void whatIsNeitherADatabaseOutOfReachNorOutOfTimeStaysADefect() {
        Map<RuntimeException, String> expected = new LinkedHashMap<>();
        // Another store fails with the same Spring type, without JDBC (plan D90).
        expected.put(new DataAccessResourceFailureException("the cache is gone"), WriteFailureReasons.FAILURE);
        // A lock somebody else held: neither write waits for a row's, so the table itself was locked.
        expected.put(new UncategorizedSQLException("insert", "INSERT", new SQLException("lock timeout", "55P03")),
            WriteFailureReasons.FAILURE);
        TransactionSystemException rollback = new TransactionSystemException("Could not roll back",
            new SQLException("Connection is closed"));
        rollback.initApplicationException(new IllegalStateException("a defect"));
        expected.put(rollback, WriteFailureReasons.FAILURE);

        assertReasons(expected);
    }

    /** Asserts the reasons, and that a unit of work which met the same failure would get the same code for it. */
    private static void assertReasons(Map<RuntimeException, String> expected) {
        PersistenceFailureTranslator translator = new PersistenceFailureTranslator(new HibernateJpaDialect());
        long inTime = System.nanoTime() + TimeUnit.HOURS.toNanos(1);
        expected.forEach((failure, reason) -> {
            assertEquals(reason, WriteFailureReasons.of(failure), failure.toString());
            if (translator.translateUnitOfWorkFailure("owner-a", failure, inTime)
                    instanceof PersistenceCapabilityException met) {
                assertEquals(met.code(), PersistenceFailureTranslator.codeOf(failure), failure.toString());
            }
        });
    }

    private static DataAccessResourceFailureException connectionLost() {
        return new DataAccessResourceFailureException("insert", new SQLException("An I/O error occurred", "08006"));
    }
}
