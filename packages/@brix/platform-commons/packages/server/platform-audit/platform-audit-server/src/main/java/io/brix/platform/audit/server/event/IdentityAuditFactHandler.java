/*
 * Copyright 2026 Brix Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.brix.platform.audit.server.event;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import io.brix.platform.audit.core.service.PlatformAuditService;
import io.brix.platform.audit.internal.RecordPlatformAuditCommand;
import io.runtime.sdk.event.EventEnvelope;
import io.runtime.sdk.plugin.EventHandler;
import io.runtime.sdk.plugin.EventInvocation;

/**
 * Records platform-identity's audit facts (P4 design §4.2, D14, D15).
 *
 * <p>Bound for the manifest subscription {@code identity-audit-fact}. The runtime records
 * {@code (handlerId, eventId)} in {@code platform_audit_inbox} and calls this handler in the same
 * platform-audit unit of work, so a redelivered fact never becomes a second row. The row is written by
 * the owner ({@code writer = platform-audit}) and keeps the time the fact occurred. A fact the owner
 * refuses fails the delivery; the relay retries it and then parks it, where it is counted and alerted.</p>
 */
public final class IdentityAuditFactHandler implements EventHandler<IdentityAuditFactPayload> {

    private final PlatformAuditService audit;

    public IdentityAuditFactHandler(PlatformAuditService audit) {
        this.audit = Objects.requireNonNull(audit, "audit must not be null");
    }

    @Override
    public CompletionStage<Void> handle(EventInvocation<IdentityAuditFactPayload> invocation) {
        EventEnvelope<IdentityAuditFactPayload> event = invocation.event();
        IdentityAuditFactPayload fact = event.payload();
        audit.recordIdentityFact(new RecordPlatformAuditCommand(
            fact.action(),
            fact.actorIdentityId(),
            fact.executionIdentity(),
            fact.targetType(),
            fact.targetId(),
            fact.affectedTenants(),
            fact.success(),
            fact.reasonCode(),
            fact.errorCode(),
            fact.traceId() != null ? fact.traceId() : invocation.trace().traceId(),
            fact.sourceIp(),
            null), contextOf(fact), event.occurredAt());
        return CompletableFuture.completedFuture(null);
    }

    /**
     * What no other column has (§5): the target's name, the operator, who is no identity of the platform, and why they or
     * another administrator asked for it and how they made sure of the person.
     */
    private static Map<String, String> contextOf(IdentityAuditFactPayload fact) {
        Map<String, String> context = new LinkedHashMap<>();
        if (fact.targetName() != null) {
            context.put("targetName", fact.targetName());
        }
        if (fact.operatorRequest() != null) {
            context.put("operator", fact.operatorRequest().operator());
            context.put("reason", fact.operatorRequest().reason());
            context.put("confirmation", fact.operatorRequest().confirmation());
        }
        if (fact.administratorRequest() != null) {
            context.put("reason", fact.administratorRequest().reason());
            if (fact.administratorRequest().confirmation() != null) {
                context.put("confirmation", fact.administratorRequest().confirmation());
            }
        }
        return context.isEmpty() ? null : context;
    }
}
