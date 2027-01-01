/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.tenant.service;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import org.springframework.data.domain.PageRequest;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import io.brix.platform.tenant.core.IdGenerator;
import io.brix.platform.tenant.entity.BizUserProfile;
import io.brix.platform.tenant.entity.InstallationQuota;
import io.brix.platform.tenant.entity.Tenant;
import io.brix.platform.tenant.entity.TenantAuditLog;
import io.brix.platform.tenant.entity.TenantInvitation;
import io.brix.platform.tenant.entity.TenantInvitation.InvitationTargetType;
import io.brix.platform.tenant.entity.TenantMember;
import io.brix.platform.tenant.enums.InvitationInviterType;
import io.brix.platform.tenant.enums.InvitationPurpose;
import io.brix.platform.tenant.enums.InvitationStatus;
import io.brix.platform.tenant.enums.TenantMemberType;
import io.brix.platform.tenant.enums.TenantStatus;
import io.brix.platform.tenant.event.TenantFirstOwnerAcceptedEvent;
import io.brix.platform.tenant.internal.AcceptFirstOwnerInvitationCommand;
import io.brix.platform.tenant.internal.CreateFirstOwnerInvitationCommand;
import io.brix.platform.tenant.internal.FirstOwnerAcceptanceResult;
import io.brix.platform.tenant.internal.FirstOwnerInvitationView;
import io.brix.platform.tenant.internal.ResendFirstOwnerInvitationCommand;
import io.brix.platform.tenant.internal.RevokeFirstOwnerInvitationCommand;
import io.brix.platform.tenant.internal.TenantAdministrationException;
import io.brix.platform.tenant.internal.TenantAdministrationException.Code;
import io.brix.platform.tenant.repository.BizUserProfileRepository;
import io.brix.platform.tenant.repository.InstallationQuotaRepository;
import io.brix.platform.tenant.repository.TenantAuditLogRepository;
import io.brix.platform.tenant.repository.TenantInvitationRepository;
import io.brix.platform.tenant.repository.TenantMemberRepository;
import io.brix.platform.tenant.repository.TenantRepository;
import io.brix.platform.tenant.security.SecretHashing;
import io.runtime.sdk.capability.EventBusCapability;
import io.runtime.sdk.capability.FirstOwnerInviteeIdentitySetupCapability;
import io.runtime.sdk.capability.NotificationCapability;
import io.runtime.sdk.capability.NotificationTemplateKeys;

/**
 * FIRST_OWNER invitation workflow owned by {@code platform-tenant}.
 *
 * <p>Every flow locks its rows in one order: the invitation, the tenant, the installation quota (multi-tenant §5.7).
 * An administrator resends an invitation while its invitee accepts it: with one order the second waits for the first
 * and is answered by what it left; with two orders each held what the other needed, and PostgreSQL ended one of them as
 * a deadlock. So a flow that holds the tenant only reads whether an invitation is pending
 * (standard-link queue item 43, 43a, D274).</p>
 *
 * @author Brix Platform Team
 * @since 3.2.0
 */
public class FirstOwnerInvitationService {

    private static final Duration DEFAULT_TTL = Duration.ofHours(24);

    private final TenantInvitationRepository invitationRepository;
    private final TenantRepository tenantRepository;
    private final TenantMemberRepository tenantMemberRepository;
    private final FirstOwnerInviteeIdentitySetupCapability inviteeIdentitySetupCapability;
    private final InstallationQuotaRepository installationQuotaRepository;
    private final BizUserProfileRepository profileRepository;
    private final EventBusCapability eventBusCapability;
    private final TenantAuditLogRepository auditLogRepository;
    private final InvitationMail mail;
    private final IdGenerator idGenerator;
    private final ObjectMapper objectMapper;

