/*
 * Copyright 2026 Brix Platform Authors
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
package io.brix.platform.tenant.service;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.stream.Collectors;

import io.brix.platform.tenant.core.IdGenerator;
import io.brix.platform.tenant.entity.Tenant;
import io.brix.platform.tenant.entity.TenantAuditLog;
import io.brix.platform.tenant.entity.TenantInvitation;
import io.brix.platform.tenant.entity.TenantMember;
import io.brix.platform.tenant.entity.TenantPrincipal;
import io.brix.platform.tenant.enums.InvitationPurpose;
import io.brix.platform.tenant.enums.TenantStatus;
import io.brix.platform.tenant.repository.TenantAuditLogRepository;
import io.brix.platform.tenant.repository.TenantInvitationRepository;
import io.brix.platform.tenant.repository.TenantMemberRepository;
import io.brix.platform.tenant.repository.TenantPrincipalRepository;
import io.brix.platform.tenant.repository.TenantRepository;
import io.brix.platform.tenant.security.SecretHashing;
import io.runtime.sdk.capability.TenantAccessCapability;
import io.runtime.sdk.capability.TenantAccessCapability.TenantMembershipRecord;
import io.runtime.sdk.capability.TenantAccessCapability.TenantPrincipalRecord;
import io.runtime.sdk.capability.UnitOfWork;

/**
 * Tenant-owned implementation for identity-driven tenant context discovery.
 *
 * <p>This bean owns only tenant membership/principalship reads and the tenant's
 * record of a confirmation. Global identity
 * credential and platform-admin state live behind
 * {@code IdentityAccountCapability} in platform-identity.</p>
 *
 * @author Brix Platform Team
 * @since 3.2.0
 */
public class TenantAccessCapabilityImpl implements TenantAccessCapability {

    private final TenantMemberRepository memberRepository;
    private final TenantPrincipalRepository principalRepository;
    private final TenantRepository tenantRepository;
    private final TenantInvitationRepository invitationRepository;
    private final TenantAuditLogRepository auditRepository;
    private final IdGenerator idGenerator;
    private final UnitOfWork unitOfWork;

    public TenantAccessCapabilityImpl(TenantMemberRepository memberRepository,
                                      TenantPrincipalRepository principalRepository,
                                      TenantRepository tenantRepository,
                                      TenantInvitationRepository invitationRepository,
                                      TenantAuditLogRepository auditRepository,
                                      IdGenerator idGenerator,
                                      UnitOfWork unitOfWork) {
        this.memberRepository = memberRepository;
        this.principalRepository = principalRepository;
        this.tenantRepository = tenantRepository;
        this.invitationRepository = invitationRepository;
        this.auditRepository = auditRepository;
        this.idGenerator = idGenerator;
        this.unitOfWork = unitOfWork;
    }

    /**
     * Shows an invitation to the hosted invitation page before the invitee signs in. It reads only; the acceptance
     * entry locks the invitation and the tenant and checks everything anew (multi-tenant §5.7).
     */
    @Override
    public Optional<PendingInvitationRecord> findPendingInvitation(String invitationToken) {
        return pendingInvitation(invitationToken, (invitation, tenant) -> new PendingInvitationRecord(tenant.getId(),
            tenant.getName(), invitation.getInviteeEmail(), switch (invitation.getInvitationPurpose()) {
                case FIRST_OWNER -> InvitationKind.FIRST_OWNER;
                case TENANT_MEMBER -> InvitationKind.MEMBER;
            }));
    }

    @Override
    @Deprecated(since = "3.4.0", forRemoval = true)
    @SuppressWarnings("removal")
    public Optional<FirstOwnerInvitationRecord> findPendingFirstOwnerInvitation(String invitationToken) {
        return pendingInvitation(invitationToken, (invitation, tenant) ->
            invitation.getInvitationPurpose() != InvitationPurpose.FIRST_OWNER ? null : new FirstOwnerInvitationRecord(
                tenant.getId(), tenant.getName(), invitation.getInviteeEmail(), invitation.getExpiresAt().toInstant()));
    }

