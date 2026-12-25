/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.event;

import io.runtime.orchestrator.outbox.CanonicalOutboxMessage;

/**
 * Takes a BEST_EFFORT event, which goes out without an outbox (root BRX-RS-MESSAGE-019, MESSAGE-020; Kafka design
 * §14 K21). The Owner's event bus builds the canonical envelope with the producer and tenant the runtime bound,
 * and hands it here after its unit of work commits.
 *
 * <p>The call that published the event still holds its thread and its database connection then, so an implementation
 * returns at once and sends the event from a thread of its own (root BRX-RS-RESILIENCE-001; waits and connections
 * design §3.3). A BEST_EFFORT event may be lost: an implementation counts and logs what it drops, and never fails the
 * business operation that published it.</p>
 *
 * @author Runtime SDK Team
 * @since 3.3.0
 */
@FunctionalInterface
public interface BestEffortEventSender {

    /**
     * Takes the event to send it, or drops it; returns at once either way.
     *
     * @param message the canonical BEST_EFFORT event
     */
    void send(CanonicalOutboxMessage message);
}
