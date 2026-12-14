/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.identity.service;

import java.security.SecureRandom;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.util.UriComponentsBuilder;

import io.brix.platform.audit.api.PlatformAuditActions;
import io.brix.platform.identity.bootstrap.SuperAdminBootstrapProperties;
import io.brix.platform.identity.core.IdGenerator;
import io.brix.platform.identity.entity.BootstrapState;
import io.brix.platform.identity.entity.Identity;
import io.brix.platform.identity.entity.PlatformAdmin;
import io.brix.platform.identity.entity.SetupToken;
import io.brix.platform.identity.enums.IdentityStatus;
import io.brix.platform.identity.enums.PlatformAdminRole;
import io.brix.platform.identity.enums.PlatformAdminStatus;
import io.brix.platform.identity.internal.BootstrapSessionCommand;
import io.brix.platform.identity.internal.BootstrapSessionView;
import io.brix.platform.identity.internal.BootstrapStatusView;
import io.brix.platform.identity.internal.CreateFirstPlatformAdminCommand;
import io.brix.platform.identity.internal.PlatformAdminCreationView;
import io.brix.platform.identity.internal.PlatformBootstrapAdministration;
import io.brix.platform.identity.internal.PlatformBootstrapAdministrationException;
import io.brix.platform.identity.internal.PlatformBootstrapAdministrationException.Code;
import io.brix.platform.identity.repository.BootstrapStateRepository;
import io.brix.platform.identity.repository.IdentityRepository;
import io.brix.platform.identity.repository.PlatformAdminRepository;
import io.brix.platform.identity.repository.SetupTokenRepository;
import io.brix.platform.identity.security.SecretHashing;
import io.runtime.sdk.capability.JwtIssuerCapability;
import io.runtime.sdk.capability.NotificationCapability;
import io.runtime.sdk.capability.NotificationRequest;
import io.runtime.sdk.capability.NotificationTemplateKeys;

/**
 * Owner-side implementation of the Bootstrap administration contract.
 *
 * <p>Every refusal is a {@link PlatformBootstrapAdministrationException} whose code declares its category (contract
 * 3.0.0; standard-link queue item 39, 39g, D269). A bootstrap state row that a verified session finds missing is no
 * refusal but a broken invariant: openSession writes it before it signs a session.</p>
 */
public class PlatformBootstrapAdministrationService implements PlatformBootstrapAdministration {

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final List<String> BOOTSTRAP_PERMISSIONS = List.of(
            "bootstrap:status",
            "bootstrap:session",
            "bootstrap:create-first-admin");
    private static final Logger log = LoggerFactory.getLogger(PlatformBootstrapAdministrationService.class);
    private static final String RESOURCE_TYPE_PLATFORM_ADMIN = resourceType(PlatformAdmin.class);
    private static final String RESOURCE_TYPE_BOOTSTRAP = "BOOTSTRAP";

    private final SuperAdminBootstrapProperties properties;
    private final BootstrapStateRepository bootstrapStateRepository;
    private final IdentityRepository identityRepository;
    private final PlatformAdminRepository platformAdminRepository;
    private final SetupTokenRepository setupTokenRepository;
    private final IdGenerator idGenerator;
    private final Optional<JwtIssuerCapability> jwtIssuerCapability;
    private final Optional<NotificationCapability> notificationCapability;
    private final IdentityAuditFacts auditFacts;

    /**
     * Creates the bootstrap administration service.
     */
    public PlatformBootstrapAdministrationService(
            SuperAdminBootstrapProperties properties,
            BootstrapStateRepository bootstrapStateRepository,
            IdentityRepository identityRepository,
            PlatformAdminRepository platformAdminRepository,
            SetupTokenRepository setupTokenRepository,
            IdGenerator idGenerator,
            Optional<JwtIssuerCapability> jwtIssuerCapability,
            Optional<NotificationCapability> notificationCapability,
            IdentityAuditFacts auditFacts) {
        this.properties = properties;
        this.bootstrapStateRepository = bootstrapStateRepository;
        this.identityRepository = identityRepository;
        this.platformAdminRepository = platformAdminRepository;
        this.setupTokenRepository = setupTokenRepository;
        this.idGenerator = idGenerator;
        this.jwtIssuerCapability = jwtIssuerCapability;
        this.notificationCapability = notificationCapability;
        this.auditFacts = auditFacts;
    }

