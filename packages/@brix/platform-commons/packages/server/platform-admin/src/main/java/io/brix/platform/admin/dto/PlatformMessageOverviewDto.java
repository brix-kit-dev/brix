/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.admin.dto;

import java.time.OffsetDateTime;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;
import tools.jackson.databind.annotation.JsonSerialize;
import tools.jackson.databind.ser.std.ToStringSerializer;

import io.runtime.orchestrator.operational.RuntimeMessageView;

/**
 * What the platform console's message page opens with (super-admin BRX-SA-OWNER-006): how many messages wait and have
 * stopped, and a page of the latest. A number the host does not know now is {@code null}, and left out of the answer:
 * it is not 0.
 *
 * @param readAt when the runtime read it
 * @param backlog how many messages wait and have stopped
 * @param subscriptions what each module takes and has before it
 * @param stopped what waits for an operator, the longest first
 * @param messages a page of the messages, the latest first
 * @param older asks for the page after this one, or {@code null} after the last
 * @param messageTypes the types this host's modules send and carry out
 * @param unread the modules whose outbox the host could not read; what waits there is not in the answer
 * @author Brix Platform Team
 * @since 3.3.0
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record PlatformMessageOverviewDto(
        OffsetDateTime readAt,
        Backlog backlog,
        List<Subscription> subscriptions,
        List<Stopped> stopped,
        List<PlatformMessageDto> messages,
        String older,
        List<String> messageTypes,
        List<String> unread) {

    /**
     * Shows an overview of the runtime's.
     *
     * @param overview the runtime's overview
     * @return what the console gets of it
     */
    public static PlatformMessageOverviewDto from(RuntimeMessageView.Overview overview) {
        RuntimeMessageView.Backlog backlog = overview.backlog();
        return new PlatformMessageOverviewDto(
            PlatformMessageDto.time(overview.readAt()),
            new Backlog(backlog.waiting(), PlatformMessageDto.time(backlog.waitingSince()), backlog.unfinished(),
                backlog.parkedInOutboxes(), backlog.parkedAtSubscriptions()),
            overview.subscriptions().stream()
                .map(each -> new Subscription(each.moduleId(), each.kind().name(), each.messageType(),
                    each.unfinished(), each.parked()))
                .toList(),
            overview.stopped().stream()
                .map(each -> new Stopped(each.place().name(), each.moduleId(), each.messageId(), each.messageType(),
                    each.tenantId(), each.reasonCode(), each.attempts(), PlatformMessageDto.time(each.since())))
                .toList(),
            overview.messages().stream().map(PlatformMessageDto::from).toList(),
            overview.older(),
            overview.messageTypes(),
            overview.unread());
    }

    /**
     * How many messages wait and have stopped. Each number is {@code null} while the host does not know it of every module.
     *
     * @param waiting messages in an outbox that are not at the broker yet, or {@code null}
     * @param waitingSince when the one that waits longest was written, or {@code null}
     * @param unfinished messages at the broker that their modules have not finished, at most, or {@code null}
     * @param parkedInOutboxes messages that could not be sent, or {@code null}
     * @param parkedAtSubscriptions messages their modules could not handle, or {@code null}
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Backlog(
            Long waiting,
            OffsetDateTime waitingSince,
            Long unfinished,
            Long parkedInOutboxes,
            Long parkedAtSubscriptions) {
    }

    /**
     * What a module takes.
     *
     * @param moduleId the module
     * @param kind {@code EVENT} or {@code COMMAND}
     * @param messageType the type
     * @param unfinished messages it has not finished, at most, or {@code null}
     * @param parked messages it could not handle, or {@code null}
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Subscription(String moduleId, String kind, String messageType, Long unfinished, Long parked) {
    }

    /**
     * A message that waits for an operator.
     *
     * @param place {@code OUTBOX} or {@code SUBSCRIPTION}
     * @param moduleId the module that sends it, or that could not handle it
     * @param messageId its number, or {@code null} for a record at the broker that is no message
     * @param messageType its type, or {@code null} for such a record
     * @param tenantId its tenant, or {@code null}
     * @param reasonCode why it stopped, or {@code null} for a record that does not say
     * @param attempts how often it was tried
     * @param since when it stopped
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Stopped(
            String place,
            String moduleId,
            String messageId,
            String messageType,
            @JsonSerialize(using = ToStringSerializer.class)
            Long tenantId,
            String reasonCode,
            int attempts,
            OffsetDateTime since) {
    }
}
