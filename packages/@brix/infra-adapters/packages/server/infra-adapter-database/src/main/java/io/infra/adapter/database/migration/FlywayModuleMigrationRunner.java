/*
 * Copyright 2026 Brix Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.infra.adapter.database.migration;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import javax.sql.DataSource;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.output.MigrateResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.datasource.DelegatingDataSource;

import io.runtime.manifest.loader.PluginManifestLoader;
import io.runtime.manifest.model.PluginManifest;
import io.runtime.manifest.validation.PluginManifestValidator;
import io.runtime.orchestrator.outbox.CanonicalMessagingTables;

/**
 * Runs the migrations of every plugin and platform module on the class path when the host starts, before Hibernate
 * looks at the schema (root BRX-RS-DATA-031). First each Owner's own, which its manifest names under {@code data};
 * then the platform's, which create and evolve the messaging tables the manifests need (Kafka design §14 K19). Both go
 * by plugin id, and each Owner and each messaging table has a schema history of its own, so that their version numbers
 * are independent.
 *
 * <p>Flyway checks every script that ran before, and refuses one below the version it has reached. A migration that
 * fails stops the host, whether the host requires the module or not: the check of an Owner's tables at start would
 * notice a missing table or column, and no more than that. What ran before it stays, and once the cause is gone the
 * next start goes on from there.</p>
 *
 * <p>A migration may take as long as it needs: building an index on a large table can stay without an answer for longer
 * than the host waits for one otherwise ({@code SilentDatabaseDetection}).</p>
 *
 * @author Brix Platform Authors
 * @since 3.1.0
 * @see FlywayModuleMigrationAutoConfiguration
 */
public class FlywayModuleMigrationRunner {

    private static final Logger log = LoggerFactory.getLogger(FlywayModuleMigrationRunner.class);

    /** An Owner's schema history table is this and its {@code data.storageId}; another name would start it anew. */
    private static final String HISTORY_PREFIX = "flyway_schema_history_";

    /**
     * The messaging tables platform modules created with migrations of their own, before the platform created such
     * tables, by Owner. Their Owners' own migrations, which run first, give them the platform's form (convergence
     * list point 45o-1), and the platform adopts them at its V1. It creates every other messaging table itself, and
     * refuses one that is there without the history of its migrations (root BRX-RS-MESSAGE-023, MESSAGE-026;
     * convergence list point 45o-2).
     */
    static final Map<String, Set<String>> OLDER_TABLES = Map.of(
        "platform-tenant", Set.of("platform_tenant_outbox", "platform_tenant_inbox"),
        "platform-identity", Set.of("platform_identity_outbox", "platform_identity_inbox"),
        "platform-audit", Set.of("platform_audit_inbox"));

    private final DataSource dataSource;
    private final List<ModuleMigrationResult> results;

    /**
     * Runs the migrations.
     *
     * @param dataSource the database of the host, which all modules share
     * @throws FlywayModuleMigrationException when a migration fails
     */
    public FlywayModuleMigrationRunner(DataSource dataSource) {
        this.dataSource = new WithoutReadLimit(dataSource);
        this.results = migrateAll();
    }

    /**
     * Returns what each module's and each messaging table's migrations did.
     *
     * @return the results, in the order they ran
     */
    public List<ModuleMigrationResult> getResults() {
        return results;
    }

    private List<ModuleMigrationResult> migrateAll() {
        ClassLoader classLoader = Thread.currentThread().getContextClassLoader();
        List<Migration> owners = ownerMigrations(classLoader);
        long start = System.currentTimeMillis();
        List<ModuleMigrationResult> done = new ArrayList<>();
        for (Migration migration : owners) {
            done.add(migrateOwner(migration));
        }
        // After the Owners' own migrations, which created the older tables of three platform modules (OLDER_TABLES).
        List<MessagingMigration> messaging = messagingOn(messagingMigrations(classLoader));
        for (MessagingMigration migration : messaging) {
            done.add(migrateMessaging(migration));
        }
        log.info("[Flyway] Multi-module migration completed in {}ms: {} modules, {} messaging tables",
            System.currentTimeMillis() - start, owners.size(), messaging.size());
        return List.copyOf(done);
    }