    private <R> Optional<R> pendingInvitation(String token, BiFunction<TenantInvitation, Tenant, R> shown) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        OffsetDateTime now = OffsetDateTime.now();
        // Hashed exactly as the acceptance entry hashes it.
        String tokenHash = SecretHashing.sha256Base64Url(token);
        return unitOfWork.readOnly(() -> invitationRepository.findByTokenHash(tokenHash)
            .filter(invitation -> invitation.isPendingNow(now))
            .flatMap(invitation -> tenantRepository.findById(invitation.getTenantId())
                .filter(tenant -> switch (invitation.getInvitationPurpose()) {
                    case FIRST_OWNER -> tenant.getStatus() == TenantStatus.PENDING_ACTIVATION;
                    case TENANT_MEMBER -> tenant.isInUse();
                })
                .map(tenant -> shown.apply(invitation, tenant))));
    }

    @Override
    public List<TenantMembershipRecord> getActiveMemberships(Long identityId, DiscoveryContext context) {
        return unitOfWork.readOnly(() -> getActiveMembershipsInUnitOfWork(identityId));
    }

    private List<TenantMembershipRecord> getActiveMembershipsInUnitOfWork(Long identityId) {
        List<TenantMember> members = memberRepository.findActiveByIdentityId(identityId);
        if (members.isEmpty()) {
            return List.of();
        }

        // Batch load tenant info
        List<Long> tenantIds = members.stream()
                .map(TenantMember::getTenantId)
                .distinct()
                .collect(Collectors.toList());
        Map<Long, Tenant> tenantMap = tenantRepository.findAllById(tenantIds).stream()
                .collect(Collectors.toMap(Tenant::getId, Function.identity()));

        List<TenantMembershipRecord> records = new ArrayList<>();
        for (TenantMember m : members) {
            membership(m, Optional.ofNullable(tenantMap.get(m.getTenantId()))).ifPresent(records::add);
        }
        return records;
    }

    @Override
    public Optional<TenantMembershipRecord> findMembership(Long identityId, Long tenantId) {
        return unitOfWork.readOnly(() -> memberRepository.findByTenantIdAndIdentityId(tenantId, identityId)
                .flatMap(m -> membership(m, tenantRepository.findById(tenantId))));
    }

    @Override
    public Optional<TenantMembershipRecord> recordReverification(Long identityId, Long tenantId) {
        return unitOfWork.required(() -> {
            Optional<TenantMembershipRecord> membership = memberRepository.findByTenantIdAndIdentityId(tenantId, identityId)
                    .flatMap(m -> membership(m, tenantRepository.findById(tenantId)));
            membership.ifPresent(member -> {
                TenantAuditLog record = new TenantAuditLog();
                record.setId(idGenerator.nextId());
                record.setTenantId(tenantId);
                record.setActorRefId(member.memberId());
                record.setAction("MEMBER_REVERIFIED");
                record.setResourceType("TENANT_MEMBER");
                record.setResourceId(Long.toString(member.memberId()));
                auditRepository.saveAndFlush(record);
            });
            return membership;
        });
    }

    @Override
    public Optional<TenantMembershipRecord> findMembershipByContext(Long tenantId, String contextId) {
        return parseUuid(contextId).flatMap(id -> unitOfWork.readOnly(() -> memberRepository.findByContextId(id)
                .filter(m -> m.getTenantId().equals(tenantId))
                .flatMap(m -> membership(m, tenantRepository.findById(tenantId)))));
    }

    @Override
    public Optional<TenantPrincipalRecord> findPrincipalshipByContext(Long tenantId, String contextId) {
        return parseUuid(contextId).flatMap(id -> unitOfWork.readOnly(() -> principalRepository.findByContextId(id)
                .filter(TenantPrincipal::isActive)
                .filter(p -> p.getTenantId().equals(tenantId))
                .flatMap(p -> tenantRepository.findById(tenantId).filter(Tenant::isInUse)
                        .map(tenant -> new TenantPrincipalRecord(
                        p.getId(), p.getTenantId(), tenant.getCode(), tenant.getName(),
                        p.getIdentityId(), p.getPrincipalType().name(), p.getDisplayName(),
                        p.getStatus().name(),
                        p.getLastAccessAt() != null ? p.getLastAccessAt().toInstant() : null,
                        p.getContextId() != null ? p.getContextId().toString() : null,
                        p.getAuthzVersion() != null ? p.getAuthzVersion() : 1L)))));
    }

    /**
     * The one place that judges whether a member gets into their tenant: an active member, of a tenant in use. The
     * login, the choice of a tenant, a switch, the renewal of a session and the check of every token all ask here
     * (multi-tenant §6.3, §8.1), so a member or a tenant out of use is kept out from the next call on.
     */
    private static Optional<TenantMembershipRecord> membership(TenantMember m, Optional<Tenant> itsTenant) {
        return itsTenant.filter(tenant -> m.isActive() && tenant.isInUse()).map(tenant -> new TenantMembershipRecord(
                m.getId(),
                m.getTenantId(),
                tenant.getCode(),
                tenant.getName(),
                m.getIdentityId(),
                m.getMemberType().name(),
                m.getStatus().name(),
                m.getJoinedAt() != null ? m.getJoinedAt().toInstant() : null,
                m.getContextId() != null ? m.getContextId().toString() : null,
                m.getAuthzVersion() != null ? m.getAuthzVersion() : 1L));
    }

    private static Optional<UUID> parseUuid(String value) {
        if (value == null || value.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.of(UUID.fromString(value));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }
}
