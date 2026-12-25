/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.event;

import io.runtime.orchestrator.outbox.CanonicalOutboxMessage;

/**
 * A record the broker's adapter has read for a subscription and put into its {@link SubscriptionWindow}. The window
 * keeps the record as it came; the message is read out of it only by the worker that delivers it.
 */
public interface ReceivedRecord {

    /**
     * Which partition of the subscription's topic the record is from.
     *
     * @return the partition's number
     */
    int partition();

    /**
     * Where the record is in its partition.
     *
     * @return the offset
     */
    long offset();

    /**
     * What the record holds.
     *
     * @return the bytes of its message, as the broker counts them
     */
    int size();

    /**
     * Reads the message out of the record.
     *
     * @return the message, or {@code null} when the record is no message envelope, so that nothing can deliver it
     */
    CanonicalOutboxMessage message();

    /**
     * Keeps the record in the subscription's parking place.
     *
     * @param message what {@link #message()} returned
     * @param errorCode why the message was not delivered
     * @param attempts deliveries tried
     * @return the id the parked record is listed by
     * @throws RuntimeException when the parking place does not take the record now
     */
    String park(CanonicalOutboxMessage message, String errorCode, int attempts);
}
