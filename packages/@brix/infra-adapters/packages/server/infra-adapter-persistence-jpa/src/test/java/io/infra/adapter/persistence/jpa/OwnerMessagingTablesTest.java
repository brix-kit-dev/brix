/*
 * Copyright 2026 Brix Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.persistence.jpa;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Map;

import org.junit.jupiter.api.Test;

import io.runtime.manifest.loader.PluginManifestLoader;

/** The tables no entity may map, of an owner that does not use them all (convergence list point 45r-3). */
class OwnerMessagingTablesTest {

    @Test
    void everyNameThatThePlatformDerivesFromAStorageIdIsKept() {
        assertEquals(
            Map.of(
                "test_owner_outbox", "test-owner",
                "test_owner_inbox", "test-owner",
                "test_owner_command_idempotency", "test-owner",
                "test_owner_command_outcome", "test-owner",
                "test_owner_task_run", "test-owner",
                "test_owner_endpoint_idempotency", "test-owner"),
            new OwnerDirectory(getClass().getClassLoader(), new PluginManifestLoader()).messagingTables());
    }
}
