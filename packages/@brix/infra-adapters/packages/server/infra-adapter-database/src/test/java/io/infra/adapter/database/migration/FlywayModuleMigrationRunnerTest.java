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
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import javax.sql.DataSource;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import io.runtime.manifest.validation.ManifestValidationException;
import io.runtime.orchestrator.outbox.CanonicalMessagingTables;

/**
 * Root BRX-RS-DATA-031: an Owner's manifest names its migrations, so a plugin the Host does not list still
 * gets its tables (Kafka design §14 K19).
 */
class FlywayModuleMigrationRunnerTest {

    private static final String POSTGRES = System.getenv("BRIX_P0_POSTGRES_URL");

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
                FlywayModuleMigrationRunner.ownerMigrations(manifests));
        }
    }

    @Test
    void anOwnerThatDoesNotSayWhereItsMigrationsAreStopsTheRun() throws IOException {
        // Root BRX-RS-DATA-031, MANIFEST-018; standard-link plan D300: it used to be passed over.
        try (URLClassLoader manifests = new URLClassLoader(
                new URL[] {manifest("app-orders", "data:\n  storageId: app_orders")}, null)) {
            ManifestValidationException refused = assertThrows(ManifestValidationException.class,
                () -> FlywayModuleMigrationRunner.ownerMigrations(manifests));
            assertTrue(refused.getMessage().contains("data.migrationLocation"), refused.getMessage());
        }
    }

    @Test
    void anOwnersLocationHoldsNobodyElsesScripts() throws IOException {
        // Convergence list point 45s-2: Flyway reads every directory below a location.
        URL orders = manifest("app-orders", "app_orders", "db/migration/app-orders");
        for (String shared : List.of("db/migration", "/db/migration/", "db/migration/app-orders", "db/**/app-*")) {
            String refused = refused(manifest("app-all", "app_all", shared), orders);

            assertTrue(refused.startsWith("The data.migrationLocation of 'app-all', classpath:")
                && refused.contains("takes in the scripts of 'app-orders' in classpath:db/migration/app-orders"),
                refused);
        }
        for (String everything : List.of("/", "'classpath:'", "META-INF/brix")) {
            String refused = refused(manifest("app-all", "app_all", everything));

            assertTrue(refused.contains("takes in the scripts of 'the platform' in classpath:META-INF/brix/messaging"),
                refused);
        }
        // A name that only begins like another's is another directory.
        try (URLClassLoader manifests = new URLClassLoader(new URL[] {
                manifest("app-order", "app_order", "db/migration/app-order"), orders}, null)) {
            assertEquals(2, FlywayModuleMigrationRunner.ownerMigrations(manifests).size());
        }
    }

    @Test
    void twoOwnersWithOneStorageIdStopTheRun() throws IOException {
        // Root BRX-RS-MESSAGE-023; standard-link plan item 11 of 22: the second Owner's migrations met the first one's
        // history, and both would have sent and received through the same tables.
        assertEquals("The data.storageId 'shop' is declared by both 'app-billing' and 'app-orders': their tables would"
                + " have the same names. Give the plugin that has no data yet another storage id",
            refused(manifest("app-orders", "shop", "db/migration/app-orders"),
                manifest("app-billing", "shop", "db/migration/app-billing")));
    }

    private static String refused(URL... manifests) throws IOException {
        try (URLClassLoader loader = new URLClassLoader(manifests, null)) {
            return assertThrows(FlywayModuleMigrationException.class,
                () -> FlywayModuleMigrationRunner.ownerMigrations(loader)).getMessage();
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
    void aHistoryTableLeavesRoomForTheNamesFlywayMakesOfIt() {
        // Standard-link plan item 12 of 22. Root BRX-RS-MESSAGE-023 lets a storage id have 31 characters.
        for (int length = 1; length <= 31; length++) {
            String storageId = "s".repeat(length);
            for (CanonicalMessagingTables.Kind kind : CanonicalMessagingTables.Kind.values()) {
                String history = history(storageId, kind);

                assertTrue(history.length() <= 61, history);
            }
        }
        // The names of the tables that are there stay: another one would start their history anew.
        assertEquals("brix_msg_history_" + "s".repeat(28) + "_command_outcome",
            history("s".repeat(28), CanonicalMessagingTables.Kind.COMMAND_OUTCOME));
        assertEquals("brix_msg_history_" + "s".repeat(30) + "_endpoint_keys",
            history("s".repeat(30), CanonicalMessagingTables.Kind.ENDPOINT_IDEMPOTENCY));
    }

    private static String history(String storageId, CanonicalMessagingTables.Kind kind) {
        return new FlywayModuleMigrationRunner.MessagingMigration("app-orders", storageId, kind).history();
    }

    @Test
    void onPostgresqlTheLongestStorageIdGetsItsTablesToo() throws Exception {
        assumeTrue(POSTGRES != null && !POSTGRES.isBlank(), "needs a throwaway PostgreSQL");
        JdbcTemplate admin = new JdbcTemplate(postgres(null));
        String schema = "i12of22" + Long.toHexString(System.nanoTime() & 0xffffffL);
        admin.execute("CREATE SCHEMA " + schema);
        try {
            URL[] owners = {messagingManifest("shop", "shop_" + "s".repeat(26), true),
                replayingManifest("tickets", "tickets_" + "t".repeat(23), "required")};

            List<FlywayModuleMigrationRunner.ModuleMigrationResult> first = migrate(postgres(schema), owners);
            List<FlywayModuleMigrationRunner.ModuleMigrationResult> second = migrate(postgres(schema), owners);

            assertEquals(List.of("shop:outbox", "shop:inbox", "shop:command-idempotency", "shop:command-outcome",
                    "tickets:endpoint-idempotency"),
                first.stream().filter(result -> result.migrationsApplied() > 0)
                    .map(FlywayModuleMigrationRunner.ModuleMigrationResult::module).toList());
            assertTrue(second.stream().allMatch(result -> result.migrationsApplied() == 0), second.toString());
        } finally {
            admin.execute("DROP SCHEMA " + schema + " CASCADE");
        }
    }

    @Test
    void onPostgresqlThePlatformCreatesTheMessagingTablesOnce() throws Exception {
        String url = System.getenv("BRIX_P0_POSTGRES_URL");
        assumeTrue(url != null && !url.isBlank(), "needs a throwaway PostgreSQL");
        DataSource dataSource = new DriverManagerDataSource(url, System.getenv("BRIX_P0_POSTGRES_USER"),
            System.getenv("BRIX_P0_POSTGRES_PASSWORD"));
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        String fresh = "k19n" + Long.toHexString(System.nanoTime() & 0xffffffL);
        ClassLoader previous = Thread.currentThread().getContextClassLoader();
        try (URLClassLoader manifests = new URLClassLoader(new URL[] {messagingManifest("fresh-owner", fresh, true)},
                getClass().getClassLoader())) {
            Thread.currentThread().setContextClassLoader(manifests);

            List<FlywayModuleMigrationRunner.ModuleMigrationResult> first =
                new FlywayModuleMigrationRunner(dataSource).getResults();
            List<FlywayModuleMigrationRunner.ModuleMigrationResult> second =
                new FlywayModuleMigrationRunner(dataSource).getResults();

            // The command key table has three migrations: V2 adds the request fingerprint (standard-link plan point 8),
            // V3 makes it required (convergence list point 45n-3).
            assertEquals(List.of("fresh-owner:outbox 1", "fresh-owner:inbox 1", "fresh-owner:command-idempotency 3",
                    "fresh-owner:command-outcome 1"),
                first.stream()
                    .filter(result -> result.module().contains("-owner:"))
                    .map(result -> result.module() + " " + result.migrationsApplied())
                    .toList());
            assertTrue(second.stream().allMatch(result -> result.migrationsApplied() == 0));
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
        } finally {
            Thread.currentThread().setContextClassLoader(previous);
            for (String table : List.of("_outbox", "_inbox", "_command_idempotency", "_command_outcome")) {
                jdbc.execute("DROP TABLE IF EXISTS " + fresh + table);
            }
            for (String history : List.of("outbox", "inbox", "idempotency", "command_outcome")) {
                jdbc.execute("DROP TABLE IF EXISTS brix_msg_history_" + fresh + "_" + history);
            }
        }
    }

    @Test
    void onPostgresqlAMessagingTableThePlatformDidNotCreateIsRefused() throws Exception {
        // Convergence list point 45o-2 (root BRX-RS-MESSAGE-023, MESSAGE-026): the platform creates the messaging
        // tables itself, and adopts only the older tables of three platform modules, each from its own Owner.
        assumeTrue(POSTGRES != null && !POSTGRES.isBlank(), "needs a throwaway PostgreSQL");
        JdbcTemplate admin = new JdbcTemplate(postgres(null));
        String schema = "k45o" + Long.toHexString(System.nanoTime() & 0xffffffL);
        admin.execute("CREATE SCHEMA " + schema);
        try {
            DataSource dataSource = postgres(schema);
            JdbcTemplate jdbc = new JdbcTemplate(dataSource);
            // An Owner's own outbox; an outbox of platform-audit, which has no older one; platform-tenant's older
            // outbox, under another Owner; platform-audit's older inbox.
            List<String> there = List.of("owned_outbox", "platform_audit_outbox", "platform_tenant_outbox",
                "platform_audit_inbox");
            for (String table : there) {
                jdbc.execute("CREATE TABLE " + table + " (message_id VARCHAR(64) PRIMARY KEY, note VARCHAR(20))");
                jdbc.update("INSERT INTO " + table + " VALUES ('kept', 'owner row')");
            }
            Map<String, URL> owners = Map.of("owned_outbox", messagingManifest("owned-owner", "owned", false),
                "platform_audit_outbox", messagingManifest("platform-audit", "platform_audit", false),
                "platform_tenant_outbox", messagingManifest("imposter", "platform_tenant", false));

            for (Map.Entry<String, URL> owner : owners.entrySet()) {
                FlywayModuleMigrationException stopped = assertThrows(FlywayModuleMigrationException.class,
                    () -> migrate(dataSource, owner.getValue()), owner.getKey());

                assertTrue(stopped.getMessage().contains("The table " + owner.getKey() + " is there without its"
                    + " migration history brix_msg_history_" + owner.getKey())
                    && stopped.getMessage().contains("restore its history"), stopped.getMessage());
            }
            for (String table : there) {
                assertEquals("owner row", jdbc.queryForObject("SELECT note FROM " + table, String.class), table);
            }
            assertEquals(List.of(), jdbc.queryForList("SELECT tablename::text FROM pg_tables WHERE schemaname = ?"
                + " AND tablename LIKE 'brix_msg_history_%'", String.class, schema), "nothing was changed");

            // Once the table is gone, the platform creates it. platform-audit's older inbox is adopted as it is.
            jdbc.execute("DROP TABLE owned_outbox");
            jdbc.execute("DROP TABLE platform_audit_outbox");
            assertEquals(List.of("owned-owner:outbox 1", "owned-owner:inbox 1", "platform-audit:outbox 1",
                    "platform-audit:inbox 0"),
                applied(migrate(dataSource, owners.get("owned_outbox"), owners.get("platform_audit_outbox"))));
        } finally {
            admin.execute("DROP SCHEMA " + schema + " CASCADE");
        }
    }

    @Test
    void onPostgresqlAHostThatStartsWhileAnotherCreatesTheTablesRefusesNone() throws Exception {
        // Review of point 45o-2: Flyway commits a table's history before the table's V1 creates it. Here another host
        // creates the outbox and its history just before this one looks for the outbox: this one sees the history as
        // well, and goes on from it.
        assumeTrue(POSTGRES != null && !POSTGRES.isBlank(), "needs a throwaway PostgreSQL");
        JdbcTemplate admin = new JdbcTemplate(postgres(null));
        String schema = "k45o" + Long.toHexString(System.nanoTime() & 0xffffffL);
        admin.execute("CREATE SCHEMA " + schema);
        try {
            DataSource dataSource = postgres(schema);
            AtomicReference<List<String>> other = new AtomicReference<>();
            DataSource racing = beforeLookingFor("rc_outbox", dataSource,
                () -> other.set(applied(new FlywayModuleMigrationRunner(dataSource).getResults())));

            List<String> first = applied(migrate(racing, messagingManifest("racer", "rc", false)));

            assertEquals(List.of("racer:outbox 1", "racer:inbox 1"), other.get(), "the other host created both");
            assertEquals(List.of("racer:outbox 0", "racer:inbox 0"), first);
        } finally {
            admin.execute("DROP SCHEMA " + schema + " CASCADE");
        }
    }

    @Test
    void onPostgresqlATableIsThereOnlyUnderItsVeryName() throws Exception {
        // Review of point 45o-2: DatabaseMetaData.getTables takes LIKE patterns, in which '_' stands for any one
        // character. A table whose name, or whose schema's name, differs there from the one looked for is another
        // table: neither adopted nor refused.
        assumeTrue(POSTGRES != null && !POSTGRES.isBlank(), "needs a throwaway PostgreSQL");
        JdbcTemplate admin = new JdbcTemplate(postgres(null));
        String suffix = Long.toHexString(System.nanoTime() & 0xffffffL);
        String schema = "k45o_" + suffix;
        String sibling = "k45ox" + suffix;
        admin.execute("CREATE SCHEMA " + schema);
        try {
            admin.execute("CREATE SCHEMA " + sibling);
            admin.execute("CREATE TABLE " + schema + ".lkxe_outbox (message_id VARCHAR(64) PRIMARY KEY)");
            admin.execute("CREATE TABLE " + sibling + ".lk_e_inbox (message_id VARCHAR(64) PRIMARY KEY)");

            assertEquals(List.of("look-alike:outbox 1", "look-alike:inbox 1"),
                applied(migrate(postgres(schema), messagingManifest("look-alike", "lk_e", false))));
            assertEquals(List.of("lk_e_inbox", "lk_e_outbox", "lkxe_outbox"), admin.queryForList("SELECT"
                + " tablename::text FROM pg_tables WHERE schemaname = ? AND tablename LIKE 'lk%' ORDER BY tablename",
                String.class, schema));
        } finally {
            admin.execute("DROP SCHEMA IF EXISTS " + sibling + " CASCADE");
            admin.execute("DROP SCHEMA " + schema + " CASCADE");
        }
    }

    @Test
    void onPostgresqlATableAnEarlierReleaseAdoptedStaysAdopted() throws Exception {
        // Review of point 45o-2: before it, the runtime adopted at the platform schema's V1 any messaging table that
        // was there without its history. Such a table has its history now, and the runtime goes on from it.
        assumeTrue(POSTGRES != null && !POSTGRES.isBlank(), "needs a throwaway PostgreSQL");
        JdbcTemplate admin = new JdbcTemplate(postgres(null));
        String schema = "k45o" + Long.toHexString(System.nanoTime() & 0xffffffL);
        admin.execute("CREATE SCHEMA " + schema);
        try {
            DataSource dataSource = postgres(schema);
            JdbcTemplate jdbc = new JdbcTemplate(dataSource);
            jdbc.execute("CREATE TABLE owned_outbox (message_id VARCHAR(64) PRIMARY KEY, note VARCHAR(20))");
            jdbc.update("INSERT INTO owned_outbox VALUES ('kept', 'owner row')");
            Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:" + CanonicalMessagingTables.Kind.OUTBOX.migrations())
                .table("brix_msg_history_owned_outbox")
                .baselineVersion("1")
                .baselineDescription("adopted from the migrations of owned-owner")
                .load()
                .baseline();

            assertEquals(List.of("owned-owner:outbox 0", "owned-owner:inbox 1"),
                applied(migrate(dataSource, messagingManifest("owned-owner", "owned", false))));
            assertEquals("owner row", jdbc.queryForObject("SELECT note FROM owned_outbox", String.class));
            assertEquals(List.of("1 BASELINE"), jdbc.queryForList("SELECT version || ' ' || type"
                + " FROM brix_msg_history_owned_outbox ORDER BY installed_rank", String.class));
        } finally {
            admin.execute("DROP SCHEMA " + schema + " CASCADE");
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

            FlywayModuleMigrationException stopped = assertThrows(FlywayModuleMigrationException.class,
                () -> new FlywayModuleMigrationRunner(dataSource));

            assertTrue(stopped.getMessage().contains("command-idempotency of 'older-owner'"), stopped.getMessage());
            assertEquals(List.of("c-0"), jdbc.queryForList("SELECT command_id FROM " + keys
                + " WHERE request_fingerprint IS NULL", String.class), "the key stays");
            assertEquals(List.of("YES"), jdbc.queryForList(nullable, String.class));
            assertEquals("2", jdbc.queryForObject(applied, String.class));

            // Once the key is gone, V3 runs at the next start, and keeps the keys that have a fingerprint.
            jdbc.update("DELETE FROM " + keys + " WHERE request_fingerprint IS NULL");
            new FlywayModuleMigrationRunner(dataSource);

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

            // A host still running reads the key table in a transaction that stays open.
            try (Connection reader = dataSource.getConnection(); Statement read = reader.createStatement()) {
                reader.setAutoCommit(false);
                read.execute("SELECT COUNT(*) FROM " + storage + "_command_idempotency");
                long started = System.nanoTime();

                FlywayModuleMigrationException stopped = assertThrows(FlywayModuleMigrationException.class,
                    () -> new FlywayModuleMigrationRunner(dataSource));

                Duration waited = Duration.ofNanos(System.nanoTime() - started);
                assertEquals("55P03", sqlState(stopped), stopped.getMessage());
                assertTrue(waited.compareTo(Duration.ofSeconds(9)) >= 0 && waited.compareTo(Duration.ofSeconds(60)) < 0,
                    "waited " + waited);
                assertEquals("2", jdbc.queryForObject(applied, String.class));
                reader.rollback();
            }

            new FlywayModuleMigrationRunner(dataSource);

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

    @Test
    void onPostgresqlAMigrationMayStayWithoutAnAnswerForLongerThanTheHostWaitsOtherwise() throws Exception {
        // Waits and connections design §3.6 (D393): building an index on a large table can take minutes without a word.
        assumeTrue(POSTGRES != null && !POSTGRES.isBlank(), "needs a throwaway PostgreSQL");
        JdbcTemplate admin = new JdbcTemplate(postgres(null));
        String schema = "k52d" + Long.toHexString(System.nanoTime() & 0xffffffL);
        admin.execute("CREATE SCHEMA " + schema);
        HikariConfig host = new HikariConfig();
        host.setJdbcUrl(((DriverManagerDataSource) postgres(schema)).getUrl() + "&socketTimeout=1");
        host.setUsername(System.getenv("BRIX_P0_POSTGRES_USER"));
        host.setPassword(System.getenv("BRIX_P0_POSTGRES_PASSWORD"));
        try (HikariDataSource pool = new HikariDataSource(host)) {
            URL manifest = manifest("app-large", "app_large", "db/migration/app-large");
            Files.writeString(roots.resolve("app-large/db/migration/app-large/V1__index_a_large_table.sql"),
                "SELECT pg_sleep(3);");

            assertEquals(List.of("app-large 1"), migrate(pool, manifest).stream()
                .filter(result -> result.module().equals("app-large"))
                .map(result -> result.module() + " " + result.migrationsApplied())
                .toList());

            try (Connection connection = pool.getConnection()) {
                assertEquals(1000, connection.getNetworkTimeout(), "the host's own work has its limit again");
            }
        } finally {
            admin.execute("DROP SCHEMA " + schema + " CASCADE");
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

            assertTrue(new FlywayModuleMigrationRunner(h2).getResults().stream()
                .noneMatch(result -> result.module().startsWith("shop:")));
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
        Files.createDirectories(root.resolve("db/migration/" + pluginId));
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

    /** The throwaway PostgreSQL database, in this schema when one is given. */
    private static DataSource postgres(String schema) {
        String url = schema == null ? POSTGRES : POSTGRES + (POSTGRES.contains("?") ? "&" : "?") + "currentSchema="
            + schema;
        return new DriverManagerDataSource(url, System.getenv("BRIX_P0_POSTGRES_USER"),
            System.getenv("BRIX_P0_POSTGRES_PASSWORD"));
    }

    /** Runs the migrations of these manifests, as a host that has them on its class path does. */
    private List<FlywayModuleMigrationRunner.ModuleMigrationResult> migrate(DataSource dataSource, URL... manifests)
            throws IOException {
        ClassLoader previous = Thread.currentThread().getContextClassLoader();
        try (URLClassLoader loader = new URLClassLoader(manifests, getClass().getClassLoader())) {
            Thread.currentThread().setContextClassLoader(loader);
            return new FlywayModuleMigrationRunner(dataSource).getResults();
        } finally {
            Thread.currentThread().setContextClassLoader(previous);
        }
    }

    /** Each messaging table with the number of migrations applied to it. */
    private static List<String> applied(List<FlywayModuleMigrationRunner.ModuleMigrationResult> results) {
        return results.stream()
            .filter(result -> result.module().contains(":"))
            .map(result -> result.module() + " " + result.migrationsApplied())
            .toList();
    }

    /** A data source that runs {@code meanwhile} once, just before the first look for the table {@code table}. */
    private static DataSource beforeLookingFor(String table, DataSource target, Runnable meanwhile) {
        AtomicBoolean ran = new AtomicBoolean();
        return proxy(DataSource.class, (source, method, args) -> {
            Object result = invoke(target, method, args);
            if (!(result instanceof Connection connection)) {
                return result;
            }
            return proxy(Connection.class, (proxy, call, callArgs) -> {
                Object value = invoke(connection, call, callArgs);
                if (!(value instanceof DatabaseMetaData metaData)) {
                    return value;
                }
                return proxy(DatabaseMetaData.class, (meta, look, lookArgs) -> {
                    if (look.getName().equals("getTables") && lookArgs[2] instanceof String pattern
                            && pattern.replace(metaData.getSearchStringEscape(), "").equals(table)
                            && ran.compareAndSet(false, true)) {
                        meanwhile.run();
                    }
                    return invoke(metaData, look, lookArgs);
                });
            });
        });
    }

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(FlywayModuleMigrationRunnerTest.class.getClassLoader(),
            new Class<?>[] {type}, handler));
    }

    private static Object invoke(Object target, Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    private URL messagingManifest(String pluginId, String storageId, boolean provides) throws IOException {
        Path root = roots.resolve(pluginId + "-messaging");
        Path manifest = root.resolve("META-INF/brix/plugin-manifest.yaml");
        Files.createDirectories(manifest.getParent());
        Files.createDirectories(root.resolve("db/migration/" + pluginId));
        String commands = provides ? """
              provides:
                - commandType: %1$s.reserve-stock
                  request:
                    schemaRef: brix://schemas/%1$s/reserve-stock/1.0.0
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
        Files.createDirectories(root.resolve("db/migration/" + pluginId));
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
