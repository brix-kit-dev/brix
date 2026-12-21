/*
 * Copyright 2026 Brix Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.database.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import javax.sql.DataSource;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import io.runtime.manifest.validation.ManifestValidationException;
import io.runtime.orchestrator.outbox.CanonicalMessagingTables;

/**
 * Root BRX-RS-DATA-031: an Owner's manifest names its migrations, so a plugin the Host does not list still
 * gets its tables (Kafka design §14 K19).
 */
class FlywayModuleMigrationRunnerTest {

    @TempDir
    Path roots;

    @Test
    void everyManifestThatDeclaresMigrationsIsMigratedInAHistoryTableOfItsStorage() throws IOException {
        try (URLClassLoader manifests = new URLClassLoader(new URL[] {
                manifest("app-orders", "app_orders", "db/migration/app-orders"),
                manifest("app-billing", "app_billing", "classpath:db/migration/app-billing/"),
                manifestWithoutData("app-reports")}, null)) {

            assertEquals(List.of(
                    new FlywayModuleMigrationRunner.Migration("app-billing", "classpath:db/migration/app-billing",
                        "flyway_schema_history_app_billing"),
                    new FlywayModuleMigrationRunner.Migration("app-orders", "classpath:db/migration/app-orders",
                        "flyway_schema_history_app_orders")),
                FlywayModuleMigrationRunner.declaredMigrations(manifests, "flyway_schema_history_"));
        }
    }

    @Test
    void anOwnerThatDoesNotSayWhereItsMigrationsAreStopsTheRun() throws IOException {
        // Root BRX-RS-DATA-031, MANIFEST-018; standard-link plan D300: it used to be passed over.
        try (URLClassLoader manifests = new URLClassLoader(
                new URL[] {manifest("app-orders", "data:\n  storageId: app_orders")}, null)) {
            ManifestValidationException refused = assertThrows(ManifestValidationException.class,
                () -> FlywayModuleMigrationRunner.declaredMigrations(manifests, "flyway_schema_history_"));
            assertTrue(refused.getMessage().contains("data.migrationLocation"), refused.getMessage());
        }
    }

    @Test
    void anOwnerGetsTheMessagingTablesItsManifestNeeds() throws IOException {
        try (URLClassLoader manifests = new URLClassLoader(new URL[] {
                messagingManifest("shop", "shop", true),
                messagingManifest("ledger", "ledger", false),
                manifest("app-reports", "app_reports", "db/migration/app-reports")}, null)) {

            assertEquals(List.of(
                    "ledger_outbox brix_msg_history_ledger_outbox classpath:META-INF/brix/messaging/postgresql/outbox",
                    "ledger_inbox brix_msg_history_ledger_inbox classpath:META-INF/brix/messaging/postgresql/inbox",
                    "shop_outbox brix_msg_history_shop_outbox classpath:META-INF/brix/messaging/postgresql/outbox",
                    "shop_inbox brix_msg_history_shop_inbox classpath:META-INF/brix/messaging/postgresql/inbox",
                    "shop_command_idempotency brix_msg_history_shop_idempotency"
                        + " classpath:META-INF/brix/messaging/postgresql/command-idempotency",
                    "shop_command_outcome brix_msg_history_shop_command_outcome"
                        + " classpath:META-INF/brix/messaging/postgresql/command-outcome"),
                FlywayModuleMigrationRunner.messagingMigrations(manifests).stream()
                    .map(migration -> migration.table() + " " + migration.history() + " " + migration.location())
                    .toList());
        }
    }

    @Test
    void anOwnerOfReplayableWritesGetsTheEndpointKeyTable() throws IOException {
        // Idempotency design D79: an operational endpoint's record goes to the owner of its write.
        URL owner = replayingManifest("tickets", "tickets", "not-applicable");
        Path manifest = roots.resolve("tickets-replaying/META-INF/brix/plugin-manifest.yaml");
        Files.writeString(manifest, Files.readString(manifest) + """
            internalContracts:
              provides:
                - contractId: tickets.administration
                  contractType: io.example.TicketAdministration
                  contractVersion: 1.0.0
                  providerId: tickets.internal
                  owner: tickets
                  replayableWrites: [close]
            """);
        try (URLClassLoader manifests = new URLClassLoader(new URL[] {owner}, null)) {

            assertEquals(List.of("tickets_endpoint_idempotency"),
                FlywayModuleMigrationRunner.messagingMigrations(manifests).stream()
                    .map(migration -> migration.table())
                    .toList());
        }
    }

