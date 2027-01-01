/*
 * Copyright 2026 Brix Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.database.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.flywaydb.core.api.MigrationVersion;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import io.runtime.orchestrator.outbox.CanonicalMessagingTables;

/**
 * The messaging tables platform-tenant, platform-identity and platform-audit created with migrations of their own,
 * before the platform created such tables (convergence list point 45o-1, review item M4): after those migrations each
 * is the table the platform's migration V1 creates, which the runner assumes when it adopts it at that version
 * ({@link FlywayModuleMigrationRunner}). Only the order of the columns is not the platform's: an outbox's seq comes
 * last.
 *
 * <p>The modules' migrations are read from the repository. This runs only when {@code BRIX_P0_POSTGRES_URL},
 * {@code BRIX_P0_POSTGRES_USER} and {@code BRIX_P0_POSTGRES_PASSWORD} name a throwaway PostgreSQL database; each test
 * migrates schemas of its own and drops them.</p>
 */
class AdoptedMessagingTablesTest {

    private static final String URL = System.getenv("BRIX_P0_POSTGRES_URL");

    /** Each module's migrations, the version before those of point 45o-1, and the table each of those takes. */
    private static final List<Module> MODULES = List.of(
        new Module("platform-tenant/src/main/resources/db/migration/platform-tenant", "platform_tenant", 3,
            List.of("platform_tenant_outbox", "platform_tenant_inbox", "platform_tenant_command_idempotency")),
        new Module("platform-identity/src/main/resources/db/migration/platform-identity", "platform_identity", 5,
            List.of("platform_identity_outbox", "platform_identity_inbox")),
        new Module("platform-audit/platform-audit-server/src/main/resources/db/migration/platform-audit",
            "platform_audit", 6, List.of("platform_audit_inbox")));

    /** The module without a messaging table: its migrations since version 5 drop two tables (point 45q-4). */
    private static final Module AUTH =
        new Module("platform-auth/src/main/resources/db/migration/platform-auth", "platform_auth", 5,
            List.of("auth_context_selection_ticket", "auth_refresh_token"));

    /** Outbox rows the runtime never wrote, by id: a scope the platform refuses, a reliability in lower case. */
    private static final Map<String, String> NEVER_WRITTEN = Map.of(
        "global", "'GLOBAL', NULL, 'CRITICAL'",
        "lower", "'TENANT', 7, 'critical'");

    /** PostgreSQL ends a session that holds a lock this long, so a migration that waits for ever fails its test. */
    private static final String ENDED_AFTER_A_MINUTE = "SET idle_in_transaction_session_timeout = '60s'";

    private final List<String> schemas = new ArrayList<>();
    private DataSource dataSource;
    private JdbcTemplate jdbc;

    @BeforeEach
    void connect() {
        assumeTrue(URL != null && !URL.isBlank(), "BRIX_P0_POSTGRES_URL names no throwaway PostgreSQL database");
        dataSource = new DriverManagerDataSource(URL, System.getenv("BRIX_P0_POSTGRES_USER"),
            System.getenv("BRIX_P0_POSTGRES_PASSWORD"));
        jdbc = new JdbcTemplate(dataSource);
    }

    @AfterEach
    void dropSchemas() {
        for (String schema : schemas) {
            jdbc.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
        }
    }

    @Test
    void afterItsOwnMigrationsEachTableIsTheOneThePlatformCreates() {
        for (Module module : MODULES) {
            String own = schema();
            flyway(module, own, null).migrate();
            String platform = schema();
            for (CanonicalMessagingTables.Kind kind : module.kinds()) {
                createdByThePlatform(platform, kind, module.storageId());
                String table = kind.tableOf(module.storageId());

                assertEquals(shape(platform, table), shape(own, table), table);
                // An outbox's seq came with a later migration of the module's, so it is the last column; nothing reads
                // or writes these tables by position.
                List<String> columns = new ArrayList<>(columns(platform, table));
                if (kind == CanonicalMessagingTables.Kind.OUTBOX) {
                    columns.remove("seq");
                    columns.add("seq");
                }
                assertEquals(columns, columns(own, table), table);
            }
        }
    }

