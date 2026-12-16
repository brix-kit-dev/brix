/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.sdk.capability;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/**
 * A submitted command (root BRX-RS-MESSAGE-012): its id at once, and a receipt that completes only once the
 * command is durable.
 *
 * @param commandId the command's id, stable across retries
 * @param durableReceipt completes after the submitting unit of work commits, exceptionally when it rolls back. That unit of
 *     work cannot wait for it: {@code get} and {@code join} there, on the receipt or on a stage made with its own
 *     methods other than {@code minimalCompletionStage}, fail at once with an {@link IllegalStateException}. A future
 *     that only contains the receipt, such as one of {@link CompletableFuture#allOf}, is not recognized, so do not wait
 *     for it either
 * @author Runtime SDK Team
 * @since 3.3.0
 */
public record CommandSubmission(String commandId, CompletionStage<CommandReceipt> durableReceipt) {

    /**
     * Creates a submission.
     */
    public CommandSubmission {
        if (commandId == null || commandId.isBlank()) {
            throw new IllegalArgumentException("commandId must not be blank");
        }
        Objects.requireNonNull(durableReceipt, "durableReceipt must not be null");
    }
}
