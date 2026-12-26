/*
 * Copyright 2026 Brix Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.outbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import io.runtime.orchestrator.outbox.CanonicalOutboxMessage;

/**
 * The relay serves exactly the outboxes the plugin manifests declare (P4 design D12).
 */
class ManifestOutboxStoreRegistryTest {

    @TempDir
    Path roots;

    @Test
    void eachDeclaredOutboxGetsAStore() throws IOException {
        try (URLClassLoader manifests = manifests(Map.of("owner-a", "owner_a_outbox", "owner-b", "owner_b_outbox"))) {
            assertEquals(Map.of("owner-a", "owner_a_outbox", "owner-b", "owner_b_outbox"),
                ManifestOutboxStoreRegistry.outboxes(manifests));

            JdbcDataSource dataSource = new JdbcDataSource();
            dataSource.setURL("jdbc:h2:mem:registry;DB_CLOSE_DELAY=-1");
            JdbcTemplate jdbc = new JdbcTemplate(dataSource);
            createCanonicalOutbox(jdbc, "owner_a_outbox");
            createCanonicalOutbox(jdbc, "owner_b_outbox");
            ManifestOutboxStoreRegistry registry = new ManifestOutboxStoreRegistry(manifests, jdbc,
                new TransactionTemplate(new DataSourceTransactionManager(dataSource)));
            assertEquals(Set.of("owner_a_outbox", "owner_b_outbox"), registry.stores().keySet());
        }
    }

    @Test
    void anOutboxThatDoesNotMatchThePlatformSchemaGetsNoRelay() throws IOException {
        // Kafka design §14 K19: polling a missing or incomplete outbox would only fail, pass after pass.
        try (URLClassLoader manifests = manifests(Map.of("owner-a", "owner_a_outbox", "owner-b", "owner_b_outbox"))) {
            JdbcDataSource dataSource = new JdbcDataSource();
            dataSource.setURL("jdbc:h2:mem:registry_partial;DB_CLOSE_DELAY=-1");
            JdbcTemplate jdbc = new JdbcTemplate(dataSource);
            createCanonicalOutbox(jdbc, "owner_a_outbox");
            ManifestOutboxStoreRegistry registry = new ManifestOutboxStoreRegistry(manifests, jdbc,
                new TransactionTemplate(new DataSourceTransactionManager(dataSource)));
            assertEquals(Set.of("owner_a_outbox"), registry.stores().keySet());
        }
    }

    @Test
    void aRowThatNamesAnotherPluginAsItsProducerIsParked() throws IOException {
        // Standard-link plan item 8 of 22: an outbox holds the messages of the plugin it belongs to, and of no other.
        try (URLClassLoader manifests = manifests(Map.of("owner-a", "owner_a_outbox"))) {
            JdbcDataSource dataSource = new JdbcDataSource();
            dataSource.setURL("jdbc:h2:mem:registry_producer;DB_CLOSE_DELAY=-1");
            JdbcTemplate jdbc = new JdbcTemplate(dataSource);
            createCanonicalOutbox(jdbc, "owner_a_outbox");
            insertCommand(jdbc, "own", "owner-a");
            insertCommand(jdbc, "foreign", "owner-b");
            ManifestOutboxStoreRegistry registry = new ManifestOutboxStoreRegistry(manifests, jdbc,
                new TransactionTemplate(new DataSourceTransactionManager(dataSource)));

            List<CanonicalOutboxMessage> claimed = registry.stores().get("owner_a_outbox")
                .claimDue("relay-a", OffsetDateTime.now(ZoneOffset.UTC), Duration.ofSeconds(30), 10, Set.of());

            assertEquals(List.of("own"), claimed.stream().map(CanonicalOutboxMessage::messageId).toList());
            assertEquals("PARKED OUTBOX_INVALID_ROW", jdbc.queryForObject("SELECT status || ' ' || last_error_code"
                + " FROM owner_a_outbox WHERE message_id = 'foreign'", String.class));
        }
    }

