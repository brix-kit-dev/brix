/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.sdk.capability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Instant;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

import io.runtime.sdk.command.CommandClient;
import io.runtime.sdk.command.CommandEnvelope;
import io.runtime.sdk.error.ErrorCategory;
import io.runtime.sdk.event.EventScope;

class CommandCapabilityContractTest {

    @Test
    void tenantScopedCommandRequiresTenantId() {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> new CommandEnvelope<>(
            "command-1",
            "TenantMemberCommand",
            "1.0.0",
            Instant.parse("2026-07-28T00:00:00Z"),
            "sender-plugin",
            EventScope.TENANT,
            "",
            "correlation-1",
            null,
            "00-00000000000000000000000000000001-0000000000000001-01",
            null,
            "tenant-100",
            "tenant-member",
            "idem-1",
            "payload",
            null));

        assertEquals("tenantId must not be blank", error.getMessage());
    }

    @Test
    void platformScopedCommandRejectsTenantId() {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> new CommandEnvelope<>(
            "command-1",
            "PlatformCommand",
            "1.0.0",
            Instant.parse("2026-07-28T00:00:00Z"),
            "sender-plugin",
            EventScope.PLATFORM,
            "100",
            "correlation-1",
            null,
            "00-00000000000000000000000000000001-0000000000000001-01",
            null,
            "platform",
            "platform",
            "idem-1",
            "payload",
            null));

        assertEquals("tenantId must be empty for PLATFORM scoped commands", error.getMessage());
    }

    @Test
    void theRuntimeSaysForWhomACommandWasSentOrThatItWasForNobody() {
        assertEquals(1, CommandEnvelope.class.getConstructors().length, "no envelope leaves the user out unsaid");
    }

    @Test
    void receiptOnlyContainsDurableSenderFacts() {
        // Root BRX-RS-MESSAGE-013: the receipt says the command is queued, nothing about its outcome.
        CommandReceipt receipt = new CommandReceipt(
            "command-1",
            "TenantMemberCommand",
            Instant.parse("2026-07-28T00:00:01Z"),
            CommandReceipt.Status.QUEUED);

        assertEquals("command-1", receipt.commandId());
        assertEquals("TenantMemberCommand", receipt.commandType());
        assertEquals(Instant.parse("2026-07-28T00:00:01Z"), receipt.persistedAt());
        assertEquals(CommandReceipt.Status.QUEUED, receipt.status());
    }

    @Test
    void theOwnersGeneratedTypeIsTheOnlyWayToACommand() {
        // Root A-22, convergence list point 45t-1: a plugin names no command as a string, and no tenant.
        assertEquals(List.of("client(CommandType)"), signatures(CommandCapability.class));
        assertEquals(List.of("status(String)", "submit(Object,String)", "submit(Object,String,String)"),
            signatures(CommandClient.class));
    }

    private static List<String> signatures(Class<?> type) {
        return Arrays.stream(type.getMethods())
            .map(method -> method.getName() + Arrays.stream(method.getParameterTypes()).map(Class::getSimpleName)
                .collect(Collectors.joining(",", "(", ")")))
            .sorted().toList();
    }

    @Test
    void everyCommandCodeDeclaresItsCategory() throws NoSuchMethodException {
        // Standard-link plan queue item 38, D225-D228: the category sets the status a caller is answered and whether a
        // command whose handler runs into the code is rejected. A refusal of the sender's own request is its defect
        // (D226), a user the sender acts for without the owner's permission is denied (D228), and an owner that is not
        // on this host may be there later (D227).
        assertEquals(CommandSubmitException.Code.class,
            CommandSubmitException.Code.class.getMethod("category").getDeclaringClass(), "Code declares category()");
        Map<CommandSubmitException.Code, ErrorCategory> expected = new EnumMap<>(CommandSubmitException.Code.class);
        expected.put(CommandSubmitException.Code.ACCESS_DENIED, ErrorCategory.DENIED);
        expected.put(CommandSubmitException.Code.PROVIDER_MISSING, ErrorCategory.UNAVAILABLE);
        for (CommandSubmitException.Code defect : EnumSet.of(CommandSubmitException.Code.INVALID_COMMAND,
                CommandSubmitException.Code.NO_ACTIVE_TRANSACTION, CommandSubmitException.Code.TRANSACTION_ROLLED_BACK,
                CommandSubmitException.Code.OUTBOX_APPEND_FAILED, CommandSubmitException.Code.UNDECLARED_COMMAND,
                CommandSubmitException.Code.TENANT_UNREACHED, CommandSubmitException.Code.PAYLOAD_TOO_LARGE)) {
            expected.put(defect, ErrorCategory.INTERNAL);
        }
        assertEquals(EnumSet.allOf(CommandSubmitException.Code.class), EnumSet.copyOf(expected.keySet()),
            "every code is in the table");
        for (CommandSubmitException.Code code : CommandSubmitException.Code.values()) {
            assertEquals(expected.get(code), code.category(), code.name());
        }
    }

}
