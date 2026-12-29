/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.identity.service;

import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.brix.platform.audit.api.PlatformAuditActions;
import io.brix.platform.identity.bootstrap.SuperAdminBootstrapProperties;
import io.brix.platform.identity.entity.BootstrapState;
import io.brix.platform.identity.internal.PlatformBootstrapAdministration;
import io.brix.platform.identity.internal.PlatformBootstrapAdministrationException;
import io.brix.platform.identity.internal.PlatformBootstrapAdministrationException.Code;
import io.brix.platform.identity.repository.BootstrapStateRepository;
import io.brix.platform.identity.repository.PlatformAdminRepository;
import io.brix.platform.identity.security.SecretHashing;
import io.runtime.sdk.capability.BootstrapSessionCapability;
import io.runtime.sdk.capability.JwtIssuerCapability;
import io.runtime.sdk.capability.UnitOfWork;

/**
 * Opens the session of the bootstrap for the identity protocol surface (super-admin {@code BRX-SA-BOOT-004}): checks the
 * setup code, signs the session's token and writes the session down, where {@link PlatformBootstrapAdministrationService}
 * finds it when the first administrator is created.
 */
public final class BootstrapSessions implements BootstrapSessionCapability {

    private static final String RESOURCE_TYPE = "BOOTSTRAP";
    private static final Logger log = LoggerFactory.getLogger(BootstrapSessions.class);

    private final SuperAdminBootstrapProperties properties;
    private final BootstrapStateRepository bootstrapStateRepository;
    private final PlatformAdminRepository platformAdminRepository;
    private final Optional<JwtIssuerCapability> jwtIssuerCapability;
    private final IdentityAuditFacts auditFacts;
    private final UnitOfWork unitOfWork;

    /**
     * Creates the sessions.
     */
    public BootstrapSessions(
            SuperAdminBootstrapProperties properties,
            BootstrapStateRepository bootstrapStateRepository,
            PlatformAdminRepository platformAdminRepository,
            Optional<JwtIssuerCapability> jwtIssuerCapability,
            IdentityAuditFacts auditFacts,
            UnitOfWork unitOfWork) {
        this.properties = properties;
        this.bootstrapStateRepository = bootstrapStateRepository;
        this.platformAdminRepository = platformAdminRepository;
        this.jwtIssuerCapability = jwtIssuerCapability;
        this.auditFacts = auditFacts;
        this.unitOfWork = unitOfWork;
    }

    @Override
    public BootstrapSession open(String setupCode, String clientIp) {
        if (!properties.isEnabled()) {
            throw new PlatformBootstrapAdministrationException(Code.BOOTSTRAP_DISABLED);
        }
        String configuredCode = properties.getSetupCode();
        String expected = configuredCode == null || configuredCode.isBlank() ? null
                : SecretHashing.sha256Base64Url(configuredCode.trim());
        // A missing code is refused as a wrong one, before it is hashed: hashing refuses a blank secret.
        if (setupCode == null || setupCode.isBlank() || !SecretHashing.matches(setupCode, expected)) {
            log.warn("[PlatformIdentity] security event action={} resourceType={} success=false",
                    PlatformAuditActions.SETUP_TOKEN_INVALID, RESOURCE_TYPE);
            throw new PlatformBootstrapAdministrationException(Code.BOOTSTRAP_SETUP_CODE_INVALID);
        }
        // Every setup of an administrator takes the row of the bootstrap. So nobody gets as far as the database who
        // does not have the code.
        return unitOfWork.required(() -> opened(expected, clientIp));
    }

    private BootstrapSession opened(String setupCodeHash, String clientIp) {
        BootstrapState state = lockOrCreateSingleton();
        if (state.isCompleted() || platformAdminRepository.countCompletedFormalSuperAdmins() > 0) {
            throw new PlatformBootstrapAdministrationException(Code.BOOTSTRAP_CLOSED);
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
                PlatformBootstrapAdministration.SESSION_PERMISSIONS,
                1L,
                ttlSeconds,
                jti));
        state.openSetupCode(setupCodeHash, now.plusSeconds(setupCodeTtlSeconds));
        // The runtime verifies the token and names its session by the jti; a newer session replaces this one.
        state.activateSession(jti, now.plusSeconds(ttlSeconds));
        bootstrapStateRepository.save(state);
        auditFacts.record(PlatformAuditActions.BOOTSTRAP_SESSION_OPENED, null, RESOURCE_TYPE, null,
                IdentityAuditFacts.REASON_BOOTSTRAP, clientIp);
        return new BootstrapSession(token, ttlSeconds);
    }

    private BootstrapState lockOrCreateSingleton() {
        return bootstrapStateRepository.findByIdForUpdate(BootstrapState.SINGLETON_ID)
                .orElseGet(() -> {
                    BootstrapState created = new BootstrapState();
                    created.setId(BootstrapState.SINGLETON_ID);
                    return created;
                });
    }
}
