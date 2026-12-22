/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.command;

import io.runtime.sdk.capability.CommandSubmission;

/**
 * A plugin's own outbox, as its typed command clients write to it and find their commands in it (root
 * BRX-RS-MESSAGE-011; standard-link plan L4.2, point 7). A plugin never gets it: it sends through
 * {@link PluginCommandCapability}, which checks the command first.
 */
public interface CommandSender extends SentCommands {

    /**
     * Writes a command to the sender's outbox.
     *
     * @param command the command
     * @return the command id and its durable receipt
     */
    CommandSubmission send(OutgoingCommand command);
}
