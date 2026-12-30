/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.admin.dto;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

import com.fasterxml.jackson.annotation.JsonInclude;
import tools.jackson.databind.annotation.JsonSerialize;
import tools.jackson.databind.ser.std.ToStringSerializer;

import io.runtime.orchestrator.operational.RuntimeMessageView;

/**
 * A message as the platform console shows it (super-admin BRX-SA-OWNER-006). It has no member for a payload or a
 * partition key: whoever may see that a message was sent may not see what it says.
 *
 * @param messageId its number
 * @param kind {@code EVENT} or {@code COMMAND}
 * @param messageType its type
 * @param publisher the module that sent it
 * @param tenantId its tenant, or {@code null} for a message of the platform
 * @param writtenAt when it was written to the outbox
 * @param status how far it has come
 * @param sentAt when it reached the broker, or {@code null}
 * @param stoppedAt when it was parked or discarded in the outbox, or {@code null}
 * @param attempts how often it was tried to send it
 * @param reasonCode why the last try failed, or {@code null}
 * @param traceId its trace, or {@code null}
 * @author Brix Platform Team
 * @since 3.3.0
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record PlatformMessageDto(
        String messageId,
        String kind,
        String messageType,
        String publisher,
        @JsonSerialize(using = ToStringSerializer.class)
        Long tenantId,
        OffsetDateTime writtenAt,
        String status,
        OffsetDateTime sentAt,
        OffsetDateTime stoppedAt,
        int attempts,
        String reasonCode,
        String traceId) {

    static PlatformMessageDto from(RuntimeMessageView.Message message) {
        return new PlatformMessageDto(
            message.messageId(),
            message.kind().name(),
            message.messageType(),
            message.publisher(),
            message.tenantId(),
            time(message.writtenAt()),
            message.status().name(),
            time(message.sentAt()),
            time(message.stoppedAt()),
            message.attempts(),
            message.reasonCode(),
            message.traceId());
    }

    static OffsetDateTime time(Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }
}
