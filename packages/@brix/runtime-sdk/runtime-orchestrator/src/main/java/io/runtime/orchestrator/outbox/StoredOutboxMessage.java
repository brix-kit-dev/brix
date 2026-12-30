/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.outbox;

import java.time.OffsetDateTime;

/**
 * An outbox message as it stands, for the operational message view (root BRX-RS-HOST-025). It has neither the payload nor
 * the partition key, so no list of messages can give one away.
 *
 * @param seq the number the database gave it: a later message of its outbox has a higher one
 * @param eventId the event or command id
 * @param messageKind {@code EVENT} or {@code COMMAND}
 * @param messageType event or command type
 * @param schemaVersion payload schema version
 * @param producerPluginId publishing plugin
 * @param tenantId the envelope's tenant, or {@code null} for a PLATFORM message
 * @param status {@code PENDING}, {@code IN_FLIGHT}, {@code PUBLISHED}, {@code PARKED} or {@code DISCARDED}
 * @param createdAt when it was written
 * @param publishedAt when it was published, or {@code null}
 * @param availableAt when it is due, or when it was parked or discarded
 * @param attemptCount delivery attempts
 * @param errorCode the stable code of the last failure, or {@code null}
 * @param traceparent the W3C trace it was written in, or {@code null}
 * @author Runtime SDK Team
 * @since 3.3.0
 */
public record StoredOutboxMessage(
        long seq,
        String eventId,
        String messageKind,
        String messageType,
        String schemaVersion,
        String producerPluginId,
        Long tenantId,
        String status,
        OffsetDateTime createdAt,
        OffsetDateTime publishedAt,
        OffsetDateTime availableAt,
        int attemptCount,
        String errorCode,
        String traceparent) {
}
