/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.identity.service;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

import io.brix.platform.audit.api.PlatformAuditActions;
import io.brix.platform.identity.bootstrap.SuperAdminBootstrapProperties;
import io.brix.platform.identity.core.IdGenerator;
import io.brix.platform.identity.entity.BootstrapState;
import io.brix.platform.identity.entity.Identity;
import io.brix.platform.identity.entity.PlatformAdmin;
import io.brix.platform.identity.enums.IdentityStatus;
import io.brix.platform.identity.enums.PlatformAdminRole;
import io.brix.platform.identity.enums.PlatformAdminStatus;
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
import io.runtime.sdk.capability.NotificationCapability;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Owner-side implementation of the Bootstrap administration contract. {@link BootstrapSessions} opens the session that
 * the first administrator is created in.
 *
 * <p>Every refusal is a {@link PlatformBootstrapAdministrationException} whose code declares its category
 * (standard-link queue item 39, 39g, D269). A bootstrap state row that a verified session finds missing is no refusal
 * but a broken invariant: the transaction that opens a session writes it.</p>
 */
public class PlatformBootstrapAdministrationService implements PlatformBootstrapAdministration {

    private static final Logger log = LoggerFactory.getLogger(PlatformBootstrapAdministrationService.class);
    private static final String REPLACED = "Another first administrator was created before this one had set up";

    private final BootstrapSetupCode setupCode;
    private final BootstrapStateRepository bootstrapStateRepository;
    private final IdentityRepository identityRepository;
    private final PlatformAdminRepository platformAdminRepository;
    private final SetupTokenRepository setupTokenRepository;
    private final PlatformSetupLinks setupLinks;
    private final IdGenerator idGenerator;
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
            PlatformSetupLinks setupLinks,
            IdGenerator idGenerator,
            Optional<NotificationCapability> notificationCapability,
            IdentityAuditFacts auditFacts) {
        this.setupCode = new BootstrapSetupCode(properties, Clock.systemDefaultZone());
        this.bootstrapStateRepository = bootstrapStateRepository;
        this.identityRepository = identityRepository;
        this.platformAdminRepository = platformAdminRepository;
        this.setupTokenRepository = setupTokenRepository;
        this.setupLinks = setupLinks;
        this.idGenerator = idGenerator;
        this.notificationCapability = notificationCapability;
        this.auditFacts = auditFacts;
    }

    @Override
    public BootstrapStatusView status() {
        BootstrapState state = bootstrapStateRepository.findById(BootstrapState.SINGLETON_ID)
                .orElse(null);
        boolean open = setupCode.isEnabled()
                && setupCode.isConfigured()
                && (state == null || !state.isCompleted())
                && platformAdminRepository.countCompletedFormalSuperAdmins() == 0;
        return new BootstrapStatusView(
                open,
                open ? setupCode.expiresAt() : null,
                state == null ? null : state.getCompletedAt());
    }

    @Override
    public PlatformAdminCreationView createFirstAdmin(CreateFirstPlatformAdminCommand command) {
        // Whoever switches the bootstrap off, or takes another setup code, ends the session that was open meanwhile.
        if (!setupCode.isEnabled()) {
            throw new PlatformBootstrapAdministrationException(Code.BOOTSTRAP_DISABLED);
        }
        BootstrapState state = lockSingleton();
        if (state.isCompleted() || platformAdminRepository.countCompletedFormalSuperAdmins() > 0) {
            throw new PlatformBootstrapAdministrationException(Code.BOOTSTRAP_CLOSED);
        }
        // The runtime verified the session's token (point 10b-7a); under the singleton's lock this checks that it is
        // the session opened last, unused and unexpired, and the same transaction spends it below.
        if (!state.isBootstrapSessionUsable(command.bootstrapSessionId(), OffsetDateTime.now())
                || !Objects.equals(state.getSetupCodeHash(), setupCode.hash())) {
            throw new PlatformBootstrapAdministrationException(Code.BOOTSTRAP_SESSION_INVALID);
        }
        if (identityRepository.existsByEmail(command.email())) {
            throw new PlatformBootstrapAdministrationException(Code.BOOTSTRAP_EMAIL_REGISTERED);
        }
        if (notificationCapability.isEmpty()) {
            log.error("[PlatformIdentity] no first administrator is created: this host has no module that sends mail");
            throw new PlatformBootstrapAdministrationException(Code.NOTIFICATION_PROVIDER_MISSING);
        }
        if (!setupLinks.hasPage()) {
            throw new PlatformBootstrapAdministrationException(Code.SETUP_BASE_URL_NOT_CONFIGURED);
        }
        platformAdminRepository.findUnfinishedSuperAdmins().forEach(this::revoke);

        Identity identity = new Identity(command.email().trim().toLowerCase(Locale.ROOT), command.username().trim());
        identity.setId(idGenerator.nextId());
        identity.setStatus(IdentityStatus.PENDING_SETUP);
        identity.setPasswordHash(null);
        identity.setMfaEnabled(false);
        identity = identityRepository.save(identity);
        identityRepository.flush();

        PlatformAdmin admin = new PlatformAdmin(identity.getId(), PlatformAdminRole.PLATFORM_SUPER_ADMIN);
        admin.setId(idGenerator.nextId());
        admin.setStatus(PlatformAdminStatus.ACTIVE);
        admin.setMfaEnabled(false);
        admin.setNotes(command.notes());
        admin = platformAdminRepository.save(admin);
        platformAdminRepository.flush();

        auditFacts.record(PlatformAuditActions.BOOTSTRAP_ADMIN_CREATED, null, "IDENTITY",
                String.valueOf(identity.getId()), IdentityAuditFacts.REASON_BOOTSTRAP);
        setupLinks.sendForFirstSetup(identity, null);

        state.consumeSession();
        bootstrapStateRepository.save(state);
        return new PlatformAdminCreationView(admin.getId(), identity.getId(), true);
    }

    /**
     * Takes the grant and the links from a first administrator who has not set up: only the one who was created last may
     * (super-admin {@code BRX-SA-BOOT-006}). They cannot finish meanwhile, for a setup needs the row of the bootstrap.
     */
    private void revoke(Long identityId) {
        identityRepository.findByIdForUpdate(identityId);
        setupTokenRepository.useUp(identityId, SetupTokenPurposes.PLATFORM, OffsetDateTime.now());
        PlatformAdmin grant = platformAdminRepository.findByIdentityIdForUpdate(identityId).orElseThrow();
        grant.revoke(null, REPLACED);
        platformAdminRepository.save(grant);
        auditFacts.record(PlatformAuditActions.SUPER_ADMIN_REVOKED, null, "IDENTITY", String.valueOf(identityId),
                IdentityAuditFacts.REASON_BOOTSTRAP);
    }

    private BootstrapState lockSingleton() {
        return bootstrapStateRepository.findByIdForUpdate(BootstrapState.SINGLETON_ID)
                .orElseThrow(() -> new IllegalStateException("bootstrap state singleton is missing"));
    }
}