    @Test
    void onANewDatabaseTheRunnerAdoptsExactlyTheseTables() throws Exception {
        // Convergence list point 45o-2: with the modules' manifests and migrations, the runner adopts these tables
        // after their Owners' migrations, and no other. It goes by plugin id (45s-1): platform-audit comes before
        // platform-identity, whose first version creates the audit table too.
        String own = schema();
        jdbc.execute("CREATE SCHEMA " + own);

        List<FlywayModuleMigrationRunner.ModuleMigrationResult> first = aHostStarts(own);
        List<FlywayModuleMigrationRunner.ModuleMigrationResult> second = aHostStarts(own);

        // An adopted table's history starts with a baseline at V1, which names its Owner; the platform creates every
        // other table, whose history starts below V1.
        Map<String, String> adopted = new TreeMap<>();
        for (String history : jdbc.queryForList("SELECT tablename::text FROM pg_tables WHERE schemaname = ?"
                + " AND tablename LIKE 'brix\\_msg\\_history\\_%'", String.class, own)) {
            String start = jdbc.queryForObject("SELECT version || ' ' || type || ' ' || description FROM " + own + "."
                + history + " ORDER BY installed_rank LIMIT 1", String.class);
            if (!start.startsWith("0 BASELINE ")) {
                adopted.put(history, start);
            }
        }
        assertEquals(Map.of(
            "brix_msg_history_platform_tenant_outbox", "1 BASELINE adopted from the migrations of platform-tenant",
            "brix_msg_history_platform_tenant_inbox", "1 BASELINE adopted from the migrations of platform-tenant",
            "brix_msg_history_platform_identity_outbox", "1 BASELINE adopted from the migrations of platform-identity",
            "brix_msg_history_platform_identity_inbox", "1 BASELINE adopted from the migrations of platform-identity",
            "brix_msg_history_platform_audit_inbox", "1 BASELINE adopted from the migrations of platform-audit"),
            adopted);
        assertEquals(List.of("platform-audit", "platform-auth", "platform-identity", "platform-tenant"),
            first.stream().map(FlywayModuleMigrationRunner.ModuleMigrationResult::module)
                .filter(module -> !module.contains(":")).toList(), "the modules' own migrations ran first");
        assertEquals(List.of(), second.stream()
            .filter(result -> result.migrationsApplied() != 0)
            .map(FlywayModuleMigrationRunner.ModuleMigrationResult::module)
            .toList(), "a second start changes nothing");
    }

    @Test
    void aDatabaseOfAnEarlierReleaseGoesOnWhereAMigrationStoppedTheHost() throws Exception {
        // Convergence list point 45s-1: an earlier host named the modules in its settings, in this order. Their schema
        // histories are the ones the manifests name. platform-tenant's goes last, so the others are done when it stops.
        String own = schema();
        for (Module module : List.of(AUTH, MODULES.get(1), MODULES.get(2), MODULES.get(0))) {
            flyway(module, own, module.before()).migrate();
        }
        String outbox = own + ".platform_tenant_outbox";
        olderRow(outbox, "global", NEVER_WRITTEN.get("global"));

        FlywayModuleMigrationException stopped =
            assertThrows(FlywayModuleMigrationException.class, () -> aHostStarts(own));

        assertTrue(stopped.getMessage().contains("module 'platform-tenant'")
            && stopped.getMessage().contains("the first: global"), stopped.getMessage());
        assertEquals(List.of(version(8), version(14), version(7), version(3)),
            List.of(reached(AUTH, own), reached(MODULES.get(1), own), reached(MODULES.get(2), own),
                reached(MODULES.get(0), own)));

        jdbc.update("DELETE FROM " + outbox + " WHERE message_id = 'global'");
        int left = flyway(MODULES.get(0), own, null).info().pending().length;

        assertEquals(List.of("platform-audit 0", "platform-auth 0", "platform-identity 0", "platform-tenant " + left),
            aHostStarts(own).stream().filter(result -> !result.module().contains(":"))
                .map(result -> result.module() + " " + result.migrationsApplied()).toList());
    }