    /**
     * Returns the canonical messaging tables the plugin manifests on the class path need: an outbox for
     * {@code data.outbox}, an inbox for {@code data.inbox}, a command idempotency table and a command outcome table for
     * a provided command (root BRX-RS-MESSAGE-023, MESSAGE-026; Kafka design §14 K19; standard-link plan point 7), a
     * task-run table for a provided task (standard-link plan L6.4). Each has its own schema history table,
     * {@code brix_msg_history_<storageId>_<outbox|inbox|idempotency|command_outcome|task_run|endpoint_keys>}, two of
     * them shortened for a long storage id ({@link MessagingMigration#history()}).
     *
     * @param classLoader where to look for manifests
     * @return the messaging migrations, by plugin id and table
     */
    static List<MessagingMigration> messagingMigrations(ClassLoader classLoader) {
        PluginManifestLoader loader = new PluginManifestLoader();
        Map<String, MessagingMigration> declared = new TreeMap<>();
        try {
            for (URL resource : Collections.list(classLoader.getResources(PluginManifestValidator.ACTIVE_MANIFEST_RESOURCE))) {
                PluginManifest manifest;
                try (InputStream input = resource.openStream()) {
                    manifest = loader.load(input);
                }
                PluginManifest.DataSection data = manifest.getData();
                if (data == null) {
                    continue;
                }
                String pluginId = manifest.getMetadata().getPluginId();
                List<CanonicalMessagingTables.Kind> kinds = new ArrayList<>();
                if (data.getOutbox() != null && !data.getOutbox().isBlank()) {
                    kinds.add(CanonicalMessagingTables.Kind.OUTBOX);
                }
                if (data.getInbox() != null && !data.getInbox().isBlank()) {
                    kinds.add(CanonicalMessagingTables.Kind.INBOX);
                }
                if (manifest.getCommands() != null && !manifest.getCommands().getProvides().isEmpty()) {
                    kinds.add(CanonicalMessagingTables.Kind.COMMAND_IDEMPOTENCY);
                    kinds.add(CanonicalMessagingTables.Kind.COMMAND_OUTCOME);
                }
                if (manifest.getTasks() != null && !manifest.getTasks().getProvides().isEmpty()) {
                    kinds.add(CanonicalMessagingTables.Kind.TASK_RUN);
                }
                if (manifest.keepsEndpointResults()) {
                    kinds.add(CanonicalMessagingTables.Kind.ENDPOINT_IDEMPOTENCY);
                }
                for (CanonicalMessagingTables.Kind kind : kinds) {
                    MessagingMigration migration = new MessagingMigration(pluginId, data.getStorageId(), kind);
                    declared.put(pluginId + "|" + kind.ordinal(), migration);
                }
            }
        } catch (IOException e) {
            throw new FlywayModuleMigrationException("Failed to read the plugin manifests for their messaging tables", e);
        }
        return new ArrayList<>(declared.values());
    }

    /**
     * One Owner's canonical messaging table, created and evolved by the platform's migrations.
     *
     * @param pluginId the Owner
     * @param storageId its {@code data.storageId}
     * @param kind which table
     */
    record MessagingMigration(String pluginId, String storageId, CanonicalMessagingTables.Kind kind) {

        /** The table, such as {@code shop_outbox}. */
        String table() {
            return kind.tableOf(storageId);
        }

        /** Whether it is one of the older tables the platform adopts ({@link #OLDER_TABLES}). */
        boolean older() {
            return OLDER_TABLES.getOrDefault(pluginId, Set.of()).contains(table());
        }

        /** The Flyway location of the table's migrations. */
        String location() {
            return "classpath:" + kind.migrations();
        }

        /** The schema history table of the table's migrations. */
        String history() {
            String name = "brix_msg_history_" + storageId + "_";
            return switch (kind) {
                case OUTBOX -> name + "outbox";
                case INBOX -> name + "inbox";
                case COMMAND_IDEMPOTENCY -> name + "idempotency";
                case COMMAND_OUTCOME -> fitting(name + "command_outcome", name + "cmd_outcome");
                case TASK_RUN -> name + "task_run";
                case ENDPOINT_IDEMPOTENCY -> fitting(name + "endpoint_keys", name + "endpt_keys");
            };
        }

        /**
         * The name, or the short one when it is too long. Flyway calls the table's key {@code <name>_pk} and its index
         * {@code <name>_s_idx}, and PostgreSQL cuts a name after 63 characters: beyond 61 both would be the same, and
         * the table could not be created. A table that is there keeps its name, which would otherwise start it anew.
         */
        private static String fitting(String name, String shortName) {
            return name.length() <= 61 ? name : shortName;
        }
    }

    /** The messaging migrations, on a database the platform has them for: PostgreSQL, the reference DCP. */
    private List<MessagingMigration> messagingOn(List<MessagingMigration> messaging) {
        if (messaging.isEmpty()) {
            return messaging;
        }
        String product;
        try (Connection connection = dataSource.getConnection()) {
            product = connection.getMetaData().getDatabaseProductName();
        } catch (SQLException e) {
            throw new FlywayModuleMigrationException("Cannot tell which database holds the messaging tables: "
                + e.getMessage(), e);
        }
        if (!"PostgreSQL".equalsIgnoreCase(product)) {
            log.warn("[Flyway] The platform has messaging table migrations for PostgreSQL only, not {}; the Owners {}"
                + " must bring their own, and the runtime refuses an Owner without them",
                product, messaging.stream().map(MessagingMigration::pluginId).distinct().toList());
            return List.of();
        }
        return messaging;
    }

