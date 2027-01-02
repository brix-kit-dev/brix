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

import io.brix.platform.admin.dto.PlatformMessagePayloadDto;
import io.brix.platform.admin.handler.PlatformOperationAudit.Target;
import io.brix.platform.audit.api.PlatformAuditActions;
import io.runtime.orchestrator.operational.OperationalContext;
import io.runtime.orchestrator.operational.RuntimeMessageView;
import io.runtime.sdk.plugin.EndpointHandler;
import io.runtime.sdk.plugin.EndpointInvocation;

/**
 * Shows what one message says (super-admin §6: {@code GET /api/platform/messages/{messageId}/payload},
 * {@code platform:message:read-payload}; BRX-SA-OWNER-006). The runtime has left out the values that must not be shown,
 * whoever asks, and the look is recorded before anything is given away.
 *
 * @author Brix Platform Team
 * @since 3.3.0
 */
public final class GetPlatformMessagePayloadHandler
        implements EndpointHandler<PlatformMessageRequest, PlatformMessagePayloadDto> {

    private final RuntimeMessageView messages;
    private final PlatformOperationAudit audit;

    public GetPlatformMessagePayloadHandler(OperationalContext context) {
        this.messages = context.runtimeView().messages();
        this.audit = new PlatformOperationAudit(context);
    }

    @Override
    public CompletionStage<PlatformMessagePayloadDto> handle(EndpointInvocation<PlatformMessageRequest> invocation) {
        Long actorId = PlatformOperationalInvocationSupport.requirePlatformActorId(invocation);
        String messageId = invocation.body().messageId();
        RuntimeMessageView.Content content = audit.look(invocation, actorId, PlatformAuditActions.MESSAGE_PAYLOAD_VIEWED,
            PlatformOperationAudit.MESSAGE_LOOK, Target.message(messageId, Stream.empty()),
            seen -> Target.message(messageId, Stream.ofNullable(seen.message().tenantId())),
            () -> messages.content(messageId).orElseThrow(() -> new PlatformAdminEndpointException(
                PlatformAdminEndpointException.Code.MESSAGE_NOT_FOUND)));
        return CompletableFuture.completedFuture(PlatformMessagePayloadDto.from(content));
    }
}