    @Test
    void aHostOfTheVersionBeforeStartsOnTheDatabaseOfThisOne(@TempDir Path before) throws Exception {
        // Root BRX-RS-HOST-013, convergence list point 45q-4: it finds migrations noted that it does not have, and
        // runs nothing.
        String own = schema();
        jdbc.execute("CREATE SCHEMA " + own);
        aHostStarts(own);
        Path manifest = before.resolve("META-INF/brix/plugin-manifest.yaml");
        Files.createDirectories(manifest.getParent());
        Files.copy(resourcesOf("platform-auth").resolve("META-INF/brix/plugin-manifest.yaml"), manifest);
        Path scripts = Files.createDirectories(before.resolve("db/migration/platform-auth"));
        try (Stream<Path> all = Files.list(AUTH.location())) {
            for (Path script : all.filter(script -> script.getFileName().toString().matches("V[1-5]__.*")).toList()) {
                Files.copy(script, scripts.resolve(script.getFileName()));
            }
        }

        List<FlywayModuleMigrationRunner.ModuleMigrationResult> started = aHostStarts(own, List.of(before));

        assertEquals(List.of("platform-auth 0"),
            started.stream().map(result -> result.module() + " " + result.migrationsApplied()).toList());
        assertEquals(version(8), reached(AUTH, own));
    }

    /** The migrations of a host with the four platform modules on its class path, in this schema. */
    private List<FlywayModuleMigrationRunner.ModuleMigrationResult> aHostStarts(String schema) throws IOException {
        List<Path> resources = new ArrayList<>();
        for (String module : List.of("platform-auth", "platform-identity", "platform-audit/platform-audit-server",
                "platform-tenant")) {
            resources.add(resourcesOf(module));
        }
        return aHostStarts(schema, resources);
    }

    private static Path resourcesOf(String module) {
        return repository().resolve("packages/@brix/platform-commons/packages/server").resolve(module)
            .resolve("src/main/resources");
    }

    private List<FlywayModuleMigrationRunner.ModuleMigrationResult> aHostStarts(String schema, List<Path> classPath)
            throws IOException {
        List<java.net.URL> resources = new ArrayList<>();
        for (Path directory : classPath) {
            resources.add(directory.toUri().toURL());
        }
        ClassLoader previous = Thread.currentThread().getContextClassLoader();
        try (URLClassLoader modules = new URLClassLoader(resources.toArray(java.net.URL[]::new),
                getClass().getClassLoader())) {
            Thread.currentThread().setContextClassLoader(modules);
            return new FlywayModuleMigrationRunner(new DriverManagerDataSource(URL + (URL.contains("?") ? "&" : "?")
                + "currentSchema=" + schema, System.getenv("BRIX_P0_POSTGRES_USER"),
                System.getenv("BRIX_P0_POSTGRES_PASSWORD"))).getResults();
        } finally {
            Thread.currentThread().setContextClassLoader(previous);
        }
    }

    private MigrationVersion reached(Module module, String schema) {
        return flyway(module, schema, null).info().current().getVersion();
    }

    @Test
    void theOlderCommandKeyTableOfPlatformTenantIsGone() {
        // 45n-3 review P5: it has the name of the platform's command key table, so once platform-tenant provides a
        // command the runner would adopt it, and its key and columns are not the platform's.
        String own = schema();

        flyway(MODULES.get(0), own, null).migrate();

        assertNull(jdbc.queryForObject("SELECT to_regclass(?)::text", String.class,
            own + "." + CanonicalMessagingTables.commandIdempotencyOf("platform_tenant")));
    }

    @Test
    void aRowTheRuntimeNeverWritesStopsTheMigrationUntilItIsGone() {
        for (Module module : MODULES.subList(0, 2)) {
            String own = schema();
            flyway(module, own, module.before()).migrate();
            String outbox = own + "." + CanonicalMessagingTables.outboxOf(module.storageId());
            olderRow(outbox, "kept", "'TENANT', 7, 'CRITICAL'");

            for (Map.Entry<String, String> row : NEVER_WRITTEN.entrySet()) {
                olderRow(outbox, row.getKey(), row.getValue());

                FlywayException stopped = assertThrows(FlywayException.class,
                    () -> flyway(module, own, null).migrate(), row.getKey());

                // It names the row, and changes nothing.
                String message = sqlFailure(stopped).getMessage();
                assertTrue(message.contains("the first: " + row.getKey()), message);
                assertEquals(version(module.before()), flyway(module, own, null).info().current().getVersion(),
                    row.getKey());
                assertEquals("'PENDING'::character varying", jdbc.queryForObject("SELECT column_default"
                    + " FROM information_schema.columns"
                    + " WHERE table_schema = ? AND table_name = ? AND column_name = 'status'",
                    String.class, own, CanonicalMessagingTables.outboxOf(module.storageId())), row.getKey());
                jdbc.update("DELETE FROM " + outbox + " WHERE message_id = ?", row.getKey());
            }
            flyway(module, own, module.after()).migrate();
            String platform = schema();
            createdByThePlatform(platform, CanonicalMessagingTables.Kind.OUTBOX, module.storageId());

            assertEquals(version(module.after()), flyway(module, own, null).info().current().getVersion());
            assertEquals(List.of("kept"), jdbc.queryForList("SELECT message_id FROM " + outbox, String.class));
            assertEquals(shape(platform, CanonicalMessagingTables.outboxOf(module.storageId())),
                shape(own, CanonicalMessagingTables.outboxOf(module.storageId())));
        }
    }

