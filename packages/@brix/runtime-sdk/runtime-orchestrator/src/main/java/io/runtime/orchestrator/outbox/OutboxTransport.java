/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.outbox;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/**
 * L2B internal transport boundary for canonical outbox messages.
 *
 * <p>Adapters map the canonical envelope to a concrete broker record. {@link #publish} returns only after the broker
 * accepts or rejects the publish attempt; {@link #publishAsync} hands the message over and says so later.</p>
 *
 * @author Runtime SDK Team
 * @since 3.0.10
 */
public interface OutboxTransport {

    /**
     * Publishes a canonical outbox message to the configured transport.
     *
     * @param message canonical outbox message
     * @throws OutboxTransportException when the broker publish fails
     */
    void publish(CanonicalOutboxMessage message);

    /**
     * Hands a message to the transport without waiting for the broker's answer, so the next one can follow at once
     * (waits and connections design §3.3, D388). Messages handed over one after the other by one thread keep their
     * order. The caller's thread may still wait for what comes before a message, such as its topic, so no call on
     * behalf of a user makes this one. The default publishes the message and has the answer when it returns.
     *
     * @param message canonical outbox message
     * @return completes when the broker has accepted the message, and exceptionally when it has not, with an
     *     {@link OutboxTransportException} wherever the transport knows why; what follows it may run on a thread of
     *     the transport and must not wait there
     * @throws OutboxTransportException when the message could not be handed over
     */
    default CompletionStage<Void> publishAsync(CanonicalOutboxMessage message) {
        publish(message);
        return CompletableFuture.completedFuture(null);
    }

    /**
     * Whether the transport can deliver now. The relay claims nothing while it cannot, so waiting costs
     * no attempts.
     *
     * @return whether messages can be delivered
     */
    default boolean ready() {
        return true;
    }

    /**
     * Tells deliveries still running that the relay is stopping. The relay calls it before its loops
     * stop.
     */
    default void stop() {
    }
}
