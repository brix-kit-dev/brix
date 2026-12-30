/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 */
package io.runtime.orchestrator.event;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

import io.runtime.orchestrator.outbox.CanonicalOutboxMessage;

/**
 * The subscriber owner's persistent inbox (root BRX-RS-MESSAGE-025, multi-tenant BRX-TENANT-EVENT-004).
 *
 * <p>The record of {@code (handlerId, eventId)} is written in the owner's current local transaction, so it
 * commits or rolls back together with what the handler does.</p>
 */
public interface EventInboxStore {

    /**
     * Records that an event reached a handler, or that an operator discarded it: either way the handler never gets it
     * again.
     *
     * @param ownerId owner whose inbox it is, the subscriber plugin
     * @param handlerId the subscription's handler id
     * @param message the delivered event
     * @return {@code true} for a first record, {@code false} when the event already has one
     */
    boolean insertProcessed(String ownerId, String handlerId, CanonicalOutboxMessage message);

    /**
     * Tells when an event reached a handler, or an operator discarded it, for the operational message view (root
     * BRX-RS-HOST-025).
     *
     * @param ownerId owner whose inbox it is, the subscriber plugin
     * @param handlerId the subscription's handler id
     * @param eventId the event id
     * @return when it was recorded, or empty when the inbox has no record of it
     */
    Optional<OffsetDateTime> processedAt(String ownerId, String handlerId, String eventId);

    /**
     * Returns the inbox tables the retention cleans (Kafka design D34, §14 K16).
     *
     * @return the owners' inbox tables
     */
    List<String> tables();

    /**
     * Deletes up to {@code limit} delivery records processed before the cutoff from one inbox, in a transaction of
     * its own (root BRX-RS-MESSAGE-026).
     *
     * @param table one of {@link #tables()}
     * @param processedBefore records processed before this go
     * @param limit at most this many
     * @return how many were deleted
     */
    int purge(String table, OffsetDateTime processedBefore, int limit);
}