    /**
     * Creates the FIRST_OWNER invitation service.
     */
    public FirstOwnerInvitationService(
            TenantInvitationRepository invitationRepository,
            TenantRepository tenantRepository,
            TenantMemberRepository tenantMemberRepository,
            FirstOwnerInviteeIdentitySetupCapability inviteeIdentitySetupCapability,
            InstallationQuotaRepository installationQuotaRepository,
            BizUserProfileRepository profileRepository,
            EventBusCapability eventBusCapability,
            TenantAuditLogRepository auditLogRepository,
            Optional<NotificationCapability> notificationCapability,
            IdGenerator idGenerator,
            ObjectMapper objectMapper,
            String inviteBaseUrl) {
        this.invitationRepository = invitationRepository;
        this.tenantRepository = tenantRepository;
        this.tenantMemberRepository = tenantMemberRepository;
        this.inviteeIdentitySetupCapability = inviteeIdentitySetupCapability;
        this.installationQuotaRepository = installationQuotaRepository;
        this.profileRepository = profileRepository;
        this.eventBusCapability = eventBusCapability;
        this.auditLogRepository = auditLogRepository;
        this.mail = new InvitationMail(notificationCapability, inviteBaseUrl);
        this.idGenerator = idGenerator;
        this.objectMapper = objectMapper;
    }

    /**
     * Creates one pending FIRST_OWNER invitation and sends it through
     * NotificationCapability before the transaction commits.
     *
     * @param command create command
     * @return invitation view without token material
     */
    public FirstOwnerInvitationView create(CreateFirstOwnerInvitationCommand command) {
        Tenant tenant = lockTenant(command.tenantId());
        requirePendingTenant(tenant);
        // Only read: the tenant's row keeps two creations apart, and who holds the invitation may be waiting for it.
        if (hasPendingFirstOwnerInvitation(command.tenantId())) {
            throw new TenantAdministrationException(Code.FIRST_OWNER_INVITATION_EXISTS);
        }
        InvitationMail.Token token = InvitationMail.newToken();
        TenantInvitation invitation = newFirstOwnerInvitation(
            command.tenantId(),
            command.inviteeEmail(),
            command.platformOperatorRef(),
            token.hash());
        invitation = invitationRepository.save(invitation);
        boolean setupSent = IdentitySetupErrors.asTheTenants(() -> inviteeIdentitySetupCapability.sendSetupIfRequired(
            command.tenantId(),
            command.inviteeEmail(),
            command.platformOperatorRef(),
            command.locale()));
        if (!setupSent) {
            sendInvitation(command.tenantId(), command.inviteeEmail(), token, command.locale());
        }
        return view(invitation);
    }

    /**
     * Returns the latest FIRST_OWNER invitation without exposing token material.
     *
     * @param tenantId tenant identifier
     * @return latest invitation view when one exists
     */
    public Optional<FirstOwnerInvitationView> latest(Long tenantId) {
        if (tenantId == null) {
            throw new IllegalArgumentException("tenantId is required");
        }
        tenantRepository.findById(tenantId)
            .orElseThrow(() -> new TenantAdministrationException(Code.TENANT_NOT_FOUND));
        return invitationRepository.findLatestByTenantAndPurpose(
                tenantId,
                InvitationPurpose.FIRST_OWNER,
                PageRequest.of(0, 1))
            .stream()
            .findFirst()
            .map(FirstOwnerInvitationService::view);
    }

