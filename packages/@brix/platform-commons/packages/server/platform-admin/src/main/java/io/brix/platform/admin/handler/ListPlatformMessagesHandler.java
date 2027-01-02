/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.admin.handler;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.stream.Stream;

import io.brix.platform.admin.dto.PlatformMessageOverviewDto;
import io.brix.platform.admin.handler.PlatformOperationAudit.Target;
import io.brix.platform.audit.api.PlatformAuditActions;
import io.runtime.orchestrator.operational.OperationalContext;
import io.runtime.orchestrator.operational.OperationalRuntimeException;
import io.runtime.orchestrator.operational.RuntimeMessageView;
import io.runtime.sdk.plugin.EndpointHandler;
import io.runtime.sdk.plugin.EndpointInvocation;

/**
 * What the platform console's message page opens with, and each page of older messages (super-admin §6:
 * {@code GET /api/platform/messages}, {@code platform:message:read}; BRX-SA-OWNER-006).
 *
 * <p>The messages are of all tenants, so the look is recorded with those its answer names, before the answer is given
 * away (root BRX-RS-HOST-025, multi-tenant T-3).</p>
 *
 * @author Brix Platform Team
 * @since 3.3.0
 */
public final class ListPlatformMessagesHandler
        implements EndpointHandler<PlatformMessageListRequest, PlatformMessageOverviewDto> {

    private final RuntimeMessageView messages;
    private final PlatformOperationAudit audit;

    public ListPlatformMessagesHandler(OperationalContext context) {
        this.messages = context.runtimeView().messages();
        this.audit = new PlatformOperationAudit(context);
    }

    @Override
    public CompletionStage<PlatformMessageOverviewDto> handle(
            EndpointInvocation<PlatformMessageListRequest> invocation) {
        Long actorId = PlatformOperationalInvocationSupport.requirePlatformActorId(invocation);
        RuntimeMessageView.Search search = search(invocation.body());
        RuntimeMessageView.Overview overview = audit.look(invocation, actorId, PlatformAuditActions.MESSAGES_VIEWED,
            PlatformOperationAudit.MESSAGE_LOOK, Target.message(null, Stream.empty()),
            seen -> Target.message(null, tenants(seen)),
            () -> overview(search));
        return CompletableFuture.completedFuture(PlatformMessageOverviewDto.from(overview));
    }

    private RuntimeMessageView.Overview overview(RuntimeMessageView.Search search) {
        try {
            return messages.overview(search);
        } catch (OperationalRuntimeException failure) {
            if (RuntimeMessageView.SEARCH_INVALID.equals(failure.diagnosticCode())) {
                throw new PlatformAdminEndpointException(
                    PlatformAdminEndpointException.Code.MESSAGE_QUERY_INVALID, failure);
            }
            throw failure;
        }
    }

    private static RuntimeMessageView.Search search(PlatformMessageListRequest request) {
        return new RuntimeMessageView.Search(
            request.messageType(),
            request.status() == null ? null : RuntimeMessageView.Status.valueOf(request.status()),
            request.messageId(),
            instant(request.writtenBefore()),
            request.olderThan());
    }

    private static Instant instant(String time) {
        if (time == null) {
            return null;
        }
        try {
            return OffsetDateTime.parse(time).toInstant();
        } catch (DateTimeParseException unreadable) {
            throw new PlatformAdminEndpointException(
                PlatformAdminEndpointException.Code.MESSAGE_QUERY_INVALID, unreadable);
        }
    }

    /** The tenants an answer names. */
    private static Stream<Long> tenants(RuntimeMessageView.Overview overview) {
        return Stream.concat(overview.messages().stream().map(RuntimeMessageView.Message::tenantId),
            overview.stopped().stream().map(RuntimeMessageView.Stopped::tenantId));
    }
}
