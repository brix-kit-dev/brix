/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.tenant.service;

import java.net.URI;
import java.net.URISyntaxException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import org.springframework.data.domain.PageRequest;
import org.springframework.web.util.UriComponentsBuilder;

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
import io.runtime.sdk.capability.FirstOwnerInviteeIdentitySetupCapability.IdentitySetupException;
import io.runtime.sdk.capability.NotificationCapability;
import io.runtime.sdk.capability.NotificationRequest;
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
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final TenantInvitationRepository invitationRepository;
    private final TenantRepository tenantRepository;
    private final TenantMemberRepository tenantMemberRepository;
    private final FirstOwnerInviteeIdentitySetupCapability inviteeIdentitySetupCapability;
    private final InstallationQuotaRepository installationQuotaRepository;
    private final BizUserProfileRepository profileRepository;
    private final EventBusCapability eventBusCapability;
    private final TenantAuditLogRepository auditLogRepository;
    private final Optional<NotificationCapability> notificationCapability;
    private final IdGenerator idGenerator;
    private final ObjectMapper objectMapper;
    private final String inviteBaseUrl;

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
        this.notificationCapability = notificationCapability;
        this.idGenerator = idGenerator;
        this.objectMapper = objectMapper;
        this.inviteBaseUrl = inviteBaseUrl;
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
        TokenPair tokenPair = newTokenPair();
        TenantInvitation invitation = newFirstOwnerInvitation(
            command.tenantId(),
            command.inviteeEmail(),
            command.platformOperatorRef(),
            tokenPair.hash());
        invitation = invitationRepository.save(invitation);
        boolean setupSent = withIdentitySetupErrors(() -> inviteeIdentitySetupCapability.sendSetupIfRequired(
            command.tenantId(),
            command.inviteeEmail(),
            command.platformOperatorRef(),
            command.locale()));
        if (!setupSent) {
            sendInvitation(command.tenantId(), command.inviteeEmail(), tokenPair.raw(), command.locale());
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
        TokenPair tokenPair = newTokenPair();
        TenantInvitation replacement = newFirstOwnerInvitation(
            command.tenantId(),
            existing.getInviteeEmail(),
            command.platformOperatorRef(),
            tokenPair.hash());
        replacement = invitationRepository.save(replacement);
        String replacementInviteeEmail = replacement.getInviteeEmail();
        boolean setupSent = withIdentitySetupErrors(() -> inviteeIdentitySetupCapability.sendSetupIfRequired(
            command.tenantId(),
            replacementInviteeEmail,
            command.platformOperatorRef(),
            command.locale()));
        if (!setupSent) {
            sendInvitation(command.tenantId(), replacementInviteeEmail, tokenPair.raw(), command.locale());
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
        String identityEmail = withIdentitySetupErrors(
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
     * Sends pending FIRST_OWNER acceptance links after the invitee identity
     * completes the governed setup flow. Raw invitation tokens are reissued here
     * because only token hashes are stored.
     *
     * @param identityId activated invitee identity id
     * @return invitations for which a new acceptance link was delivered
     */
    public List<FirstOwnerInvitationView> sendPendingInvitationsAfterSetup(Long identityId) {
        String inviteeEmail = withIdentitySetupErrors(
            () -> inviteeIdentitySetupCapability.requireActiveIdentityEmail(identityId));
        return invitationRepository.findPendingByInviteeEmailAndPurposeForUpdate(
                inviteeEmail,
                InvitationPurpose.FIRST_OWNER,
                InvitationStatus.PENDING)
            .stream()
            .map(invitation -> reissueAndSendInvitation(invitation, inviteeEmail))
            .toList();
    }

    private FirstOwnerInvitationView reissueAndSendInvitation(
            TenantInvitation invitation,
            String inviteeEmail) {
        Tenant tenant = lockTenant(invitation.getTenantId());
        requirePendingTenant(tenant);
        if (tenantMemberRepository.existsActiveOwnerByTenantId(tenant.getId())) {
            throw new TenantAdministrationException(Code.FIRST_OWNER_ALREADY_EXISTS);
        }
        TokenPair tokenPair = newTokenPair();
        invitation.setTokenHash(tokenPair.hash());
        invitation.setExpiresAt(OffsetDateTime.now().plus(DEFAULT_TTL));
        invitation = invitationRepository.save(invitation);
        sendInvitation(invitation.getTenantId(), inviteeEmail, tokenPair.raw(), null);
        return view(invitation);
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
            String rawToken,
            String locale) {
        NotificationCapability notification = notificationCapability.orElseThrow(
            () -> new TenantAdministrationException(Code.NOTIFICATION_PROVIDER_MISSING));
        // The token rides in the fragment: browsers never send it to a server or in a Referer, and
        // the hosted invitation page reads it into memory only (frontend BRX-FE-ROUTE-004, FE-7).
        String inviteUrl = UriComponentsBuilder.fromUriString(requireBaseUrl(
                inviteBaseUrl,
                Code.FIRST_OWNER_INVITE_BASE_URL_NOT_CONFIGURED,
                Code.FIRST_OWNER_INVITE_BASE_URL_INVALID))
            .fragment("token=" + rawToken)
            .build(true)
            .toUriString();
        notification.send(new NotificationRequest(
            tenantId,
            inviteeEmail,
            NotificationTemplateKeys.TENANT_OWNER_INVITATION_INITIAL,
            locale,
            Map.of("inviteUrl", inviteUrl)));
    }

    private static String requireBaseUrl(String value, Code missingCode, Code invalidCode) {
        if (value == null || value.isBlank()) {
            throw new TenantAdministrationException(missingCode);
        }
        String normalized = value.trim();
        try {
            URI uri = new URI(normalized);
            String scheme = uri.getScheme();
            if (scheme == null
                    || (!"https".equalsIgnoreCase(scheme) && !"http".equalsIgnoreCase(scheme))
                    || uri.getHost() == null
                    || containsTokenQuery(uri.getRawQuery())
                    || uri.getRawFragment() != null
                    || isPlatformConsolePath(uri.getPath())) {
                throw new TenantAdministrationException(invalidCode);
            }
            return normalized;
        } catch (URISyntaxException ex) {
            throw new TenantAdministrationException(invalidCode, ex);
        }
    }

    /**
     * The invitation opens the hosted invitation page of the identity protocol surface, never a
     * page under /platform/** (identity-auth BRX-IA-ONBOARD-002, multi-tenant 5.1 §11.3).
     */
    private static boolean isPlatformConsolePath(String path) {
        return path != null && (path.equals("/platform") || path.startsWith("/platform/"));
    }

    private static boolean containsTokenQuery(String rawQuery) {
        if (rawQuery == null || rawQuery.isBlank()) {
            return false;
        }
        for (String parameter : rawQuery.split("&")) {
            String name = parameter;
            int equals = parameter.indexOf('=');
            if (equals >= 0) {
                name = parameter.substring(0, equals);
            }
            if ("token".equalsIgnoreCase(name)) {
                return true;
            }
        }
        return false;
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

    private static TokenPair newTokenPair() {
        byte[] bytes = new byte[32];
        SECURE_RANDOM.nextBytes(bytes);
        String raw = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        return new TokenPair(raw, SecretHashing.sha256Base64Url(raw));
    }

    private record TokenPair(String raw, String hash) {
    }

    private static <T> T withIdentitySetupErrors(IdentitySetupCall<T> call) {
        try {
            return call.execute();
        } catch (IdentitySetupException ex) {
            throw new TenantAdministrationException(identitySetupCode(ex), ex);
        }
    }

    /**
     * The tenant's code for a failure of the identity owner's invitee setup: the same reason, now the tenant's
     * (standard-link queue item 39, 39c, D263). A code the identity owner never raises is the platform's own error.
     */
    private static Code identitySetupCode(IdentitySetupException failure) {
        return switch (String.valueOf(failure.code())) {
            case "FIRST_OWNER_IDENTITY_NOT_FOUND" -> Code.FIRST_OWNER_IDENTITY_NOT_FOUND;
            case "FIRST_OWNER_INVITEE_IDENTITY_NOT_ACTIVE" -> Code.FIRST_OWNER_INVITEE_IDENTITY_NOT_ACTIVE;
            case "FIRST_OWNER_INVITEE_IDENTITY_NOT_ELIGIBLE" -> Code.FIRST_OWNER_INVITEE_IDENTITY_NOT_ELIGIBLE;
            case "NOTIFICATION_PROVIDER_MISSING" -> Code.NOTIFICATION_PROVIDER_MISSING;
            case "FIRST_OWNER_SETUP_BASE_URL_NOT_CONFIGURED" -> Code.FIRST_OWNER_SETUP_BASE_URL_NOT_CONFIGURED;
            case "FIRST_OWNER_SETUP_BASE_URL_INVALID" -> Code.FIRST_OWNER_SETUP_BASE_URL_INVALID;
            default -> throw new IllegalStateException(
                "The identity owner raised a setup failure the tenant does not know: " + failure.code(), failure);
        };
    }

    @FunctionalInterface
    private interface IdentitySetupCall<T> {

        T execute();
    }
}
