/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

/**
 * The command that holds a key always names the fingerprint of its payload (root BRX-RS-MESSAGE-014 item 2;
 * convergence list point 45n-3): no key is held without one, so no later command reads as a duplicate of content
 * nobody knows.
 */
class OwnerCommandIdempotencyTest {

    private static final String FINGERPRINT = "a".repeat(64);

    @Test
    void aHolderNamesItsCommandAndTheFingerprintOfItsPayload() {
        assertEquals(FINGERPRINT, new OwnerCommandIdempotency.Holder("c-1", FINGERPRINT).fingerprint());
        assertThrows(NullPointerException.class, () -> new OwnerCommandIdempotency.Holder("c-1", null));
        assertThrows(NullPointerException.class, () -> new OwnerCommandIdempotency.Holder(null, FINGERPRINT));
    }

    @Test
    void aStoreThatDoesNotTellWhoHoldsAKeySaysSo() {
        // An empty answer means that no command holds the key, so a store that cannot tell does not answer empty.
        OwnerCommandIdempotency store = (ownerId, handlerId, message, scope, key, fingerprint) -> false;

        assertThrows(UnsupportedOperationException.class, () -> store.holder("app-stock", "reserve-stock.v1",
            "app-orders|platform|ReserveStock", "order-7"));
    }
}
