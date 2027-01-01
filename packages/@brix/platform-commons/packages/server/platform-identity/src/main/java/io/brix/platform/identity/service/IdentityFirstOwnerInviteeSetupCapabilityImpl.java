/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 */
package io.brix.platform.identity.service;

import java.net.URI;
import java.net.URISyntaxException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.Collection;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;

import org.springframework.web.util.UriComponentsBuilder;

import io.brix.platform.identity.core.IdGenerator;
import io.brix.platform.identity.entity.Identity;
import io.brix.platform.identity.entity.PlatformAdmin;
import io.brix.platform.identity.entity.SetupToken;
import io.brix.platform.identity.enums.IdentityStatus;
import io.brix.platform.identity.repository.IdentityRepository;
import io.brix.platform.identity.repository.PlatformAdminRepository;
import io.brix.platform.identity.repository.SetupTokenRepository;
import io.brix.platform.identity.security.SecretHashing;
import io.runtime.sdk.capability.FirstOwnerInviteeIdentitySetupCapability;
import io.runtime.sdk.capability.FirstOwnerInviteeIdentitySetupCapability.IdentitySetupException;
import io.runtime.sdk.capability.FirstOwnerInviteeIdentitySetupCapability.IdentitySetupException.Code;
import io.runtime.sdk.capability.NotificationCapability;
import io.runtime.sdk.capability.NotificationRequest;
import io.runtime.sdk.capability.NotificationTemplateKeys;
import io.runtime.sdk.capability.UnitOfWork;

/**
 * Identity-owned implementation for FIRST_OWNER invitee setup.
 *
 * <p>platform-tenant still calls this capability directly instead of through a runtime entry, so
 * every method opens the identity owner's own unit of work: the tenant transaction is suspended and
 * identity rows commit independently of it (root blueprint BRX-RS-DATA-029).</p>
 */
public class IdentityFirstOwnerInviteeSetupCapabilityImpl implements FirstOwnerInviteeIdentitySetupCapability {

    private static final Duration DEFAULT_TTL = Duration.ofHours(24);
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final IdentityRepository identityRepository;
    private final PlatformAdminRepository platformAdminRepository;
    private final SetupTokenRepository setupTokenRepository;
    private final Optional<NotificationCapability> notificationCapability;
    private final IdGenerator idGenerator;
    private final String setupBaseUrl;
    private final UnitOfWork unitOfWork;

    public IdentityFirstOwnerInviteeSetupCapabilityImpl(
            IdentityRepository identityRepository,
            PlatformAdminRepository platformAdminRepository,
            SetupTokenRepository setupTokenRepository,
            Optional<NotificationCapability> notificationCapability,
            IdGenerator idGenerator,
            String setupBaseUrl,
            UnitOfWork unitOfWork) {
        this.identityRepository = identityRepository;
        this.platformAdminRepository = platformAdminRepository;
        this.setupTokenRepository = setupTokenRepository;
        this.notificationCapability = notificationCapability;
        this.idGenerator = idGenerator;
        this.setupBaseUrl = setupBaseUrl;
        this.unitOfWork = Objects.requireNonNull(unitOfWork, "unitOfWork must not be null");
    }

    @Override
    public boolean sendSetupIfRequired(
            Long tenantId,
            String inviteeEmail,
            String platformOperatorRef,
            String locale) {
        return unitOfWork.required(() -> sendSetupInUnitOfWork(tenantId, inviteeEmail, platformOperatorRef, locale));
    }

    @Override
    public String requireIdentityEmail(Long identityId) {
        return unitOfWork.readOnly(() -> {
            Identity identity = identityRepository.findById(identityId)
                .orElseThrow(() -> new IdentitySetupException(Code.IDENTITY_NOT_FOUND));
            refuseAdministrator(identityId);
            return identity.getEmail();
        });
    }

    @Override
    public String requireActiveIdentityEmail(Long identityId) {
        return unitOfWork.readOnly(() -> {
            Identity identity = identityRepository.findById(identityId)
                .orElseThrow(() -> new IdentitySetupException(Code.IDENTITY_NOT_FOUND));
            if (identity.getStatus() != IdentityStatus.ACTIVE) {
                throw new IdentitySetupException(identity.getStatus() == IdentityStatus.PENDING_SETUP
                    ? Code.INVITEE_NOT_SET_UP : Code.INVITEE_ACCOUNT_CLOSED);
            }
            return normalizeEmail(identity.getEmail());
        });
    }

    @Override
    public Map<Long, String> findIdentityEmails(Collection<Long> identityIds) {
        if (identityIds.isEmpty()) {
            return Map.of();
        }
        return unitOfWork.readOnly(() -> identityRepository.findAddresses(identityIds).stream()
            .collect(Collectors.toMap(IdentityRepository.Address::getId, IdentityRepository.Address::getEmail)));
    }

    @Override
    public Optional<Long> findIdentityId(String email) {
        return unitOfWork.readOnly(() -> identityRepository.findIdByEmail(normalizeEmail(email)));
    }