    private ModuleMigrationResult migrateMessaging(MessagingMigration migration) {
        String module = migration.pluginId() + ":" + migration.kind().part();
        long start = System.currentTimeMillis();
        try {
            // Flyway commits a table's history before the table's V1 creates it. Looking at the table first, then at
            // its history, a host never takes a table another host is creating for one without a history.
            boolean adopt = tableExists(migration.table()) && !tableExists(migration.history());
            if (adopt && !migration.older()) {
                throw new IllegalStateException("The table " + migration.table() + " is there without its migration"
                    + " history " + migration.history() + ": the platform's migrations did not create it, or its"
                    + " history was lost. The platform creates the messaging tables of '" + migration.pluginId()
                    + "' itself, named after its storage id '" + migration.storageId() + "' (root"
                    + " BRX-RS-MESSAGE-023, MESSAGE-026), and adopts only the older tables of "
                    + String.join(", ", new TreeSet<>(OLDER_TABLES.keySet())) + ". If the platform created it and"
                    + " its history was lost, restore its history from a backup. Otherwise copy its rows elsewhere if"
                    + " they are needed, drop it and start again: the platform then creates it, and the rows can be"
                    + " copied back.");
            }
            // A new history starts below V1, so V1 creates the table. An older table starts its history at V1: its
            // Owner's own migrations created it and gave it the platform's form; later platform versions migrate it
            // from there.
            Flyway flyway = Flyway.configure()
                    .dataSource(dataSource)
                    .locations(migration.location())
                    .table(migration.history())
                    .placeholderPrefix("{{")
                    .placeholderSuffix("}}")
                    .placeholders(Map.of("storageId", migration.storageId()))
                    .baselineOnMigrate(true)
                    .baselineVersion(adopt ? "1" : "0")
                    .baselineDescription(adopt ? "adopted from the migrations of " + migration.pluginId()
                        : "platform messaging migrations")
                    .load();
            if (adopt) {
                log.info("[Flyway] Adopting {} of '{}' at the platform schema v1", migration.table(),
                    migration.pluginId());
            }
            MigrateResult migrateResult = flyway.migrate();
            MigrationInfo current = flyway.info().current();
            String currentVersion = current != null ? current.getVersion().toString() : "none";
            log.info("[Flyway] Messaging table {} of '{}' is at version {} ({} migrations applied in {}ms), history {}",
                migration.table(), migration.pluginId(), currentVersion, migrateResult.migrationsExecuted,
                System.currentTimeMillis() - start, migration.history());
            return new ModuleMigrationResult(module, migrateResult.migrationsExecuted, currentVersion);
        } catch (Exception e) {
            throw new FlywayModuleMigrationException("Migration failed for the " + migration.kind().part() + " of '"
                + migration.pluginId() + "': " + e.getMessage(), e);
        }
    }

    private boolean tableExists(String table) throws SQLException {
        try (Connection connection = dataSource.getConnection()) {
            DatabaseMetaData metaData = connection.getMetaData();
            String escape = metaData.getSearchStringEscape();
            try (ResultSet tables = metaData.getTables(connection.getCatalog(), exactly(connection.getSchema(), escape),
                    exactly(table, escape), new String[] {"TABLE"})) {
                return tables.next();
            }
        }
    }

    /**
     * The pattern with which {@link DatabaseMetaData#getTables} matches only this name. In its patterns '_' stands for
     * any one character and '%' for any characters: {@code ab_c_outbox} alone would also match the table
     * {@code abxc_outbox}.
     */
    static String exactly(String name, String escape) {
        if (name == null || escape == null || escape.isEmpty()) {
            return name;
        }
        return name.replace(escape, escape + escape).replace("_", escape + "_").replace("%", escape + "%");
    }

    /**
     * Returns the Owners' own migrations: each manifest's {@code data.migrationLocation}, with the schema history table
     * {@code flyway_schema_history_<data.storageId>}.
     *
     * @param classLoader where to look for manifests
     * @return the migrations, by plugin id
     * @throws FlywayModuleMigrationException when two Owners have one storage id, or an Owner's location takes in
     *     scripts that are not its own
     */
    static List<Migration> ownerMigrations(ClassLoader classLoader) {
        PluginManifestLoader loader = new PluginManifestLoader();
        Map<String, Migration> declared = new TreeMap<>();
        try {
            for (URL resource : Collections.list(classLoader.getResources(PluginManifestValidator.ACTIVE_MANIFEST_RESOURCE))) {
                PluginManifest manifest;
                try (InputStream input = resource.openStream()) {
                    manifest = loader.load(input);
                }
                PluginManifest.DataSection data = manifest.getData();
                if (data == null) {
                    continue;
                }
                String pluginId = manifest.getMetadata().getPluginId();
                declared.put(pluginId, new Migration(pluginId, location(data.getMigrationLocation()),
                    HISTORY_PREFIX + data.getStorageId()));
            }
        } catch (IOException e) {
            throw new FlywayModuleMigrationException("Failed to read the plugin manifests for their migrations", e);
        }
        requireApart(declared.values());
        return new ArrayList<>(declared.values());
    }

