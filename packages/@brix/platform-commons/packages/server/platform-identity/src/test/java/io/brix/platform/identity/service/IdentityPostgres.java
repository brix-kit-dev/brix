/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 */
package io.brix.platform.identity.service;

import static org.junit.jupiter.api.Assertions.fail;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;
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
        Flyway.configure()
            .dataSource(url(), user(), password())
            .schemas(schema)
            .locations("classpath:db/migration/platform-identity")
            .table("flyway_schema_history_platform_identity")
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

    /** Returns once PostgreSQL shows this many sessions of the database waiting for a lock. */
    void awaitSessionsWaitingForALock(int sessions) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(LIMIT_SECONDS / 2);
        int waiting = -1;
        // A connection of its own without a transaction: each statement then sees the sessions as they are now.
        try (Connection watcher = connect(); Statement statement = watcher.createStatement()) {
            while (System.nanoTime() < end) {
                try (ResultSet rows = statement.executeQuery("SELECT count(*) FROM pg_stat_activity"
                        + " WHERE datname = current_database() AND wait_event_type = 'Lock'")) {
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
        return url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema;
    }

    private static String user() {
        return System.getenv("BRIX_P0_POSTGRES_USER");
    }

    private static String password() {
        return System.getenv("BRIX_P0_POSTGRES_PASSWORD");
    }
}