    private boolean sendSetupInUnitOfWork(
            Long tenantId,
            String inviteeEmail,
            String platformOperatorRef,
            String locale) {
        Identity identity = findOrCreateInviteeIdentity(inviteeEmail);
        refuseAdministrator(identity.getId());
        if (identity.getStatus() != IdentityStatus.PENDING_SETUP && identity.getStatus() != IdentityStatus.ACTIVE) {
            throw new IdentitySetupException(Code.INVITEE_ACCOUNT_CLOSED);
        }
        if (!identity.needsStaffCredentials()) {
            return false;
        }
        sendSetup(tenantId, identity.getEmail(), issueTenantOwnerSetupToken(identity.getId(), platformOperatorRef), locale);
        return true;
    }

    /** An active platform administrator is no tenant's member (super-admin SA-8, BRX-SA-TENANT-002). */
    private void refuseAdministrator(Long identityId) {
        if (platformAdminRepository.findByIdentityId(identityId).filter(PlatformAdmin::isActive).isPresent()) {
            throw new IdentitySetupException(Code.INVITEE_ADMINISTERS_PLATFORM);
        }
    }

    /**
     * The identity with this address, its row locked: before its links' rows, as in every other setup. Whose address has
     * changed until the lock was free is not the one who is invited.
     */
    private Identity findOrCreateInviteeIdentity(String inviteeEmail) {
        String email = normalizeEmail(inviteeEmail);
        Optional<Identity> known = identityRepository.findIdByEmail(email).flatMap(identityRepository::findByIdForUpdate)
            .filter(identity -> email.equals(normalizeEmail(identity.getEmail())));
        if (known.isPresent()) {
            return known.get();
        }
        Identity identity = new Identity(email, email);
        identity.setId(idGenerator.nextId());
        identity.setStatus(IdentityStatus.PENDING_SETUP);
        identity.setPasswordHash(null);
        identity.setMfaEnabled(false);
        identity = identityRepository.save(identity);
        identityRepository.flush();
        return identity;
    }

    private String issueTenantOwnerSetupToken(Long identityId, String platformOperatorRef) {
        setupTokenRepository.markActiveTokensUsed(
            identityId,
            SetupTokenPurposes.TENANT_FIRST_OWNER_SETUP,
            OffsetDateTime.now());
        TokenPair tokenPair = newTokenPair();
        SetupToken token = new SetupToken();
        token.setId(idGenerator.nextId());
        token.setIdentityId(identityId);
        token.setPurpose(SetupTokenPurposes.TENANT_FIRST_OWNER_SETUP);
        token.setTokenHash(tokenPair.hash());
        token.setExpiresAt(OffsetDateTime.now().plus(DEFAULT_TTL));
        token.setCreatedBy(identityIdFromOperatorRef(platformOperatorRef).orElse(null));
        setupTokenRepository.save(token);
        return tokenPair.raw();
    }

    private void sendSetup(
            Long tenantId,
            String inviteeEmail,
            String rawToken,
            String locale) {
        NotificationCapability notification = notificationCapability.orElseThrow(
            () -> new IdentitySetupException(Code.NOTIFICATION_PROVIDER_MISSING));
        // The token rides in the fragment: browsers never send it to a server or in a Referer, and
        // the hosted setup page reads it into memory only (frontend BRX-FE-ROUTE-004, FE-7).
        String setupUrl = UriComponentsBuilder.fromUriString(requireBaseUrl(setupBaseUrl))
            .fragment("token=" + rawToken)
            .build(true)
            .toUriString();
        notification.send(new NotificationRequest(
            tenantId,
            inviteeEmail,
            NotificationTemplateKeys.TENANT_OWNER_SETUP_INITIAL,
            locale,
            Map.of("setupUrl", setupUrl)));
    }

    private static String requireBaseUrl(String value) {
        if (value == null || value.isBlank()) {
            throw new IdentitySetupException(Code.BASE_URL_NOT_CONFIGURED);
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
                throw new IdentitySetupException(Code.BASE_URL_INVALID);
            }
            return normalized;
        } catch (URISyntaxException ex) {
            throw new IdentitySetupException(Code.BASE_URL_INVALID);
        }
    }

    /** Invitee setup opens the hosted setup page, never a page under /platform/** (BRX-IA-ONBOARD-002). */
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

    private static String normalizeEmail(String email) {
        if (email == null || email.isBlank()) {
            throw new IllegalArgumentException("email is required");
        }
        return email.trim().toLowerCase(Locale.ROOT);
    }

    private static Optional<Long> identityIdFromOperatorRef(String platformOperatorRef) {
        if (platformOperatorRef == null || !platformOperatorRef.startsWith("platform-identity:")) {
            return Optional.empty();
        }
        try {
            return Optional.of(Long.valueOf(platformOperatorRef.substring("platform-identity:".length())));
        } catch (NumberFormatException ex) {
            return Optional.empty();
        }
    }

    private static TokenPair newTokenPair() {
        byte[] bytes = new byte[32];
        SECURE_RANDOM.nextBytes(bytes);
        String raw = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        return new TokenPair(raw, SecretHashing.sha256Base64Url(raw));
    }

    private record TokenPair(String raw, String hash) {
    }
}
