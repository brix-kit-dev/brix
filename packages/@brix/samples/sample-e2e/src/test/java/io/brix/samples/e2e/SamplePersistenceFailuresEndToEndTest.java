/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.samples.e2e;

import static io.brix.samples.e2e.SampleInfrastructure.JSON;
import static io.brix.samples.e2e.SampleInfrastructure.WAIT;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import tools.jackson.databind.JsonNode;

import io.runtime.orchestrator.bootstrap.RuntimeShellBootstrap;

/**
 * What a caller is answered when PostgreSQL refuses a sample's write (standard-link plan queue item 35, D220, D222): a
 * duplicate is 409 {@code persistence.unique_constraint_violation}, a broken foreign key 500
 * {@code persistence.data_integrity_violation}, and nothing of the refused order is kept.
 *
 * <p>sample-orders' table has neither constraint, so the test adds both to the schema of its own run; the plugin's
 * endpoint is unchanged and runs into them with a real write, at the commit of the call's unit of work.</p>
 */
@SpringBootTest(classes = SampleHost.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
    "spring.jpa.open-in-view=false",
    "brix.capability.required[0]=io.runtime.sdk.capability.EventBusCapability",
    "brix.capability.required[1]=io.runtime.sdk.capability.IdGeneratorCapability",
    "brix.runtime-shell.required-plugins[0]=sample-orders",
    "brix.infra.database.migration.fail-on-error=true",
    "brix.outbox.relay.enabled=true",
    "brix.outbox.relay.persistence.enabled=true",
    "brix.outbox.relay.owner=sample-e2e",
    "brix.outbox.relay.transport=kafka",
    "brix.outbox.relay.poll-delay=100ms",
    // The hard cap of every typed query; a host whose plugins declare queries does not start without it (MESSAGE-005).
    "brix.query.max-deadline=5s",
    // sample-orders' heartbeat is due every two seconds, more often than a host allows by default.
    "brix.tasks.min-interval=1s"
})
@EnabledIfEnvironmentVariable(named = "BRIX_P0_POSTGRES_URL", matches = ".+",
    disabledReason = "needs a throwaway PostgreSQL in BRIX_P0_POSTGRES_URL, _USER and _PASSWORD")
class SamplePersistenceFailuresEndToEndTest {

    private static final SampleInfrastructure INFRASTRUCTURE = new SampleInfrastructure();

    @LocalServerPort
    private int port;

    @Autowired
    private RuntimeShellBootstrap runtime;

    @BeforeAll
    static void startInfrastructure() throws SQLException {
        INFRASTRUCTURE.start();
    }

    @AfterAll
    static void stopInfrastructure() throws SQLException {
        INFRASTRUCTURE.stop();
    }

    @DynamicPropertySource
    static void connections(DynamicPropertyRegistry registry) {
        INFRASTRUCTURE.register(registry);
    }

    @Test
    void aDuplicateIsAConflictAndABrokenForeignKeyAnInternalFailure() throws Exception {
        runtime.start().readyFuture().toCompletableFuture().get(WAIT.toSeconds(), TimeUnit.SECONDS);
        try (Connection connection = INFRASTRUCTURE.connection(); Statement statement = connection.createStatement()) {
            // One order per SKU in a tenant, and only SKUs of a catalogue: two constraints the sample does not have.
            statement.execute("ALTER TABLE sample_orders_order"
                + " ADD CONSTRAINT uk_e2e_one_order_per_sku UNIQUE (tenant_id, sku)");
            statement.execute("CREATE TABLE e2e_catalogue (sku VARCHAR(64) NOT NULL PRIMARY KEY)");
            statement.execute("INSERT INTO e2e_catalogue (sku) VALUES ('sku-listed')");
            statement.execute("ALTER TABLE sample_orders_order"
                + " ADD CONSTRAINT fk_e2e_catalogue FOREIGN KEY (sku) REFERENCES e2e_catalogue (sku)");
        }

        HttpResponse<String> placed = SampleInfrastructure.place(port, Map.of("sku", "sku-listed", "quantity", 2));
        assertEquals(201, placed.statusCode(), placed.body());

        HttpResponse<String> duplicate = SampleInfrastructure.place(port, Map.of("sku", "sku-listed", "quantity", 3));
        assertEquals(409, duplicate.statusCode(), duplicate.body());
        assertEquals("persistence.unique_constraint_violation", errorCode(duplicate));

        HttpResponse<String> unlisted = SampleInfrastructure.place(port, Map.of("sku", "sku-unlisted", "quantity", 1));
        assertEquals(500, unlisted.statusCode(), unlisted.body());
        assertEquals("persistence.data_integrity_violation", errorCode(unlisted));

        assertEquals(1, orders("sku-listed"), "the duplicate rolled back");
        assertEquals(0, orders("sku-unlisted"), "so did the order of a SKU not in the catalogue");
    }

    private static String errorCode(HttpResponse<String> answer) {
        JsonNode body = JSON.readTree(answer.body());
        return body.get("errorCode").asString();
    }

    private static int orders(String sku) throws SQLException {
        try (Connection connection = INFRASTRUCTURE.connection();
             PreparedStatement statement = connection.prepareStatement(
                 "SELECT count(*) FROM sample_orders_order WHERE sku = ?")) {
            statement.setString(1, sku);
            try (ResultSet rows = statement.executeQuery()) {
                rows.next();
                return rows.getInt(1);
            }
        }
    }
}
