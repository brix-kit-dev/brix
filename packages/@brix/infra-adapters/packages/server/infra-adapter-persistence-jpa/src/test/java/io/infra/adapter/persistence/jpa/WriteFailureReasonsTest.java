/*
 * Copyright 2026 Brix Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.persistence.jpa;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.TransactionTimedOutException;

/**
 * Standard-link plan queue item 38, D229: the policy audit and the command outbox say why a write of theirs failed, so
 * an endpoint can answer a database out of reach 503 and a write out of time 504, and the rest 500.
 */
class WriteFailureReasonsTest {

    @Test
    void aFailedWriteSaysWhyFromTheFirstCauseThatTells() {
        Map<RuntimeException, String> expected = new LinkedHashMap<>();
        expected.put(new CannotGetJdbcConnectionException("no connection", new SQLException("refused", "08001")),
            WriteFailureReasons.UNAVAILABLE);
        expected.put(new DataAccessResourceFailureException("connection lost"), WriteFailureReasons.UNAVAILABLE);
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
        expected.put(new IllegalStateException("wrapped twice",
            new RuntimeException(new DataAccessResourceFailureException("connection lost"))), WriteFailureReasons.UNAVAILABLE);

        expected.forEach((failure, reason) -> assertEquals(reason, WriteFailureReasons.of(failure), failure.toString()));
        assertEquals("unavailable", WriteFailureReasons.UNAVAILABLE, "the endpoint answers this token 503");
        assertEquals("timeout", WriteFailureReasons.TIMEOUT, "the endpoint answers this token 504");
    }
}
