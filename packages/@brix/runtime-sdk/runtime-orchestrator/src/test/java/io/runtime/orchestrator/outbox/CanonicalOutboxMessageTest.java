/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.outbox;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

/**
 * A canonical message holds the envelope as the runtime writes it and fills nothing in (root BRX-RS-MESSAGE-021;
 * convergence list point 45n-1, review item M5).
 */
class CanonicalOutboxMessageTest {

    private static final OffsetDateTime OCCURRED_AT = OffsetDateTime.parse("2026-12-21T08:00:00Z");

    @Test
    void aMessageAsTheRuntimeWritesItIsTaken() {
        for (String reliability : List.of("CRITICAL", "STANDARD", "BEST_EFFORT")) {
            assertDoesNotThrow(() -> message("evt-1", "EVENT", reliability, "TENANT", 910001L), reliability);
            assertDoesNotThrow(() -> message("evt-1", "EVENT", reliability, "PLATFORM", null), reliability);
        }
        // A command is STANDARD, and its event id is its command id.
        assertDoesNotThrow(() -> message("cmd-1", "COMMAND", "STANDARD", "TENANT", 910001L));
        assertDoesNotThrow(() -> message("cmd-1", "COMMAND", "STANDARD", "PLATFORM", null));
    }

    @Test
    void aMessageWithoutItsEventIdIsRefused() {
        // The record took the message id for a missing event id.
        for (String eventId : Arrays.asList(null, "", " ")) {
            assertThrows(IllegalArgumentException.class,
                () -> message(eventId, "EVENT", "CRITICAL", "TENANT", 910001L), "event id " + eventId);
        }
    }

    @Test
    void aKindAScopeOrAReliabilityTheRuntimeDoesNotWriteIsRefused() {
        // The deliveries read them in any case, and the relay sent a scope it did not know. The refusal names the
        // field, never the value.
        assertRefused("messageKind", "event", () -> message("evt-1", "event", "CRITICAL", "TENANT", 910001L));
        assertRefused("messageKind", "QUERY", () -> message("evt-1", "QUERY", "CRITICAL", "TENANT", 910001L));
        assertRefused("reliability", "critical", () -> message("evt-1", "EVENT", "critical", "TENANT", 910001L));
        assertRefused("reliability", "SOMETIMES", () -> message("evt-1", "EVENT", "SOMETIMES", "TENANT", 910001L));
        assertRefused("scope", "tenant", () -> message("evt-1", "EVENT", "CRITICAL", "tenant", 910001L));
        assertRefused("scope", "GLOBAL", () -> message("evt-1", "EVENT", "CRITICAL", "GLOBAL", null));
    }

    private static void assertRefused(String field, String value, Executable creation) {
        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class, creation, value);
        assertTrue(refused.getMessage().startsWith(field + " "), refused.getMessage());
        assertFalse(refused.getMessage().contains(value), refused.getMessage());
    }

    private static CanonicalOutboxMessage message(String eventId, String kind, String reliability, String scope,
            Long tenantId) {
        return new CanonicalOutboxMessage("msg-1", eventId, kind, "MemberAccepted", "1.0.0", reliability,
            "platform-tenant", scope, tenantId, "member-7", OCCURRED_AT, "corr-1", null, null, null, "{}", 0);
    }
}