    /**
     * Revokes the current pending FIRST_OWNER invitation and sends a replacement.
     *
     * @param command resend command
     * @return replacement invitation view without token material
     */
    public FirstOwnerInvitationView resend(ResendFirstOwnerInvitationCommand command) {
        Optional<TenantInvitation> pending = lockPendingFirstOwnerInvitation(command.tenantId());
        Tenant tenant = lockTenant(command.tenantId());
        requirePendingTenant(tenant);
        TenantInvitation existing = pending
            .orElseThrow(() -> new TenantAdministrationException(Code.FIRST_OWNER_INVITATION_MISSING));
        existing.revoke(OffsetDateTime.now());
        invitationRepository.save(existing);
        InvitationMail.Token token = InvitationMail.newToken();
        TenantInvitation replacement = newFirstOwnerInvitation(
            command.tenantId(),
            existing.getInviteeEmail(),
            command.platformOperatorRef(),
            token.hash());
        replacement = invitationRepository.save(replacement);
        String replacementInviteeEmail = replacement.getInviteeEmail();
        boolean setupSent = IdentitySetupErrors.asTheTenants(() -> inviteeIdentitySetupCapability.sendSetupIfRequired(
            command.tenantId(),
            replacementInviteeEmail,
            command.platformOperatorRef(),
            command.locale()));
        if (!setupSent) {
            sendInvitation(command.tenantId(), replacementInviteeEmail, token, command.locale());
        }
        return view(replacement);
    }

    /**
     * Revokes a pending FIRST_OWNER invitation. The row is locked before its status is read, so an invitation somebody
     * accepts at the same moment stays accepted and cannot be revoked.
     *
     * @param command revoke command
     */
    public void revoke(RevokeFirstOwnerInvitationCommand command) {
        TenantInvitation invitation = invitationRepository.findByIdForUpdate(command.invitationId())
            .orElseThrow(() -> new TenantAdministrationException(Code.FIRST_OWNER_INVITATION_MISSING));
        if (!invitation.getTenantId().equals(command.tenantId())
                || invitation.getInvitationPurpose() != InvitationPurpose.FIRST_OWNER
                || invitation.getStatus() != InvitationStatus.PENDING) {
            throw new TenantAdministrationException(Code.FIRST_OWNER_INVITATION_NOT_REVOKABLE);
        }
        invitation.revoke(OffsetDateTime.now());
        invitationRepository.save(invitation);
    }

    /**
     * Accepts a FIRST_OWNER invitation in one local Data Owner transaction.
     *
     * @param command acceptance command
     * @return acceptance result
     */
    public FirstOwnerAcceptanceResult accept(AcceptFirstOwnerInvitationCommand command) {
        OffsetDateTime now = OffsetDateTime.now();
        TenantInvitation invitation = invitationRepository.findByTokenHashForUpdate(
                SecretHashing.sha256Base64Url(command.invitationToken()))
            .orElseThrow(() -> new TenantAdministrationException(Code.FIRST_OWNER_INVITATION_INVALID));
        validateAcceptanceInvitation(invitation, now);
        String identityEmail = IdentitySetupErrors.asTheTenants(
            () -> inviteeIdentitySetupCapability.requireIdentityEmail(command.identityId()));
        validateAcceptanceIdentityEmail(invitation, identityEmail);

        Tenant tenant = lockTenant(invitation.getTenantId());
        requirePendingTenant(tenant);
        InstallationQuota quota = lockInstallationQuota();
        if (tenantMemberRepository.existsActiveOwnerByTenantId(tenant.getId())) {
            throw new TenantAdministrationException(Code.FIRST_OWNER_ALREADY_EXISTS);
        }
        if (!quota.hasAvailableSlot()) {
            // Standard-link queue item 39, 39g (D266, D269): the contract's own code, answered 409, where a
            // QuotaExceededException, no BrixException, was answered 500.
            throw new TenantAdministrationException(Code.INSTALLATION_QUOTA_EXCEEDED);
        }

        quota.reserveSlot();
        installationQuotaRepository.save(quota);

        TenantMember ownerMember = new TenantMember(
            tenant.getId(),
            command.identityId(),
            TenantMemberType.OWNER);
        ownerMember.setId(idGenerator.nextId());
        ownerMember = tenantMemberRepository.save(ownerMember);
        tenantMemberRepository.flush();

        BizUserProfile profile = new BizUserProfile();
        profile.setId(idGenerator.nextId());
        profile.setTenantId(tenant.getId());
        profile.setMemberId(ownerMember.getId());
        profile.setPreferences("{}");
        profile.setExtended("{}");
        profile = profileRepository.save(profile);

        tenant.activate();
        tenantRepository.save(tenant);
        invitation.accept(now);
        invitationRepository.save(invitation);
        publishFirstOwnerAccepted(invitation, ownerMember, profile);
        writeAudit(invitation, ownerMember, profile, now);

        return new FirstOwnerAcceptanceResult(
            tenant.getId(),
            ownerMember.getId(),
            profile.getId(),
            tenant.getStatus().name());
    }

