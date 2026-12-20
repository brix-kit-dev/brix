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
package io.brix.platform.admin.handler;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.stream.Collectors;

import io.brix.platform.admin.dto.PlatformAuditLogDto;
import io.brix.platform.admin.dto.PlatformPageDto;
import io.brix.platform.audit.internal.PlatformAuditAdministration;
import io.brix.platform.audit.internal.PlatformAuditEntryView;
import io.brix.platform.audit.internal.PlatformAuditPage;
import io.brix.platform.audit.internal.PlatformAuditQuery;
import io.brix.platform.audit.internal.PlatformAuditRejectedException;
import io.runtime.orchestrator.operational.OperationalContext;
import io.runtime.sdk.plugin.EndpointInvocation;
import io.runtime.sdk.plugin.TypedEndpointHandler;

/**
 * The platform console's audit query (super-admin §6: {@code GET /api/platform/audit-logs},
 * {@code platform:audit:read}).
 *
 * <p>The runtime has checked the query against {@code platform-admin/platform-audit-list-request} before the handler:
 * it filters by nothing the platform audit cannot answer, such as a tenant, and asks for no order but newest first
 * (convergence list point 45k-1). The handler turns it into the platform audit owner's restricted query and maps the
 * page back to the fields the console shows, which the runtime checks against
 * {@code platform-admin/platform-audit-page}. The actor is shown by identity id only (platform audit design §14.2
 * D8).</p>
 *
 * <p>A time the handler cannot read, or a range that does not end after it starts, is
 * {@code platform-admin.audit_query_invalid}, 400 by its category (standard-link queue item 39, 39d, D263).</p>
 */
public final class ListPlatformAuditLogsHandler
        implements TypedEndpointHandler<PlatformAuditListRequest, PlatformPageDto<PlatformAuditLogDto>> {

    private static final int DEFAULT_SIZE = 20;

    private final PlatformAuditAdministration audit;

    public ListPlatformAuditLogsHandler(OperationalContext context) {
        this(context.requireInternalContract(PlatformAuditAdministration.class));
    }

    ListPlatformAuditLogsHandler(PlatformAuditAdministration audit) {
        this.audit = audit;
    }

    @Override
    public CompletionStage<PlatformPageDto<PlatformAuditLogDto>> handle(
            EndpointInvocation<PlatformAuditListRequest> invocation) {
        PlatformOperationalInvocationSupport.requirePlatformActorId(invocation);
        PlatformAuditPage page = audit.query(query(invocation.body()));
        int totalPages = (int) Math.ceil((double) page.totalElements() / page.size());
        return CompletableFuture.completedFuture(new PlatformPageDto<>(
            page.entries().stream().map(ListPlatformAuditLogsHandler::toDto).toList(),
            page.page(),
            page.size(),
            page.totalElements(),
            totalPages,
            page.page() == 0,
            page.page() >= totalPages - 1));
    }

    private static PlatformAuditQuery query(PlatformAuditListRequest request) {
        Instant from = instant(request.fromTime());
        Instant to = instant(request.toTime());
        try {
            return new PlatformAuditQuery(
                request.page() == null ? 0 : request.page(),
                request.size() == null ? DEFAULT_SIZE : Math.min(PlatformAuditQuery.MAX_SIZE, request.size()),
                request.action() == null || request.action().isBlank() ? null : request.action(),
                request.actorIdentityId(),
                from,
                to,
                request.result() == null ? null : "SUCCESS".equals(request.result()));
        } catch (PlatformAuditRejectedException rejected) {
            // The owner's refusal of a query it cannot answer: here a range that does not end after it starts.
            throw new PlatformAdminEndpointException(PlatformAdminEndpointException.Code.AUDIT_QUERY_INVALID, rejected);
        }
    }

    private static Instant instant(String value) {
        if (value == null) {
            return null;
        }
        try {
            return Instant.parse(value);
        } catch (DateTimeParseException notAnInstant) {
            try {
                return OffsetDateTime.parse(value).toInstant();
            } catch (DateTimeParseException unreadable) {
                throw new PlatformAdminEndpointException(
                    PlatformAdminEndpointException.Code.AUDIT_QUERY_INVALID, unreadable);
            }
        }
    }

    static PlatformAuditLogDto toDto(PlatformAuditEntryView entry) {
        return new PlatformAuditLogDto(
            entry.id(),
            entry.actorIdentityId(),
            null,
            entry.action(),
            entry.targetType(),
            entry.targetId(),
            entry.affectedTenants().isEmpty()
                ? null
                : entry.affectedTenants().stream().map(String::valueOf).collect(Collectors.joining(",")),
            entry.sourceIp(),
            entry.userAgent(),
            entry.success() ? "SUCCESS" : "FAILURE",
            entry.reasonCode(),
            entry.traceId(),
            entry.createdAt() == null ? null : entry.createdAt().atOffset(ZoneOffset.UTC),
            entry.errorCode(),
            entry.executionIdentity(),
            entry.writer());
    }
}
