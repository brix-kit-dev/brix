/*
 * Copyright 2026 Brix Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.database.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import javax.sql.DataSource;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * A host runs what the manifests on its class path declare, checks it and stops when it fails, whatever its settings
 * say (root BRX-RS-DATA-031; convergence list point 45s-1).
 */
class HostMigrationSettingsTest {

    private static final String CREATE_ORDERS = "CREATE TABLE orders_order (id BIGINT PRIMARY KEY);";

    @TempDir
    private Path classes;
    private DataSource database;

    @BeforeEach
    void aHostWithOnePlugin() throws Exception {
        database = new DriverManagerDataSource("jdbc:h2:mem:settings-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1",
            "sa", "");
        manifest("db/migration/app-orders");
        script("app-orders", CREATE_ORDERS);
    }

    private void manifest(String location) throws Exception {
        Path manifests = Files.createDirectories(classes.resolve("META-INF/brix"));
        Files.writeString(manifests.resolve("plugin-manifest.yaml"), """
            apiVersion: brix.io/v1
            kind: Plugin
            metadata:
              pluginId: app-orders
              name: app-orders
              version: 3.3.0
              vendor: Brix
              license: Apache-2.0
            runtime:
              compiledAgainst: 3.2.0
              supportedRange: ">=3.2.0 <4.0.0"
            modules:
              - groupId: io.brix
                artifactId: orders-server
                version: 3.3.0
                moduleKind: plugin-server
            endpoints: {provides: []}
            capabilities: {required: [], optional: []}
            queries: {provides: [], consumes: []}
            commands: {provides: [], consumes: []}
            events: {publishes: [], subscribes: []}
            tasks: {provides: []}
            data: {storageId: orders, migrationLocation: %s}
            """.formatted(location));
    }

    @Test
    void aMigrationThatFailsStopsTheHost() throws Exception {
        script("app-orders", "CREATE TABLE orders_order (");

        assertRefused(start(), "app-orders");
        assertRefused(start("brix.infra.database.migration.fail-on-error=false"), "app-orders");
    }

    @Test
    void aScriptThatChangedAfterItRanStopsTheHost() throws Exception {
        assertNull(start());
        script("app-orders", CREATE_ORDERS + " -- changed");

        assertRefused(start("brix.infra.database.migration.fail-on-error=true",
            "brix.infra.database.migration.validate-on-migrate=false"), "app-orders");
    }

    @Test
    void aMigrationLocationThatIsNotThereStopsTheHost() throws Exception {
        // Convergence list point 45s-2: Flyway only warned, and the plugin went on without its tables.
        manifest("db/migration/app-oders");

        assertRefused(start(), "app-orders");
        assertEquals(List.of(), tables());
    }

    @Test
    void aMigrationLocationWithoutAScriptIsFine() throws Exception {
        manifest("db/migration/none-yet");
        Files.createDirectories(classes.resolve("db/migration/none-yet"));

        assertNull(start());
    }

    @Test
    void theHostsOwnListOfModulesAddsNone() throws Exception {
        script("app-listed", "CREATE TABLE listed (id BIGINT PRIMARY KEY);");

        assertNull(start("brix.infra.database.migration.modules[0]=app-listed"));

        assertEquals(List.of("flyway_schema_history_orders", "orders_order"), tables());
    }

    @Test
    void aHostWhoseSchemaSomebodyElseCreatesRunsNone() throws Exception {
        assertNull(start("brix.infra.database.migration.enabled=false"));

        assertEquals(List.of(), tables());
    }

    private List<String> tables() {
        return new JdbcTemplate(database).queryForList("SELECT LOWER(table_name) FROM information_schema.tables"
            + " WHERE table_schema = 'PUBLIC' ORDER BY 1", String.class);
    }

    /** Starts a host on the database, and returns why it did not start. */
    private Throwable start(String... settings) throws Exception {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        try (URLClassLoader host =
                new URLClassLoader(new URL[] {classes.toUri().toURL()}, getClass().getClassLoader())) {
            new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(FlywayModuleMigrationAutoConfiguration.class))
                .withBean(DataSource.class, () -> database)
                .withPropertyValues(settings)
                .withClassLoader(host)
                .run(context -> failure.set(context.getStartupFailure()));
        }
        return failure.get();
    }

    private void script(String module, String sql) throws Exception {
        Path scripts = Files.createDirectories(classes.resolve("db/migration/" + module));
        Files.writeString(scripts.resolve("V1__first.sql"), sql);
    }

    private static void assertRefused(Throwable failure, String module) {
        assertNotNull(failure, "the host started");
        Throwable refused = failure;
        while (refused != null && !(refused instanceof FlywayModuleMigrationException)) {
            refused = refused.getCause();
        }
        assertNotNull(refused, failure.toString());
        assertTrue(refused.getMessage().contains("Migration failed for module '" + module + "'"), refused.getMessage());
    }
}