    /**
     * Sends the acceptance link after the invitee has set up their account. The raw token is reissued, because only its
     * hash is stored. An invitation whose time is up is passed over, and so is a tenant that does not wait for its
     * first owner any more.
     *
     * @param invitation the pending FIRST_OWNER invitation, which the caller has locked
     */
    void sendAfterSetup(TenantInvitation invitation) {
        OffsetDateTime now = OffsetDateTime.now();
        if (!invitation.isPendingNow(now)) {
            return;
        }
        Tenant tenant = lockTenant(invitation.getTenantId());
        if (tenant.getStatus() != TenantStatus.PENDING_ACTIVATION
                || tenantMemberRepository.existsActiveOwnerByTenantId(tenant.getId())) {
            return;
        }
        InvitationMail.Token token = InvitationMail.newToken();
        invitation.setTokenHash(token.hash());
        invitation.setExpiresAt(now.plus(DEFAULT_TTL));
        TenantInvitation renewed = invitationRepository.save(invitation);
        sendInvitation(renewed.getTenantId(), renewed.getInviteeEmail(), token, null);
    }

    private TenantInvitation newFirstOwnerInvitation(
            Long tenantId,
            String inviteeEmail,
            String platformOperatorRef,
            String tokenHash) {
        TenantInvitation invitation = new TenantInvitation();
        invitation.setId(idGenerator.nextId());
        invitation.setTenantId(tenantId);
        invitation.setTargetType(InvitationTargetType.MEMBER);
        invitation.setTargetRole(TenantMemberType.OWNER);
        invitation.setInvitationPurpose(InvitationPurpose.FIRST_OWNER);
        invitation.setInviterType(InvitationInviterType.PLATFORM_ADMIN);
        invitation.setPlatformOperatorRef(platformOperatorRef);
        invitation.setInviteeEmail(normalizeEmail(inviteeEmail));
        invitation.setTokenHash(tokenHash);
        invitation.setStatus(InvitationStatus.PENDING);
        invitation.setExpiresAt(OffsetDateTime.now().plus(DEFAULT_TTL));
        return invitation;
    }

    private Tenant lockTenant(Long tenantId) {
        return tenantRepository.findByIdForUpdate(tenantId)
            .orElseThrow(() -> new TenantAdministrationException(Code.TENANT_NOT_FOUND));
    }

    private InstallationQuota lockInstallationQuota() {
        return installationQuotaRepository
            .findByInstallationIdForUpdate(InstallationQuota.DEFAULT_INSTALLATION_ID)
            .orElseGet(() -> installationQuotaRepository.saveAndFlush(new InstallationQuota(
                InstallationQuota.DEFAULT_INSTALLATION_ID,
                InstallationQuota.DEFAULT_TENANT_QUOTA,
                0)));
    }

    private boolean hasPendingFirstOwnerInvitation(Long tenantId) {
        return invitationRepository.existsByTenantIdAndInvitationPurposeAndStatus(
            tenantId,
            InvitationPurpose.FIRST_OWNER,
            InvitationStatus.PENDING);
    }

