/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.tenant.service;

import java.util.Map;
import java.util.Objects;

import tools.jackson.databind.ObjectMapper;

import io.brix.platform.tenant.core.IdGenerator;
import io.brix.platform.tenant.entity.TenantAuditLog;
import io.brix.platform.tenant.entity.TenantInvitation;
import io.brix.platform.tenant.entity.TenantMember;
import io.brix.platform.tenant.repository.TenantAuditLogRepository;

/**
 * What a tenant's audit has of its own staff: who did what, to which invitation or member, and for which role; and what
 * the platform has done to the tenant. It is written in the same transaction, and nobody's address is in it
 * (multi-tenant §10.1).
 */
final class TenantStaffAudit {

    private final TenantAuditLogRepository audits;
    private final IdGenerator ids;
    private final ObjectMapper json;

    TenantStaffAudit(TenantAuditLogRepository audits, IdGenerator ids, ObjectMapper json) {
        this.audits = Objects.requireNonNull(audits, "audits must not be null");
        this.ids = Objects.requireNonNull(ids, "ids must not be null");
        this.json = Objects.requireNonNull(json, "json must not be null");
    }

    /** @param actor the member who did it */
    void record(long actor, String action, TenantInvitation invitation) {
        record(actor, action, invitation.getTenantId(), "TENANT_INVITATION", invitation.getId(),
            Map.of("role", invitation.getTargetRole()));
    }

    /**
     * @param actor the member who did it
     * @param member whom they did it to
     */
    void record(long actor, String action, TenantMember member, Map<String, ?> context) {
        record(actor, action, member.getTenantId(), "TENANT_MEMBER", member.getId(), context);
    }

    /** What the platform has done to the tenant, and why. Who it was is in the platform's audit: they are no member. */
    void recordOfThePlatform(String action, long tenantId, String reason) {
        record(null, action, tenantId, "TENANT", tenantId, Map.of("by", "PLATFORM", "reason", reason));
    }

    private void record(Long actor, String action, long tenantId, String what, long id, Map<String, ?> context) {
        TenantAuditLog record = new TenantAuditLog();
        record.setId(ids.nextId());
        record.setTenantId(tenantId);
        record.setActorRefId(actor);
        record.setAction(action);
        record.setResourceType(what);
        record.setResourceId(Long.toString(id));
        record.setContext(json.writeValueAsString(context));
        audits.saveAndFlush(record);
    }
}
