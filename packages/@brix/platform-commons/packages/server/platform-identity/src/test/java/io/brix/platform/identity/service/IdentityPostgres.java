/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 */
package io.brix.platform.identity.service;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.flywaydb.core.Flyway;
import org.springframework.test.context.DynamicPropertyRegistry;

/**
 * The identity owner's tables, made by its own migrations in a schema that is dropped at the end, on the throwaway
 * PostgreSQL that {@code BRIX_P0_POSTGRES_URL}, {@code BRIX_P0_POSTGRES_USER} and {@code BRIX_P0_POSTGRES_PASSWORD}
 * name, as they do in CI. For what is PostgreSQL's own: row locks, and what a read finds after it has waited for one.
 */
final class IdentityPostgres {

    /** How long a test waits for anything here before it fails. */
    static final int LIMIT_SECONDS = 20;

    private final String schema = "identity_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);

    void migrate() {
        migrate("latest");
    }

    /** Runs the migrations up to this version. */
    void migrate(String target) {
        Flyway.configure()
            .dataSource(url(), user(), password())
            .schemas(schema)
            .locations("classpath:db/migration/platform-identity")
            .table("flyway_schema_history_platform_identity")
            .target(target)
            .load()
            .migrate();
    }

    void drop() throws SQLException {
        try (Connection connection = connect(); Statement statement = connection.createStatement()) {
            statement.execute("SET lock_timeout = '" + LIMIT_SECONDS + "s'");
            statement.execute("DROP SCHEMA " + schema + " CASCADE");
        }
    }

    void nameTo(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", this::url);
        registry.add("spring.datasource.username", IdentityPostgres::user);
        registry.add("spring.datasource.password", IdentityPostgres::password);
    }

    Connection connect() throws SQLException {
        return DriverManager.getConnection(url(), user(), password());
    }

    void execute(String sql) throws SQLException {
        try (Connection connection = connect(); Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    String query(String sql) throws SQLException {
        try (Connection connection = connect(); Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery(sql)) {
            rows.next();
            return rows.getString(1);
        }
    }

    /**
     * What these calls answer, in the order in which they arrived. The meeting is arranged, not hoped for: the identity's
     * row is held until each call waits for a lock, for that row or for one that a call before it holds.
     */
    <T> List<T> together(long identity, List<Callable<T>> calls) throws Exception {
        return meeting("SELECT id FROM sys_identity WHERE id = " + identity + " FOR UPDATE", calls);
    }

    /**
     * What the call answers when somebody else's change of the same identity is under way, which commits before it. The
     * rest of what they do runs once the call waits for them.
     */
    <T> T whileItChanges(long identity, String change, Callable<T> call, String... rest) throws Exception {
        return meeting("UPDATE sys_identity SET " + change + " WHERE id = " + identity, List.of(call), rest).get(0);
    }

    /** The same for a change of the identity's platform grant. */
    <T> T whileItsGrantChanges(long identity, String change, Callable<T> call) throws Exception {
        return meeting("UPDATE sys_platform_admin SET " + change + " WHERE identity_id = " + identity, List.of(call))
            .get(0);
    }

    /** What these calls answer when all of them have come as far as the state of the bootstrap. */
    <T> List<T> atTheBootstrap(List<Callable<T>> calls) throws Exception {
        return meeting("SELECT id FROM sys_bootstrap_state FOR UPDATE", calls);
    }

    private <T> List<T> meeting(String first, List<Callable<T>> calls, String... rest) throws Exception {
        ExecutorService callers = Executors.newFixedThreadPool(calls.size());
        List<Future<T>> answers = new ArrayList<>();
        try (Connection held = connect(); Statement statement = held.createStatement()) {
            held.setAutoCommit(false);
            statement.execute(first);
            for (Callable<T> call : calls) {
                answers.add(callers.submit(call));
                awaitSessionsWaitingForALock(answers.size());
            }
            for (String next : rest) {
                statement.execute(next);
            }
            held.commit();
        } finally {
            callers.shutdown();
            assertTrue(callers.awaitTermination(2 * LIMIT_SECONDS, TimeUnit.SECONDS), "a call never ended");
        }
        List<T> given = new ArrayList<>();
        for (Future<T> answer : answers) {
            given.add(answer.get());
        }
        return given;
    }

    /** Returns once PostgreSQL shows this many sessions of this test waiting for a lock; other tests may run beside it. */
    void awaitSessionsWaitingForALock(int sessions) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(LIMIT_SECONDS / 2);
        int waiting = -1;
        // A connection of its own without a transaction: each statement then sees the sessions as they are now.
        try (Connection watcher = connect(); Statement statement = watcher.createStatement()) {
            while (System.nanoTime() < end) {
                try (ResultSet rows = statement.executeQuery("SELECT count(*) FROM pg_stat_activity"
                        + " WHERE application_name = current_setting('application_name')"
                        + " AND datname = current_database() AND wait_event_type = 'Lock'")) {
                    rows.next();
                    waiting = rows.getInt(1);
                }
                if (waiting == sessions) {
                    return;
                }
                Thread.sleep(10);
            }
        }
        fail(sessions + " sessions should wait for a lock, " + waiting + " do");
    }

    private String url() {
        String url = System.getenv("BRIX_P0_POSTGRES_URL");
        return url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema + "&ApplicationName=" + schema;
    }

    private static String user() {
        return System.getenv("BRIX_P0_POSTGRES_USER");
    }

    private static String password() {
        return System.getenv("BRIX_P0_POSTGRES_PASSWORD");
    }
}