    @Override
    public BootstrapStatusView status() {
        BootstrapState state = bootstrapStateRepository.findById(BootstrapState.SINGLETON_ID)
                .orElse(null);
        boolean open = properties.isEnabled()
                && bootstrapConfigured()
                && (state == null || !state.isCompleted())
                && platformAdminRepository.countCompletedFormalSuperAdmins() == 0;
        return new BootstrapStatusView(
                open,
                state == null ? null : state.getSetupCodeExpiresAt(),
                state == null ? null : state.getCompletedAt());
    }

    @Override
    public BootstrapSessionView openSession(BootstrapSessionCommand command) {
        BootstrapState state = lockOrCreateSingleton();
        if (state.isCompleted() || platformAdminRepository.countCompletedFormalSuperAdmins() > 0) {
            throw new PlatformBootstrapAdministrationException(Code.BOOTSTRAP_CLOSED);
        }
        if (!properties.isEnabled()) {
            throw new PlatformBootstrapAdministrationException(Code.BOOTSTRAP_DISABLED);
        }
        String configuredCode = trimToNull(properties.getSetupCode());
        String presentedCode = command.setupCode();
        // A missing code is refused as a wrong one, before it is hashed: hashing refuses a blank secret.
        if (configuredCode == null || presentedCode == null || presentedCode.isBlank()
                || !SecretHashing.sha256Base64Url(configuredCode)
                        .equals(SecretHashing.sha256Base64Url(presentedCode))) {
            log.warn("[PlatformIdentity] security event action={} resourceType={} success=false",
                    PlatformAuditActions.SETUP_TOKEN_INVALID, RESOURCE_TYPE_BOOTSTRAP);
            throw new PlatformBootstrapAdministrationException(Code.BOOTSTRAP_SETUP_CODE_INVALID);
        }
        JwtIssuerCapability issuer = jwtIssuerCapability.orElseThrow(
                () -> new PlatformBootstrapAdministrationException(Code.JWT_ISSUER_MISSING));
        long ttlSeconds = Math.max(30L, properties.getBootstrapSessionTtlSeconds());
        long setupCodeTtlSeconds = Math.max(60L, properties.getSetupCodeTtlSeconds());
        OffsetDateTime now = OffsetDateTime.now();
        String jti = UUID.randomUUID().toString();
        String token = issuer.issueBootstrapSetupToken(new JwtIssuerCapability.BootstrapSetupTokenRequest(
                0L,
                0L,
                "bootstrap@local.invalid",
                "Bootstrap Setup",
                BOOTSTRAP_PERMISSIONS,
                1L,
                ttlSeconds,
                jti));
        state.openSetupCode(SecretHashing.sha256Base64Url(configuredCode), now.plusSeconds(setupCodeTtlSeconds));
        // Point 10b-7a (D99): the runtime verifies the token and names its session by the jti; a newer session
        // replaces this one.
        state.activateSession(jti, now.plusSeconds(ttlSeconds));
        bootstrapStateRepository.save(state);
        auditFacts.record(PlatformAuditActions.BOOTSTRAP_SESSION_OPENED, null, RESOURCE_TYPE_BOOTSTRAP, null,
                IdentityAuditFacts.REASON_BOOTSTRAP);
        return new BootstrapSessionView("BOOTSTRAP_SETUP", token, ttlSeconds);
    }

