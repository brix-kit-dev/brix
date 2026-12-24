/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

import io.runtime.orchestrator.event.MessagePayloads;
import io.runtime.orchestrator.event.conformance.PayloadVectors;
import io.runtime.orchestrator.event.conformance.PayloadVectors.Charge;

/**
 * A command's payload column is written and read by the platform's payload codec (standard-link plan D231–D235).
 */
class CommandMessagesTest {

    @Test
    void thePayloadInTheColumnIsTheVector() {
        // It names no scope of its key (convergence list point 45z).
        assertEquals("{\"payload\":" + PayloadVectors.CHARGE_JSON
            + ",\"idempotencyKey\":\"o-7\",\"actorId\":\"user-1\"}",
            CommandMessages.encode(PayloadVectors.CHARGE, "o-7", "user-1"));
    }

    @Test
    void theProviderReadsThePayloadWithEveryDigitAndScale() {
        CommandMessages.Decoded decoded = CommandMessages.decode(
            CommandMessages.encode(PayloadVectors.CHARGE, "o-7", null), Charge.class);

        assertEquals(PayloadVectors.CHARGE, decoded.payload(), "every member as sent: amount 10.50, not 10.5");
        assertEquals("o-7", decoded.idempotencyKey());
        assertNull(decoded.actorId());
    }

    @Test
    void aColumnWrittenBeforeTheCodecKeepsItsPayloadAndFingerprint() {
        // As the host's mapper wrote it: a null member, and the members in another order.
        String before = "{\"payload\":" + PayloadVectors.CHARGE_REWRITTEN.replace("{\"line\"", "{\"note\": null, \"line\"")
            + ",\"idempotencyScope\":\"order\",\"idempotencyKey\":\"o-7\"}";
        String now = CommandMessages.encode(PayloadVectors.CHARGE, "o-7", null);

        assertEquals(PayloadVectors.CHARGE, CommandMessages.decode(before, Charge.class).payload());
        assertEquals(CommandMessages.decode(now, Charge.class).fingerprint(),
            CommandMessages.decode(before, Charge.class).fingerprint(), "a resent command is not a conflict");
        assertEquals(MessagePayloads.tree(PayloadVectors.CHARGE_JSON),
            MessagePayloads.tree(now).get("payload"), "the same JSON value");
    }

    @Test
    void aColumnThatStillNamesAScopeIsReadLikeAnyOther() {
        // The version before point 45z wrote the command type as the scope: such commands may wait in an outbox or a
        // topic, and such a host may run beside this one.
        CommandMessages.Decoded decoded = CommandMessages.decode("{\"payload\":" + PayloadVectors.CHARGE_JSON
            + ",\"idempotencyScope\":\"ChargeCard\",\"idempotencyKey\":\"o-7\"}", Charge.class);

        assertEquals(PayloadVectors.CHARGE, decoded.payload());
        assertEquals("o-7", decoded.idempotencyKey());
    }

    @Test
    void aColumnWithoutItsKeyOrItsPayloadIsNoCommand() {
        assertThrows(IllegalArgumentException.class, () -> CommandMessages.decode(
            "{\"payload\":" + PayloadVectors.CHARGE_JSON + "}", Charge.class));
        assertThrows(IllegalArgumentException.class, () -> CommandMessages.decode(
            "{\"idempotencyKey\":\"o-7\"}", Charge.class));
    }
}