    @Test
    void eachMigrationTakesOneTablesLockAndWaitsForItAtMostTenSeconds() throws Exception {
        // While a migration waits for its table's lock, the messages of hosts still running queue behind it, so it
        // waits no longer than 10 seconds, stops, and runs at the next start. It takes no other table's lock: holding
        // one while it waited for another, it could deadlock with a delivery, which writes the inbox, then the outbox,
        // or with a backup, which locks every table in an order of its own.
        for (Module module : Stream.concat(MODULES.stream(), Stream.of(AUTH)).toList()) {
            String own = schema();
            flyway(module, own, module.before()).migrate();
            for (int taken = 0; taken < module.tables().size(); taken++) {
                String table = module.tables().get(taken);
                int version = module.before() + taken + 1;

                // A host still running reads the table in a transaction that stays open.
                try (Connection reader = dataSource.getConnection(); Statement read = reader.createStatement()) {
                    read.execute(ENDED_AFTER_A_MINUTE);
                    reader.setAutoCommit(false);
                    read.execute("SELECT COUNT(*) FROM " + own + "." + table);
                    long started = System.nanoTime();

                    FlywayException stopped = assertThrows(FlywayException.class,
                        () -> flyway(module, own, version).migrate(), table);

                    Duration waited = Duration.ofNanos(System.nanoTime() - started);
                    assertEquals("55P03", sqlFailure(stopped).getSQLState(), stopped.getMessage());
                    assertTrue(waited.compareTo(Duration.ofSeconds(9)) >= 0
                        && waited.compareTo(Duration.ofSeconds(60)) < 0, table + " waited " + waited);
                    reader.rollback();
                }
                // Every other table of the module is held so that no statement of any kind can use it.
                try (Connection holder = dataSource.getConnection(); Statement hold = holder.createStatement()) {
                    hold.execute(ENDED_AFTER_A_MINUTE);
                    holder.setAutoCommit(false);
                    hold.execute("LOCK TABLE " + String.join(", ", others(own, table)) + " IN ACCESS EXCLUSIVE MODE");

                    flyway(module, own, version).migrate();

                    holder.rollback();
                }
                assertEquals(version(version), flyway(module, own, null).info().current().getVersion(), table);
            }
        }
    }

    private String schema() {
        String schema = "k45o_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        schemas.add(schema);
        return schema;
    }

    private Flyway flyway(Module module, String schema, Integer target) {
        FluentConfiguration configuration = Flyway.configure()
            .dataSource(dataSource)
            .schemas(schema)
            .locations("filesystem:" + module.location())
            .table("flyway_schema_history_" + module.storageId())
            .baselineOnMigrate(true)
            .baselineVersion("0");
        if (target != null) {
            configuration.target(String.valueOf(target));
        }
        return configuration.load();
    }

    private void createdByThePlatform(String schema, CanonicalMessagingTables.Kind kind, String storageId) {
        Flyway.configure()
            .dataSource(dataSource)
            .schemas(schema)
            .locations("classpath:" + kind.migrations())
            .table("brix_msg_history_" + kind.part().replace('-', '_'))
            .placeholderPrefix("{{")
            .placeholderSuffix("}}")
            .placeholders(Map.of("storageId", storageId))
            .baselineOnMigrate(true)
            .baselineVersion("0")
            .target("1")
            .load()
            .migrate();
    }

    /** Inserts a row as the older outbox took it, which filled in the kind, the version, the status and the times. */
    private void olderRow(String outbox, String id, String scopeTenantAndReliability) {
        jdbc.update("INSERT INTO " + outbox + " (message_id, event_id, message_type, event_type, partition_key,"
            + " payload, correlation_id, scope, tenant_id, reliability) VALUES"
            + " ('" + id + "', '" + id + "', 'Seen', 'Seen', 'k', '{}', 'c', " + scopeTenantAndReliability + ")");
    }

