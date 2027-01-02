/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.tenant.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import io.brix.platform.tenant.core.IdGenerator;
import io.brix.platform.tenant.entity.Tenant;
import io.brix.platform.tenant.entity.TenantMember;
import io.brix.platform.tenant.entity.TenantPrincipal;
import io.brix.platform.tenant.enums.PrincipalStatus;
import io.brix.platform.tenant.enums.PrincipalType;
import io.brix.platform.tenant.enums.TenantMemberType;
import io.brix.platform.tenant.enums.TenantStatus;
import io.brix.platform.tenant.repository.TenantAuditLogRepository;
import io.brix.platform.tenant.repository.TenantInvitationRepository;
import io.brix.platform.tenant.repository.TenantMemberRepository;
import io.brix.platform.tenant.repository.TenantPrincipalRepository;
import io.brix.platform.tenant.repository.TenantRepository;
import io.brix.platform.tenant.support.RecordingUnitOfWork;
import io.runtime.sdk.capability.TenantAccessCapability.TenantPrincipalRecord;

/**
 * The tenant-qualified lookups the identity protocol surface uses (multi-tenant §6.4): a context
 * is reached only inside the tenant the caller names.
 */
class TenantAccessCapabilityImplTest {

    private static final UUID CONTEXT = UUID.fromString("7f6c1a52-3a0e-4f53-9d43-1b4f5d0e7a11");

    private final TenantMemberRepository members = mock(TenantMemberRepository.class);
    private final TenantPrincipalRepository principals = mock(TenantPrincipalRepository.class);
    private final TenantRepository tenants = mock(TenantRepository.class);
    private final RecordingUnitOfWork unitOfWork = new RecordingUnitOfWork();
    private final TenantAccessCapabilityImpl capability = new TenantAccessCapabilityImpl(
        members, principals, tenants, mock(TenantInvitationRepository.class), mock(TenantAuditLogRepository.class),
        mock(IdGenerator.class), unitOfWork);

    @Test
    void anActorContextResolvesOnlyInsideItsOwnTenant() {
        TenantMember member = member();
        when(members.findByContextId(CONTEXT)).thenReturn(Optional.of(member));
        when(members.findByTenantIdAndIdentityId(7L, 5L)).thenReturn(Optional.of(member));
        when(tenants.findById(any())).thenReturn(Optional.of(tenant()));

        var membership = capability.findMembershipByContext(7L, CONTEXT.toString()).orElseThrow();

        assertEquals(7L, membership.tenantId());
        assertEquals(CONTEXT.toString(), membership.contextId());
        assertTrue(capability.findMembershipByContext(8L, CONTEXT.toString()).isEmpty());
        assertTrue(capability.findMembershipByContext(7L, "not-a-context").isEmpty());
    }

    @Test
    void aSubjectContextResolvesOnlyInsideItsOwnTenant() {
        TenantPrincipal principal = principal();
        when(principals.findByContextId(CONTEXT)).thenReturn(Optional.of(principal));
        when(tenants.findById(any())).thenReturn(Optional.of(tenant()));

        assertEquals(Optional.of(new TenantPrincipalRecord(9L, 7L, "acme", "Acme", 5L, "CUSTOMER", "Customer", "ACTIVE",
                null, CONTEXT.toString(), 3L)), capability.findPrincipalshipByContext(7L, CONTEXT.toString()));
        assertTrue(capability.findPrincipalshipByContext(8L, CONTEXT.toString()).isEmpty());
        assertTrue(capability.findPrincipalshipByContext(7L, "not-a-context").isEmpty());
        assertEquals(List.of("readOnly", "readOnly"), unitOfWork.modes(), "one read each, none for what is no context");
    }

    /** A token stays valid only while its principal does (multi-tenant §8.1). */
    @Test
    void aSubjectContextOfAPrincipalThatIsNotActiveIsNotFound() {
        TenantPrincipal principal = principal();
        when(principals.findByContextId(CONTEXT)).thenReturn(Optional.of(principal));
        when(tenants.findById(7L)).thenReturn(Optional.of(tenant()));

        for (PrincipalStatus status : EnumSet.complementOf(EnumSet.of(PrincipalStatus.ACTIVE))) {
            principal.setStatus(status);
            assertTrue(capability.findPrincipalshipByContext(7L, CONTEXT.toString()).isEmpty(), status.name());
        }
    }

    /** A session ends with its tenant: every call looks its context up again (multi-tenant §8.1). */
    @Test
    void aContextOfATenantOutOfUseIsNotFound() {
        Tenant tenant = tenant();
        when(members.findByContextId(CONTEXT)).thenReturn(Optional.of(member()));
        when(members.findByTenantIdAndIdentityId(7L, 5L)).thenReturn(Optional.of(member()));
        when(principals.findByContextId(CONTEXT)).thenReturn(Optional.of(principal()));
        when(tenants.findById(7L)).thenReturn(Optional.of(tenant));

        for (TenantStatus status : TenantStatus.values()) {
            tenant.setStatus(status);
            boolean inUse = List.of("ACTIVE", "TRIAL").contains(status.name());
            assertEquals(inUse, capability.findMembershipByContext(7L, CONTEXT.toString()).isPresent(), status.name());
            assertEquals(inUse, capability.findMembership(5L, 7L).isPresent(), status.name());
            assertEquals(inUse, capability.findPrincipalshipByContext(7L, CONTEXT.toString()).isPresent(), status.name());
        }
    }

    private static TenantMember member() {
        TenantMember member = new TenantMember(7L, 5L, TenantMemberType.MEMBER);
        member.setId(9L);
        member.setContextId(CONTEXT);
        member.setAuthzVersion(3);
        return member;
    }

    private static TenantPrincipal principal() {
        TenantPrincipal principal = new TenantPrincipal(7L, 5L, PrincipalType.CUSTOMER);
        principal.setId(9L);
        principal.setContextId(CONTEXT);
        principal.setAuthzVersion(3);
        principal.setDisplayName("Customer");
        return principal;
    }

    private static Tenant tenant() {
        Tenant tenant = new Tenant("acme", "Acme");
        tenant.setId(7L);
        tenant.setStatus(TenantStatus.ACTIVE);
        return tenant;
    }
}
