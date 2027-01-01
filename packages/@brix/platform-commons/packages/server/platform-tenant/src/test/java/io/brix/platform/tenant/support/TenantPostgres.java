/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 */
package io.brix.platform.tenant.support;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;

import org.flywaydb.core.Flyway;
import org.springframework.test.context.DynamicPropertyRegistry;

/**
 * The tenant owner's tables, made by its own migrations in a schema that is dropped at the end, on the throwaway
 * PostgreSQL that {@code BRIX_P0_POSTGRES_URL}, {@code BRIX_P0_POSTGRES_USER} and {@code BRIX_P0_POSTGRES_PASSWORD}
 * name, as they do in CI. For what is PostgreSQL's own: the constraints and triggers of the migrations, and row locks.
 */
public final class TenantPostgres {

    private final String schema = "tenant_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);

    public void migrate() {
        migrate("latest");
    }

    /** Runs the migrations up to this version. */
    public void migrate(String target) {
        Flyway.configure()
            .dataSource(url(), user(), password())
            .schemas(schema)
            .locations("classpath:db/migration/platform-tenant")
            .table("flyway_schema_history_platform_tenant")
            .target(target)
            .load()
            .migrate();
    }

    public void drop() throws SQLException {
        execute("SET lock_timeout = '20s'; DROP SCHEMA " + schema + " CASCADE");
    }

    /** Drops the schema when the run of all tests ends, for one that several test classes share. */
    void dropAtTheEnd() {
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try {
                drop();
            } catch (SQLException stillThere) {
                System.err.println("The schema " + schema + " is left: " + stillThere.getMessage());
            }
        }));
    }

    public void nameTo(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", this::url);
        registry.add("spring.datasource.username", TenantPostgres::user);
        registry.add("spring.datasource.password", TenantPostgres::password);
    }

    public Connection connect() throws SQLException {
        return DriverManager.getConnection(url(), user(), password());
    }

    public void execute(String sql) throws SQLException {
        try (Connection connection = connect(); Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    public String query(String sql) throws SQLException {
        try (Connection connection = connect(); Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery(sql)) {
            rows.next();
            return rows.getString(1);
        }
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
