/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.sdk.capability;

import io.runtime.sdk.command.CommandClient;
import io.runtime.sdk.command.CommandType;

/**
 * Submits a typed cross-plugin command (root BRX-RS-MESSAGE-010 to MESSAGE-016).
 *
 * <p>The command is written to the submitting plugin's own outbox: inside its unit of work it commits or
 * rolls back with it; outside one the runtime writes it in a transaction of its own. The plugin gives the
 * request, of the owner's generated type, and the business idempotency key; the runtime builds the envelope
 * (command id, producer, tenant, correlation, trace) and delivers the command to the one plugin that provides
 * it, which applies it at most once per idempotency key of this sender and tenant.</p>
 *
 * <p>A submission's {@link CommandSubmission#durableReceipt()} completes when the command is durably queued:
 * after the surrounding unit of work commits, or exceptionally when it rolls back, so that unit of work cannot wait
 * for it. It says nothing about the provider accepting or completing the command;
 * {@link io.runtime.sdk.command.CommandClient#status(String)} says how the provider handled it.</p>
 *
 * @author Runtime SDK Team
 * @since 3.0.10
 */
public interface CommandCapability {

    /**
     * Returns the client of a command this plugin declares under {@code commands.consumes} (root A-22): requests are
     * the owner's generated type, and the tenant, issuer and user come from the current call.
     *
     * @param type the generated command type, from the owner's {@code -api} artifact
     * @param <C> request type
     * @return the client
     * @throws CommandSubmitException {@code command.undeclared} when the plugin does not declare the command, or
     *     {@code command.invalid} when the type's version is outside the declared range or its request type does not
     *     carry the contract's {@code @ContractSchema}: exactly the request schema the owner declares when the owner
     *     runs on this host, otherwise one of the type's version
     * @since 3.3.0
     */
    <C> CommandClient<C> client(CommandType<C> type);
}