    @Override
    public PlatformAdminCreationView createFirstAdmin(CreateFirstPlatformAdminCommand command) {
        BootstrapState state = lockSingleton();
        if (state.isCompleted() || platformAdminRepository.countCompletedFormalSuperAdmins() > 0) {
            throw new PlatformBootstrapAdministrationException(Code.BOOTSTRAP_CLOSED);
        }
        // The runtime verified the session's token (point 10b-7a); under the singleton's lock this checks that it is
        // the session opened last, unused and unexpired, and the same transaction spends it below.
        if (!state.isBootstrapSessionUsable(command.bootstrapSessionId(), OffsetDateTime.now())) {
            throw new PlatformBootstrapAdministrationException(Code.BOOTSTRAP_SESSION_INVALID);
        }
        if (identityRepository.existsByEmail(command.email())) {
            throw new PlatformBootstrapAdministrationException(Code.BOOTSTRAP_EMAIL_REGISTERED);
        }
        NotificationCapability notification = notificationCapability.orElseThrow(
                () -> new PlatformBootstrapAdministrationException(Code.NOTIFICATION_PROVIDER_MISSING));
        String setupBaseUrl = trimToNull(properties.getSetupBaseUrl());
        if (setupBaseUrl == null) {
            throw new PlatformBootstrapAdministrationException(Code.SETUP_BASE_URL_NOT_CONFIGURED);
        }

        Identity identity = new Identity(command.email().trim().toLowerCase(), command.username().trim());
        identity.setId(idGenerator.nextId());
        identity.setStatus(IdentityStatus.PENDING_SETUP);
        identity.setPasswordHash(null);
        identity.setMfaEnabled(false);
        identity.verifyEmail();
        identity = identityRepository.save(identity);
        identityRepository.flush();

        PlatformAdmin admin = new PlatformAdmin(identity.getId(), PlatformAdminRole.PLATFORM_SUPER_ADMIN);
        admin.setId(idGenerator.nextId());
        admin.setStatus(PlatformAdminStatus.ACTIVE);
        admin.setMfaEnabled(false);
        admin.setNotes(command.notes());
        admin = platformAdminRepository.save(admin);
        platformAdminRepository.flush();

        TokenPair token = issueSetupToken(identity.getId(), null);
        String setupUrl = UriComponentsBuilder.fromUriString(setupBaseUrl)
                .queryParam("token", token.raw())
                .build()
                .toUriString();
        notification.send(new NotificationRequest(
                null,
                identity.getEmail(),
                NotificationTemplateKeys.PLATFORM_ADMIN_SETUP_INITIAL,
                null,
                Map.of("setupUrl", setupUrl)));

        state.consumeSession();
        bootstrapStateRepository.save(state);
        auditFacts.record(PlatformAuditActions.BOOTSTRAP_ADMIN_CREATED, identity.getId(), RESOURCE_TYPE_PLATFORM_ADMIN, null,
                IdentityAuditFacts.REASON_BOOTSTRAP);
        auditFacts.record(PlatformAuditActions.SETUP_TOKEN_ISSUED, identity.getId(), "SETUP_TOKEN", null,
                IdentityAuditFacts.REASON_BOOTSTRAP);
        return new PlatformAdminCreationView(admin.getId(), identity.getId(), true);
    }

    private BootstrapState lockSingleton() {
        return bootstrapStateRepository.findByIdForUpdate(BootstrapState.SINGLETON_ID)
                .orElseThrow(() -> new IllegalStateException("bootstrap state singleton is missing"));
    }

    private BootstrapState lockOrCreateSingleton() {
        return bootstrapStateRepository.findByIdForUpdate(BootstrapState.SINGLETON_ID)
                .orElseGet(() -> {
                    BootstrapState created = new BootstrapState();
                    created.setId(BootstrapState.SINGLETON_ID);
                    return created;
                });
    }

    private boolean bootstrapConfigured() {
        return trimToNull(properties.getSetupCode()) != null;
    }

    private TokenPair issueSetupToken(Long identityId, Long createdBy) {
        setupTokenRepository.markActiveTokensUsed(identityId, SetupTokenPurposes.INITIAL_SETUP, OffsetDateTime.now());
        String raw = randomToken();
        SetupToken token = new SetupToken();
        token.setId(idGenerator.nextId());
        token.setIdentityId(identityId);
        token.setPurpose(SetupTokenPurposes.INITIAL_SETUP);
        token.setTokenHash(SecretHashing.sha256Base64Url(raw));
        token.setExpiresAt(OffsetDateTime.now().plusHours(24));
        token.setCreatedBy(createdBy);
        setupTokenRepository.save(token);
        return new TokenPair(raw);
    }

    private static String randomToken() {
        byte[] bytes = new byte[32];
        SECURE_RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String resourceType(Class<?> type) {
        return type.getSimpleName()
                .replaceAll("([a-z])([A-Z])", "$1_$2")
                .toUpperCase(Locale.ROOT);
    }

    private record TokenPair(String raw) {
    }
}
