/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.outbox;

import java.time.OffsetDateTime;
import java.util.Set;

/**
 * Which messages of an outbox to list; what is {@code null}, or an empty set, leaves none out.
 *
 * @param messageType messages of this event or command type
 * @param statuses messages in one of these statuses
 * @param eventId the message with this event or command id
 * @param createdBefore messages written before this
 * @param seqBelow messages the database gave a lower number than this
 * @author Runtime SDK Team
 * @since 3.3.0
 */
public record OutboxSearch(String messageType, Set<String> statuses, String eventId, OffsetDateTime createdBefore,
        Long seqBelow) {

    /**
     * Creates a search.
     */
    public OutboxSearch {
        statuses = statuses == null ? Set.of() : Set.copyOf(statuses);
    }

    /**
     * Looks for one message.
     *
     * @param eventId its event or command id
     * @return the search
     */
    public static OutboxSearch forId(String eventId) {
        return new OutboxSearch(null, null, eventId, null, null);
    }
}