    /**
     * Refuses two Owners with one {@code data.storageId}, whose tables and schema history would be the same ones (root
     * BRX-RS-MESSAGE-023), and an Owner whose location takes in scripts that are not its own. Flyway reads every
     * directory below a location, and each script belongs to one schema history: {@code db/migration} would take in
     * every module's scripts, and {@code /} the platform's as well.
     */
    private static void requireApart(Collection<Migration> owners) {
        List<Migration> all = new ArrayList<>(owners);
        all.add(new Migration("the platform", "classpath:" + CanonicalMessagingTables.MIGRATIONS, ""));
        for (Migration owner : owners) {
            for (Migration other : all) {
                if (other != owner && other.table().equals(owner.table())) {
                    throw new FlywayModuleMigrationException("The data.storageId '"
                        + owner.table().substring(HISTORY_PREFIX.length()) + "' is declared by both '" + owner.module()
                        + "' and '" + other.module() + "': their tables would have the same names. Give the plugin that"
                        + " has no data yet another storage id", null);
                }
                if (other != owner && directory(other.location()).startsWith(directory(owner.location()))) {
                    throw new FlywayModuleMigrationException("The data.migrationLocation of '" + owner.module() + "', "
                        + owner.location() + ", takes in the scripts of '" + other.module() + "' in " + other.location()
                        + ": Flyway reads every directory below a location. Name a directory that only '"
                        + owner.module() + "' keeps scripts in", null);
                }
            }
        }
    }

    /** The directory a location names, up to a wildcard, with a slash at its end; empty for the whole class path. */
    private static String directory(String location) {
        String path = location.substring(location.indexOf(':') + 1).replaceFirst("[^/]*[*?].*", "")
            .replaceFirst("^/+", "");
        return path.isEmpty() || path.endsWith("/") ? path : path + "/";
    }

    private static String location(String location) {
        String trimmed = location.endsWith("/") ? location.substring(0, location.length() - 1) : location;
        return trimmed.startsWith("classpath:") || trimmed.startsWith("filesystem:") ? trimmed : "classpath:" + trimmed;
    }

    /**
     * One module's migrations.
     *
     * @param module module or plugin id, for the logs
     * @param location Flyway location
     * @param table schema history table
     */
    record Migration(String module, String location, String table) {
    }

    private ModuleMigrationResult migrateOwner(Migration migration) {
        long start = System.currentTimeMillis();
        try {
            // All Owners share one schema, which is not empty when the second one's history starts: below V1.
            Flyway flyway = Flyway.configure()
                    .dataSource(dataSource)
                    .locations(migration.location())
                    .failOnMissingLocations(true)
                    .table(migration.table())
                    .baselineOnMigrate(true)
                    .baselineVersion("0")
                    .load();
            MigrateResult migrateResult = flyway.migrate();
            MigrationInfo current = flyway.info().current();
            String currentVersion = current != null ? current.getVersion().toString() : "none";
            log.info("[Flyway] Module '{}' migration completed in {}ms — {} migrations applied, current version: {},"
                + " table: {}", migration.module(), System.currentTimeMillis() - start,
                migrateResult.migrationsExecuted, currentVersion, migration.table());
            return new ModuleMigrationResult(migration.module(), migrateResult.migrationsExecuted, currentVersion);
        } catch (Exception e) {
            throw new FlywayModuleMigrationException("Migration failed for module '" + migration.module() + "': "
                + e.getMessage(), e);
        }
    }

    /** The host's connections, which wait for an answer for as long as it takes. The pool sets its limit again after use. */
    private static final class WithoutReadLimit extends DelegatingDataSource {

        WithoutReadLimit(DataSource pool) {
            super(pool);
        }

        @Override
        public Connection getConnection() throws SQLException {
            Connection connection = super.getConnection();
            try {
                if (connection.getNetworkTimeout() != 0) {
                    connection.setNetworkTimeout(Runnable::run, 0);
                }
                return connection;
            } catch (SQLException | RuntimeException failure) {
                connection.close();
                throw failure;
            }
        }
    }

    /**
     * What the migrations of one Owner, or of one of its messaging tables, did.
     *
     * @param module the plugin id, or {@code <plugin id>:<kind of messaging table>}
     * @param migrationsApplied how many ran at this start
     * @param currentVersion the version reached, or {@code none}
     */
    public record ModuleMigrationResult(String module, int migrationsApplied, String currentVersion) {
    }
}
