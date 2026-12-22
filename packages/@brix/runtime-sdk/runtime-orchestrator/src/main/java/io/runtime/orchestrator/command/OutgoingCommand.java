/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.command;

import java.util.Objects;

import io.runtime.sdk.command.CommandType;

/**
 * A command on its way to its sender's outbox: the request, the key and the order the plugin gave its typed client,
 * and the tenant and the user the runtime took from the current call (root BRX-RS-MESSAGE-010, A-22).
 *
 * @param type the owner's generated type: the command's name, and the contract version the sender was built with
 * @param payload the request
 * @param idempotencyKey the business key the owner deduplicates by
 * @param partitionKey the ordering key; the idempotency key when none is given
 * @param tenantId the tenant of the current call, or {@code null} for a platform command
 * @param actorId the user the sender acts for, or {@code null}
 * @author Runtime SDK Team
 * @since 3.3.0
 */
public record OutgoingCommand(
        CommandType<?> type,
        Object payload,
        String idempotencyKey,
        String partitionKey,
        String tenantId,
        String actorId) {

    /**
     * Creates the command.
     *
     * @throws IllegalArgumentException when the idempotency key is missing or blank
     */
    public OutgoingCommand {
        Objects.requireNonNull(type, "type must not be null");
        Objects.requireNonNull(payload, "payload must not be null");
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new IllegalArgumentException("idempotencyKey must not be blank");
        }
        partitionKey = partitionKey == null || partitionKey.isBlank() ? idempotencyKey : partitionKey;
    }

    /**
     * Returns the command's name.
     *
     * @return the name, such as {@code sample-orders.cancel-order}
     */
    public String commandType() {
        return type.commandType();
    }
}