    /**
     * Locks the tenant's pending FIRST_OWNER invitation, before the tenant. A read that waited for the lock finds
     * nothing when the holder ended the invitation; if another one is pending since, as after another administrator's
     * resend, it is that one's turn. Every further turn follows a change somebody else committed, and the unit of
     * work's deadline ends them all.
     */
    private Optional<TenantInvitation> lockPendingFirstOwnerInvitation(Long tenantId) {
        Optional<TenantInvitation> locked;
        do {
            locked = invitationRepository.findLatestByTenantAndPurposeForUpdate(
                    tenantId,
                    InvitationPurpose.FIRST_OWNER,
                    InvitationStatus.PENDING,
                    PageRequest.of(0, 1))
                .stream()
                .findFirst();
        } while (locked.isEmpty() && hasPendingFirstOwnerInvitation(tenantId));
        return locked;
    }

    private static void requirePendingTenant(Tenant tenant) {
        if (tenant.getStatus() != TenantStatus.PENDING_ACTIVATION) {
            throw new TenantAdministrationException(Code.TENANT_NOT_PENDING_ACTIVATION);
        }
    }

    private static void validateAcceptanceInvitation(
            TenantInvitation invitation,
            OffsetDateTime now) {
        if (invitation.getInvitationPurpose() != InvitationPurpose.FIRST_OWNER
                || invitation.getTargetRole() != TenantMemberType.OWNER
                || !invitation.isPendingNow(now)) {
            throw new TenantAdministrationException(Code.FIRST_OWNER_INVITATION_NOT_ACCEPTABLE);
        }
    }

    private static void validateAcceptanceIdentityEmail(
            TenantInvitation invitation,
            String identityEmail) {
        if (!normalizeEmail(invitation.getInviteeEmail()).equals(normalizeEmail(identityEmail))) {
            throw new TenantAdministrationException(Code.FIRST_OWNER_INVITATION_EMAIL_MISMATCH);
        }
    }

    private void sendInvitation(
            Long tenantId,
            String inviteeEmail,
            InvitationMail.Token token,
            String locale) {
        mail.send(tenantId, inviteeEmail, NotificationTemplateKeys.TENANT_OWNER_INVITATION_INITIAL, locale, token,
            Map.of());
    }

    private void publishFirstOwnerAccepted(
            TenantInvitation invitation,
            TenantMember ownerMember,
            BizUserProfile profile) {
        eventBusCapability.publishIntegration(new TenantFirstOwnerAcceptedEvent(
            invitation.getTenantId(),
            ownerMember.getId(),
            profile.getId(),
            invitation.getId()));
    }

    private void writeAudit(
            TenantInvitation invitation,
            TenantMember ownerMember,
            BizUserProfile profile,
            OffsetDateTime now) {
        TenantAuditLog audit = new TenantAuditLog();
        audit.setId(idGenerator.nextId());
        audit.setTenantId(invitation.getTenantId());
        audit.setActorRefId(ownerMember.getIdentityId());
        audit.setAction("FIRST_OWNER_ACCEPTED");
        audit.setResourceType("TENANT_INVITATION");
        audit.setResourceId(String.valueOf(invitation.getId()));
        audit.setDescription("FIRST_OWNER invitation accepted and tenant activated");
        audit.setContext(toJson(Map.of(
            "memberId", ownerMember.getId(),
            "profileId", profile.getId(),
            "tenantStatus", TenantStatus.ACTIVE.name())));
        audit.setSuccess(true);
        audit.setCreatedAt(now);
        auditLogRepository.save(audit);
    }

    private String toJson(Map<String, Object> payload) {
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (JacksonException ex) {
            throw new TenantAdministrationException(Code.TENANT_EVENT_SERIALIZATION_FAILED, ex);
        }
    }

    private static FirstOwnerInvitationView view(TenantInvitation invitation) {
        return new FirstOwnerInvitationView(
            invitation.getId(),
            invitation.getTenantId(),
            invitation.getInviteeEmail(),
            invitation.getStatus().name(),
            invitation.getExpiresAt());
    }

    private static String normalizeEmail(String email) {
        if (email == null || email.isBlank()) {
            throw new IllegalArgumentException("email is required");
        }
        return email.trim().toLowerCase(Locale.ROOT);
    }
}
