/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.admin.handler;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.stream.Stream;

import io.brix.platform.admin.dto.PlatformMessageWayDto;
import io.brix.platform.admin.handler.PlatformOperationAudit.Target;
import io.brix.platform.audit.api.PlatformAuditActions;
import io.runtime.orchestrator.operational.OperationalContext;
import io.runtime.orchestrator.operational.RuntimeMessageView;
import io.runtime.sdk.plugin.EndpointHandler;
import io.runtime.sdk.plugin.EndpointInvocation;

/**
 * Follows one message from its outbox to the modules that take it, without what it says (super-admin §6:
 * {@code GET /api/platform/messages/{messageId}}, {@code platform:message:read}; BRX-SA-OWNER-006).
 *
 * @author Brix Platform Team
 * @since 3.3.0
 */
public final class GetPlatformMessageHandler
        implements EndpointHandler<PlatformMessageRequest, PlatformMessageWayDto> {

    private final RuntimeMessageView messages;
    private final PlatformOperationAudit audit;

    public GetPlatformMessageHandler(OperationalContext context) {
        this.messages = context.runtimeView().messages();
        this.audit = new PlatformOperationAudit(context);
    }

    @Override
    public CompletionStage<PlatformMessageWayDto> handle(EndpointInvocation<PlatformMessageRequest> invocation) {
        Long actorId = PlatformOperationalInvocationSupport.requirePlatformActorId(invocation);
        String messageId = invocation.body().messageId();
        RuntimeMessageView.Way way = audit.look(invocation, actorId, PlatformAuditActions.MESSAGES_VIEWED,
            PlatformOperationAudit.MESSAGE_LOOK, Target.message(messageId, Stream.empty()),
            seen -> Target.message(messageId, Stream.ofNullable(seen.message().tenantId())),
            () -> messages.way(messageId).orElseThrow(() -> new PlatformAdminEndpointException(
                PlatformAdminEndpointException.Code.MESSAGE_NOT_FOUND)));
        return CompletableFuture.completedFuture(PlatformMessageWayDto.from(way));
    }
}