    /**
     * The table's columns, constraints, indexes and comments as PostgreSQL describes them, without the schema, in
     * order.
     */
    private List<String> shape(String schema, String table) {
        String name = schema + "." + table;
        return jdbc.queryForList("""
            SELECT line FROM (
                SELECT 'column ' || a.attname || ' ' || format_type(a.atttypid, a.atttypmod)
                       || CASE WHEN a.attnotnull THEN ' not null' ELSE '' END
                       || coalesce(' default ' || pg_get_expr(d.adbin, d.adrelid), '')
                       || CASE a.attidentity WHEN 'a' THEN ' generated always as identity'
                                             WHEN 'd' THEN ' generated by default as identity' ELSE '' END AS line
                  FROM pg_attribute a
                  LEFT JOIN pg_attrdef d ON d.adrelid = a.attrelid AND d.adnum = a.attnum
                 WHERE a.attrelid = to_regclass(?) AND a.attnum > 0 AND NOT a.attisdropped
                UNION ALL
                SELECT 'constraint ' || conname || ' ' || pg_get_constraintdef(oid)
                  FROM pg_constraint
                 WHERE conrelid = to_regclass(?)
                UNION ALL
                SELECT 'index ' || c.relname || ' ' || replace(pg_get_indexdef(i.indexrelid), ?, '')
                  FROM pg_index i
                  JOIN pg_class c ON c.oid = i.indexrelid
                 WHERE i.indrelid = to_regclass(?)
                UNION ALL
                SELECT 'comment ' || coalesce(a.attname || ' ', '') || d.description
                  FROM pg_description d
                  LEFT JOIN pg_attribute a ON a.attrelid = d.objoid AND a.attnum = d.objsubid
                 WHERE d.classoid = 'pg_class'::regclass AND d.objoid = to_regclass(?)
            ) shape
            ORDER BY line
            """, String.class, name, name, schema + ".", name, name);
    }

    /** The table's columns in their order. */
    private List<String> columns(String schema, String table) {
        return jdbc.queryForList("SELECT attname::text FROM pg_attribute"
            + " WHERE attrelid = to_regclass(?) AND attnum > 0 AND NOT attisdropped ORDER BY attnum",
            String.class, schema + "." + table);
    }

    /** The schema's tables other than the one named and the migrations' history. */
    private List<String> others(String schema, String table) {
        return jdbc.queryForList("SELECT schemaname || '.' || tablename FROM pg_tables"
            + " WHERE schemaname = ? AND tablename <> ? AND tablename NOT LIKE 'flyway%'",
            String.class, schema, table);
    }

    private static MigrationVersion version(int version) {
        return MigrationVersion.fromVersion(String.valueOf(version));
    }

    private static SQLException sqlFailure(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql) {
                return sql;
            }
        }
        throw new AssertionError("No SQL failure in " + failure, failure);
    }

    private static Path repository() {
        for (Path current = Path.of("").toAbsolutePath(); current != null; current = current.getParent()) {
            if (Files.isDirectory(current.resolve("packages/@brix/platform-commons"))) {
                return current;
            }
        }
        throw new IllegalStateException("Cannot find the repository from " + Path.of("").toAbsolutePath());
    }

    /**
     * A platform module, and its migrations that change or drop a table it has.
     *
     * @param migrations its migration directory under {@code packages/@brix/platform-commons/packages/server}
     * @param storageId its {@code data.storageId}
     * @param before the version before the migrations of point 45o-1, or of point 45q-4
     * @param tables the table each of those migrations takes, in their order, the first at {@code before + 1}
     */
    private record Module(String migrations, String storageId, int before, List<String> tables) {

        Path location() {
            return repository().resolve("packages/@brix/platform-commons/packages/server").resolve(migrations);
        }

        int after() {
            return before + tables.size();
        }

        /** Its messaging tables. */
        List<CanonicalMessagingTables.Kind> kinds() {
            return Stream.of(CanonicalMessagingTables.Kind.OUTBOX, CanonicalMessagingTables.Kind.INBOX)
                .filter(kind -> tables.contains(kind.tableOf(storageId)))
                .toList();
        }
    }
}