    private static void insertCommand(JdbcTemplate jdbc, String id, String producer) {
        jdbc.update("""
            INSERT INTO owner_a_outbox (message_id, event_id, message_kind, message_type, event_type, schema_version,
                tenant_id, partition_key, payload, reliability, producer_plugin_id, scope, correlation_id, status,
                occurred_at, available_at, attempt_count, created_at)
            VALUES (?, ?, 'COMMAND', 'orders.cancel-order', 'orders.cancel-order', '1.0.0', 42, '42', '{}', 'CRITICAL', ?,
                'TENANT', ?, 'PENDING', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0, CURRENT_TIMESTAMP)
            """, id, id, producer, id);
    }

    static void createCanonicalOutbox(JdbcTemplate jdbc, String table) {
        jdbc.execute("""
            CREATE TABLE %1$s (
                message_id VARCHAR(64) NOT NULL PRIMARY KEY,
                seq BIGINT GENERATED ALWAYS AS IDENTITY UNIQUE,
                event_id VARCHAR(64) NOT NULL,
                message_kind VARCHAR(20) NOT NULL,
                message_type VARCHAR(128) NOT NULL,
                event_type VARCHAR(128) NOT NULL,
                schema_version VARCHAR(16) NOT NULL,
                tenant_id BIGINT,
                partition_key VARCHAR(128) NOT NULL,
                payload VARCHAR(4000) NOT NULL,
                reliability VARCHAR(20) NOT NULL,
                producer_plugin_id VARCHAR(128) NOT NULL,
                scope VARCHAR(20) NOT NULL,
                correlation_id VARCHAR(128) NOT NULL,
                causation_id VARCHAR(128),
                traceparent VARCHAR(128),
                tracestate VARCHAR(512),
                status VARCHAR(20) NOT NULL,
                occurred_at TIMESTAMP WITH TIME ZONE NOT NULL,
                available_at TIMESTAMP WITH TIME ZONE NOT NULL,
                attempt_count INTEGER NOT NULL,
                claim_owner VARCHAR(128),
                claim_until TIMESTAMP WITH TIME ZONE,
                published_at TIMESTAMP WITH TIME ZONE,
                last_error_code VARCHAR(128),
                created_at TIMESTAMP WITH TIME ZONE NOT NULL
            )
            """.formatted(table));
        jdbc.execute("CREATE INDEX %1$s_key ON %1$s (partition_key, seq)".formatted(table));
        jdbc.execute("CREATE INDEX %1$s_due ON %1$s (status, available_at)".formatted(table));
        jdbc.execute("CREATE INDEX %1$s_event ON %1$s (event_id)".formatted(table));
        jdbc.execute("CREATE INDEX %1$s_published ON %1$s (status, published_at)".formatted(table));
    }

    @Test
    void twoOwnersCannotShareAnOutbox() throws IOException {
        // Root BRX-RS-MESSAGE-023: an outbox is named after its owner's storage id, so a shared one is refused.
        try (URLClassLoader manifests = manifests(Map.of("owner-a", "shared_outbox", "owner-b", "shared_outbox"))) {
            assertThrows(RuntimeException.class, () -> ManifestOutboxStoreRegistry.outboxes(manifests));
        }
    }

    private URLClassLoader manifests(Map<String, String> outboxByPlugin) throws IOException {
        URL[] urls = new URL[outboxByPlugin.size()];
        int i = 0;
        for (Map.Entry<String, String> plugin : outboxByPlugin.entrySet()) {
            Path root = roots.resolve(plugin.getKey());
            Path manifest = root.resolve("META-INF/brix/plugin-manifest.yaml");
            Files.createDirectories(manifest.getParent());
            String storage = plugin.getKey().replace('-', '_');
            Files.writeString(manifest, """
                apiVersion: brix.io/v1
                kind: Plugin
                metadata:
                  pluginId: %s
                  name: %s
                  version: 3.2.0
                  displayName: Relay registry test owner
                  vendor: Brix Platform
                  license: Apache-2.0
                runtime:
                  compiledAgainst: 3.2.0
                  supportedRange: ">=3.0.10 <4.0.0"
                modules:
                  - groupId: io.brix
                    artifactId: infra-adapter-outbox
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
                data:
                  storageId: %s
                  migrationLocation: db/migration/outbox-test
                  outbox: %s
                  inbox: %s_inbox
                permissions: []
                config: []
                ui:
                  web:
                    enabled: false
                """.formatted(plugin.getKey(), plugin.getKey(), storage, plugin.getValue(), storage));
            urls[i++] = root.toUri().toURL();
        }
        return new URLClassLoader(urls, null);
    }
}