    @Test
    void anOwnerWhoseEndpointHasItsResultsReplayedGetsTheEndpointKeyTable() throws IOException {
        // Standard-link plan point 10a: no other owner has this table.
        try (URLClassLoader manifests = new URLClassLoader(new URL[] {
                replayingManifest("tickets", "tickets", "required"),
                replayingManifest("reports", "reports", "not-applicable")}, null)) {

            assertEquals(List.of("tickets_endpoint_idempotency brix_msg_history_tickets_endpoint_keys"
                    + " classpath:META-INF/brix/messaging/postgresql/endpoint-idempotency"),
                FlywayModuleMigrationRunner.messagingMigrations(manifests).stream()
                    .map(migration -> migration.table() + " " + migration.history() + " " + migration.location())
                    .toList());
        }
    }

    @Test
    void onPostgresqlThePlatformCreatesTheMessagingTablesOnceAndAdoptsTheOwnersOwn() throws Exception {
        String url = System.getenv("BRIX_P0_POSTGRES_URL");
        assumeTrue(url != null && !url.isBlank(), "needs a throwaway PostgreSQL");
        DataSource dataSource = new DriverManagerDataSource(url, System.getenv("BRIX_P0_POSTGRES_USER"),
            System.getenv("BRIX_P0_POSTGRES_PASSWORD"));
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        String fresh = "k19n" + Long.toHexString(System.nanoTime() & 0xffffffL);
        String owned = "k19o" + Long.toHexString(System.nanoTime() & 0xffffffL);
        jdbc.execute("CREATE TABLE " + owned + "_outbox (message_id VARCHAR(64) PRIMARY KEY, note VARCHAR(20))");
        jdbc.update("INSERT INTO " + owned + "_outbox VALUES ('kept', 'owner row')");
        ClassLoader previous = Thread.currentThread().getContextClassLoader();
        try (URLClassLoader manifests = new URLClassLoader(new URL[] {
                messagingManifest("fresh-owner", fresh, true), messagingManifest("owned-owner", owned, false)},
                getClass().getClassLoader())) {
            Thread.currentThread().setContextClassLoader(manifests);
            FlywayModuleMigrationProperties properties = new FlywayModuleMigrationProperties();
            properties.setFailOnError(true);

            List<FlywayModuleMigrationRunner.ModuleMigrationResult> first =
                new FlywayModuleMigrationRunner(dataSource, properties).getResults();
            List<FlywayModuleMigrationRunner.ModuleMigrationResult> second =
                new FlywayModuleMigrationRunner(dataSource, properties).getResults();

            // The command key table has three migrations: V2 adds the request fingerprint (standard-link plan point 8),
            // V3 makes it required (convergence list point 45n-3).
            assertEquals(List.of("fresh-owner:outbox 1", "fresh-owner:inbox 1", "fresh-owner:command-idempotency 3",
                    "fresh-owner:command-outcome 1", "owned-owner:outbox 0", "owned-owner:inbox 1"),
                first.stream()
                    .filter(result -> result.getModule().contains("-owner:"))
                    .map(result -> result.getModule() + " " + result.getMigrationsApplied())
                    .toList());
            assertTrue(second.stream().allMatch(result -> result.isSuccess() && result.getMigrationsApplied() == 0));
            assertEquals(List.of("message_id", "seq"), jdbc.queryForList("SELECT column_name FROM"
                + " information_schema.columns WHERE table_name = ? AND column_name IN ('message_id', 'seq')"
                + " ORDER BY column_name", String.class, fresh + "_outbox"));
            assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM " + fresh + "_command_idempotency",
                Integer.class));
            assertEquals(List.of("NO"), jdbc.queryForList("SELECT is_nullable FROM information_schema.columns"
                + " WHERE table_name = ? AND column_name = 'request_fingerprint'", String.class,
                fresh + "_command_idempotency"), "root BRX-RS-MESSAGE-014 item 2: every key keeps its fingerprint");
            assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM " + fresh + "_command_outcome",
                Integer.class), "standard-link plan point 7: a provider of commands gets its outcome table");
            assertEquals("owner row", jdbc.queryForObject("SELECT note FROM " + owned + "_outbox", String.class),
                "an Owner's own table is adopted, not recreated");
            assertEquals("BASELINE", jdbc.queryForObject("SELECT type FROM brix_msg_history_" + owned + "_outbox"
                + " WHERE version = '1'", String.class));
        } finally {
            Thread.currentThread().setContextClassLoader(previous);
            for (String storage : List.of(fresh, owned)) {
                for (String table : List.of("_outbox", "_inbox", "_command_idempotency", "_command_outcome")) {
                    jdbc.execute("DROP TABLE IF EXISTS " + storage + table);
                }
                for (String history : List.of("outbox", "inbox", "idempotency", "command_outcome")) {
                    jdbc.execute("DROP TABLE IF EXISTS brix_msg_history_" + storage + "_" + history);
                }
            }
        }
    }

    @Test
    void onPostgresqlAKeyWithoutAFingerprintStopsTheMigrationUntilItIsGone() throws Exception {
        // Convergence list point 45n-3 (root BRX-RS-MESSAGE-014 item 2): V3 makes every key's fingerprint required.
        // A key taken before V2 has none, and none can be made for it, since the record keeps no payload. The migration
        // stops and changes nothing, rather than delete a key the retention may still honour, and runs at the next
        // start once the key is gone (root BRX-RS-DATA-017: recovery from a failed migration).
        String url = System.getenv("BRIX_P0_POSTGRES_URL");
        assumeTrue(url != null && !url.isBlank(), "needs a throwaway PostgreSQL");
        DataSource dataSource = new DriverManagerDataSource(url, System.getenv("BRIX_P0_POSTGRES_USER"),
            System.getenv("BRIX_P0_POSTGRES_PASSWORD"));
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        String storage = "k45n" + Long.toHexString(System.nanoTime() & 0xffffffL);
        String keys = storage + "_command_idempotency";
        String history = "brix_msg_history_" + storage + "_idempotency";
        String applied = "SELECT MAX(version) FROM " + history + " WHERE success";
        String nullable = "SELECT is_nullable FROM information_schema.columns WHERE table_name = '" + keys
            + "' AND column_name = 'request_fingerprint'";
        ClassLoader previous = Thread.currentThread().getContextClassLoader();
        try (URLClassLoader manifests = new URLClassLoader(new URL[] {messagingManifest("older-owner", storage, true)},
                getClass().getClassLoader())) {
            // The key table with a key taken before V2, without a fingerprint, and one taken since, with one.
            Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:" + CanonicalMessagingTables.Kind.COMMAND_IDEMPOTENCY.migrations())
                .table(history)
                .placeholderPrefix("{{")
                .placeholderSuffix("}}")
                .placeholders(Map.of("storageId", storage))
                .baselineOnMigrate(true)
                .baselineVersion("0")
                .target("2")
                .load()
                .migrate();
            jdbc.update("INSERT INTO " + keys + " (handler_id, idempotency_scope, idempotency_key, command_id,"
                + " command_type, schema_version, status, created_at) VALUES ('reserve-stock.v1',"
                + " 'app-orders|platform|ReserveStock', 'o-7', 'c-0', 'ReserveStock', '1.0.0', 'ACCEPTED', now())");
            jdbc.update("INSERT INTO " + keys + " (handler_id, idempotency_scope, idempotency_key, command_id,"
                + " command_type, schema_version, status, created_at, request_fingerprint) VALUES ('reserve-stock.v1',"
                + " 'app-orders|platform|ReserveStock', 'o-8', 'c-1', 'ReserveStock', '1.0.0', 'ACCEPTED', now(),"
                + " repeat('a', 64))");
            Thread.currentThread().setContextClassLoader(manifests);
            FlywayModuleMigrationProperties properties = new FlywayModuleMigrationProperties();

            // Without fail-on-error the host starts on the table as it was.
            new FlywayModuleMigrationRunner(dataSource, properties);

            assertEquals("2", jdbc.queryForObject(applied, String.class));

            properties.setFailOnError(true);
            FlywayModuleMigrationException stopped = assertThrows(FlywayModuleMigrationException.class,
                () -> new FlywayModuleMigrationRunner(dataSource, properties));

            assertTrue(stopped.getMessage().contains("command-idempotency of 'older-owner'"), stopped.getMessage());
            assertEquals(List.of("c-0"), jdbc.queryForList("SELECT command_id FROM " + keys
                + " WHERE request_fingerprint IS NULL", String.class), "the key stays");
            assertEquals(List.of("YES"), jdbc.queryForList(nullable, String.class));
            assertEquals("2", jdbc.queryForObject(applied, String.class));

            // Once the key is gone, V3 runs at the next start, and keeps the keys that have a fingerprint.
            jdbc.update("DELETE FROM " + keys + " WHERE request_fingerprint IS NULL");
            new FlywayModuleMigrationRunner(dataSource, properties);

            assertEquals("3", jdbc.queryForObject(applied, String.class));
            assertEquals(List.of("NO"), jdbc.queryForList(nullable, String.class));
            assertEquals(List.of("c-1"), jdbc.queryForList("SELECT command_id FROM " + keys, String.class));
        } finally {
            Thread.currentThread().setContextClassLoader(previous);
            for (String table : List.of("_outbox", "_inbox", "_command_idempotency", "_command_outcome")) {
                jdbc.execute("DROP TABLE IF EXISTS " + storage + table);
            }
            for (String suffix : List.of("outbox", "inbox", "idempotency", "command_outcome")) {
                jdbc.execute("DROP TABLE IF EXISTS brix_msg_history_" + storage + "_" + suffix);
            }
        }
    }

    @Test
    void onPostgresqlTheFingerprintMigrationWaitsForTheTablesLockAtMostTenSeconds() throws Exception {
        // Convergence list point 45n-3: V3 takes the key table's exclusive lock. While it waits for it, the commands of
        // hosts still running queue behind it, so it waits no longer than 10 seconds, stops, and runs at the next
        // start.
        String url = System.getenv("BRIX_P0_POSTGRES_URL");
        assumeTrue(url != null && !url.isBlank(), "needs a throwaway PostgreSQL");
        DataSource dataSource = new DriverManagerDataSource(url, System.getenv("BRIX_P0_POSTGRES_USER"),
            System.getenv("BRIX_P0_POSTGRES_PASSWORD"));
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        String storage = "k45w" + Long.toHexString(System.nanoTime() & 0xffffffL);
        String applied = "SELECT MAX(version) FROM brix_msg_history_" + storage + "_idempotency WHERE success";
        ClassLoader previous = Thread.currentThread().getContextClassLoader();
        try (URLClassLoader manifests = new URLClassLoader(new URL[] {messagingManifest("busy-owner", storage, true)},
                getClass().getClassLoader())) {
            Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:" + CanonicalMessagingTables.Kind.COMMAND_IDEMPOTENCY.migrations())
                .table("brix_msg_history_" + storage + "_idempotency")
                .placeholderPrefix("{{")
                .placeholderSuffix("}}")
                .placeholders(Map.of("storageId", storage))
                .baselineOnMigrate(true)
                .baselineVersion("0")
                .target("2")
                .load()
                .migrate();
            Thread.currentThread().setContextClassLoader(manifests);
            FlywayModuleMigrationProperties properties = new FlywayModuleMigrationProperties();
            properties.setFailOnError(true);

            // A host still running reads the key table in a transaction that stays open.
            try (Connection reader = dataSource.getConnection(); Statement read = reader.createStatement()) {
                reader.setAutoCommit(false);
                read.execute("SELECT COUNT(*) FROM " + storage + "_command_idempotency");
                long started = System.nanoTime();

                FlywayModuleMigrationException stopped = assertThrows(FlywayModuleMigrationException.class,
                    () -> new FlywayModuleMigrationRunner(dataSource, properties));

                Duration waited = Duration.ofNanos(System.nanoTime() - started);
                assertEquals("55P03", sqlState(stopped), stopped.getMessage());
                assertTrue(waited.compareTo(Duration.ofSeconds(9)) >= 0 && waited.compareTo(Duration.ofSeconds(60)) < 0,
                    "waited " + waited);
                assertEquals("2", jdbc.queryForObject(applied, String.class));
                reader.rollback();
            }

            new FlywayModuleMigrationRunner(dataSource, properties);

            assertEquals("3", jdbc.queryForObject(applied, String.class));
        } finally {
            Thread.currentThread().setContextClassLoader(previous);
            for (String table : List.of("_outbox", "_inbox", "_command_idempotency", "_command_outcome")) {
                jdbc.execute("DROP TABLE IF EXISTS " + storage + table);
            }
            for (String suffix : List.of("outbox", "inbox", "idempotency", "command_outcome")) {
                jdbc.execute("DROP TABLE IF EXISTS brix_msg_history_" + storage + "_" + suffix);
            }
        }
    }

    private static String sqlState(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql) {
                return sql.getSQLState();
            }
        }
        return null;
    }

    @Test
    void onAnotherDatabaseTheMessagingTablesAreLeftToTheOwner() throws Exception {
        DataSource h2 = new DriverManagerDataSource("jdbc:h2:mem:messaging-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1",
            "sa", "");
        ClassLoader previous = Thread.currentThread().getContextClassLoader();
        try (URLClassLoader manifests = new URLClassLoader(new URL[] {messagingManifest("shop", "shop", true)},
                getClass().getClassLoader())) {
            Thread.currentThread().setContextClassLoader(manifests);
            FlywayModuleMigrationProperties properties = new FlywayModuleMigrationProperties();
            properties.setFailOnError(true);

            assertTrue(new FlywayModuleMigrationRunner(h2, properties).getResults().stream()
                .noneMatch(result -> result.getModule().startsWith("shop:")));
            assertEquals(0, new JdbcTemplate(h2).queryForObject("SELECT COUNT(*) FROM information_schema.tables"
                + " WHERE LOWER(table_name) = 'shop_outbox'", Integer.class));
        } finally {
            Thread.currentThread().setContextClassLoader(previous);
        }
    }

    /** A manifest whose Owner publishes and subscribes, and with {@code provides} also handles a command. */
    private URL replayingManifest(String pluginId, String storageId, String idempotency) throws IOException {
        Path root = roots.resolve(pluginId + "-replaying");
        Path manifest = root.resolve("META-INF/brix/plugin-manifest.yaml");
        Files.createDirectories(manifest.getParent());
        Files.writeString(manifest, """
            apiVersion: brix.io/v1
            kind: Plugin
            metadata:
              pluginId: %1$s
              name: %1$s
              version: 3.3.0
              vendor: Brix
              license: Apache-2.0
            runtime:
              compiledAgainst: 3.2.0
              supportedRange: ">=3.2.0 <4.0.0"
            modules:
              - groupId: io.brix
                artifactId: %1$s-server
                version: 3.3.0
                moduleKind: plugin-server
            endpoints:
              provides:
                - endpointId: %1$s.create.v1
                  transport: http
                  method: POST
                  path: /api/%1$s/things
                  request:
                    schemaRef: brix://schemas/%1$s/create-request/1.0.0
                  response:
                    schemaRef: brix://schemas/%1$s/created/1.0.0
                  handlerId: %1$s.create.v1
                  authentication:
                    mode: required
                    policyRef: tenant-actor
                  authorization:
                    permissions: [%1$s:thing:create]
                    decision: all
                    resourcePolicyRef: granted-scope
                  tenantContext:
                    mode: required
                    sourcePolicyRef: authenticated-tenant
                  timeout:
                    policyRef: endpoint-default
                  idempotency:
                    mode: %3$s
            capabilities:
              required:
                - id: io.runtime.sdk.capability.PersistenceCapability
                  version: ">=3.2.0 <4.0.0"
              optional: []
            queries:
              provides: []
              consumes: []
            commands:
              provides: []
              consumes: []
            events:
              publishes: []
              subscribes: []
            tasks:
              provides: []
            data:
              storageId: %2$s
              migrationLocation: db/migration/%1$s
            """.formatted(pluginId, storageId, "required".equals(idempotency)
                ? "required\n        retentionPolicyRef: idempotency-24h" : idempotency));
        return root.toUri().toURL();
    }

    private URL messagingManifest(String pluginId, String storageId, boolean provides) throws IOException {
        Path root = roots.resolve(pluginId + "-messaging");
        Path manifest = root.resolve("META-INF/brix/plugin-manifest.yaml");
        Files.createDirectories(manifest.getParent());
        String commands = provides ? """
              provides:
                - commandType: ReserveStock
                  request:
                    schemaRef: brix://schemas/%s/reserve-stock/1.0.0
                  handlerId: reserve-stock.v1
                  scopePolicyRef: command-envelope
                  accessPolicyRef: declared-consumers
                  timeoutPolicyRef: command-standard
                  concurrencyPolicyRef: partition-serial
                  retryPolicyRef: command-transient-retry
                  idempotencyPolicyRef: command-key
            """.formatted(pluginId) : "  provides: []\n";
        Files.writeString(manifest, """
            apiVersion: brix.io/v1
            kind: Plugin
            metadata:
              pluginId: %1$s
              name: %1$s
              version: 3.3.0
              vendor: Brix
              license: Apache-2.0
            runtime:
              compiledAgainst: 3.2.0
              supportedRange: ">=3.2.0 <4.0.0"
            modules:
              - groupId: io.brix
                artifactId: %1$s-server
                version: 3.3.0
                moduleKind: plugin-server
            endpoints:
              provides: []
            capabilities:
              required:
                - id: io.runtime.sdk.capability.PersistenceCapability
                  version: ">=3.2.0 <4.0.0"
              optional: []
            queries:
              provides: []
              consumes: []
            commands:
            %3$s  consumes: []
            events:
              publishes: []
              subscribes:
                - subscriptionId: member-projection
                  eventType: MemberAccepted
                  schemaRange: ">=1.0.0 <2.0.0"
                  handlerId: member-projection.v1
                  scopePolicyRef: event-envelope
                  publisherPolicyRef: platform-tenant-owner
                  timeoutPolicyRef: event-standard
                  concurrencyPolicyRef: partition-serial
                  retryPolicyRef: event-standard
                  idempotencyPolicyRef: persistent-inbox
            tasks:
              provides: []
            data:
              storageId: %2$s
              migrationLocation: db/migration/%1$s
              outbox: %2$s_outbox
              inbox: %2$s_inbox
            """.formatted(pluginId, storageId, commands));
        return root.toUri().toURL();
    }

    private URL manifest(String pluginId, String storageId, String migrationLocation) throws IOException {
        return manifest(pluginId, "data:\n  storageId: " + storageId + "\n  schema: " + pluginId
            + "\n  migrationLocation: " + migrationLocation);
    }

    /** The manifest of a plugin that keeps nothing. */
    private URL manifestWithoutData(String pluginId) throws IOException {
        return manifest(pluginId, "");
    }

    private URL manifest(String pluginId, String data) throws IOException {
        Path root = roots.resolve(pluginId);
        Path manifest = root.resolve("META-INF/brix/plugin-manifest.yaml");
        Files.createDirectories(manifest.getParent());
        Files.writeString(manifest, """
            apiVersion: brix.io/v1
            kind: Plugin
            metadata:
              pluginId: %s
              name: %s
              version: 3.2.0
              displayName: Migration test owner
              vendor: Brix Platform
              license: Apache-2.0
            runtime:
              compiledAgainst: 3.2.0
              supportedRange: ">=3.0.10 <4.0.0"
            modules:
              - groupId: io.brix
                artifactId: infra-adapter-database
                version: 3.2.0
                moduleKind: plugin-server
            endpoints:
              provides: []
            capabilities:
              required: []
              optional: []
            queries:
              provides: []
              consumes: []
            commands:
              provides: []
              consumes: []
            events:
              publishes: []
              subscribes: []
            tasks:
              provides: []
            internalContracts:
              provides: []
            %s
            permissions: []
            config: []
            ui:
              web:
                enabled: false
            """.formatted(pluginId, pluginId, data));
        return root.toUri().toURL();
    }
}
