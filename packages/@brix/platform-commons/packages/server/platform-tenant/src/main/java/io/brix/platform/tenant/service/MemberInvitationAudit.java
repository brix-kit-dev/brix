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
import io.brix.platform.tenant.repository.TenantAuditLogRepository;

/**
 * What a tenant's audit has of a later member's invitation: who did what, to which one, for which role. It is written
 * in the same transaction, and the address stays out of it (multi-tenant §10.1).
 */
final class MemberInvitationAudit {

    private final TenantAuditLogRepository audits;
    private final IdGenerator ids;
    private final ObjectMapper json;

    MemberInvitationAudit(TenantAuditLogRepository audits, IdGenerator ids, ObjectMapper json) {
        this.audits = Objects.requireNonNull(audits, "audits must not be null");
        this.ids = Objects.requireNonNull(ids, "ids must not be null");
        this.json = Objects.requireNonNull(json, "json must not be null");
    }

    void record(long memberId, String action, TenantInvitation invitation) {
        TenantAuditLog record = new TenantAuditLog();
        record.setId(ids.nextId());
        record.setTenantId(invitation.getTenantId());
        record.setActorRefId(memberId);
        record.setAction(action);
        record.setResourceType("TENANT_INVITATION");
        record.setResourceId(Long.toString(invitation.getId()));
        record.setContext(json.writeValueAsString(Map.of("role", invitation.getTargetRole())));
        audits.saveAndFlush(record);
    }
}
