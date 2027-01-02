/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.identity.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import io.brix.platform.identity.bootstrap.SuperAdminBootstrapProperties;
import io.brix.platform.identity.core.IdGenerator;
import io.brix.platform.identity.entity.BootstrapState;
import io.brix.platform.identity.entity.Identity;
import io.brix.platform.identity.entity.PlatformAdmin;
import io.brix.platform.identity.internal.CreateFirstPlatformAdminCommand;
import io.brix.platform.identity.internal.PlatformBootstrapAdministrationException;
import io.brix.platform.identity.internal.PlatformBootstrapAdministrationException.Code;
import io.brix.platform.identity.repository.BootstrapStateRepository;
import io.brix.platform.identity.repository.IdentityRepository;
import io.brix.platform.identity.repository.PlatformAdminRepository;
import io.brix.platform.identity.repository.SetupTokenRepository;
import io.brix.platform.identity.security.SecretHashing;
import io.runtime.sdk.capability.NotificationCapability;

/**
 * Each refusal of the bootstrap owner is its contract's code, and nothing is written or recorded (contract 3.0.0;
 * standard-link queue item 39, 39g, D266, D269). They were {@code IllegalArgumentException}s and
 * {@code IllegalStateException}s, from which platform-admin answered 400 or 409 whether the caller or the
 * installation's configuration was wrong. {@link BootstrapSessionsTest} has those of the session.
 */
@ExtendWith(MockitoExtension.class)
class PlatformBootstrapAdministrationRefusalsTest {

    private static final String CODE = "9f86d081884c7d659a2feaa0c55ad015";
    private static final String EMAIL = "owner@example.invalid";

    @Mock
    private BootstrapStateRepository bootstrapStateRepository;

    @Mock
    private IdentityRepository identityRepository;

    @Mock
    private PlatformAdminRepository platformAdminRepository;

    @Mock
    private SetupTokenRepository setupTokenRepository;

    private final RecordedAuditFacts audit = new RecordedAuditFacts();

    private SuperAdminBootstrapProperties properties;
    private String setupPage = "https://id.example.invalid/auth/platform/setup";

    @BeforeEach
    void setUp() {
        properties = new SuperAdminBootstrapProperties();
        properties.setEnabled(true);
        properties.setSetupCode(CODE);
    }

    @Test
    void aCompletedBootstrapCreatesNoAdministrator() {
        when(bootstrapStateRepository.findByIdForUpdate(BootstrapState.SINGLETON_ID))
                .thenReturn(Optional.of(completed()));

        assertRefused(Code.BOOTSTRAP_CLOSED, () -> service().createFirstAdmin(firstAdmin()));
    }

    /** Whoever switches the bootstrap off, and starts the host again, has ended the session that was open. */
    @Test
    void aBootstrapThatWasSwitchedOffMeanwhileCreatesNoAdministrator() {
        properties.setEnabled(false);
        lenient().when(bootstrapStateRepository.findByIdForUpdate(BootstrapState.SINGLETON_ID))
                .thenReturn(Optional.of(usableSession()));

        assertRefused(Code.BOOTSTRAP_DISABLED, () -> service().createFirstAdmin(firstAdmin()));
    }

    @Test
    void aSessionOfAnotherSetupCodeCreatesNoAdministrator() {
        properties.setSetupCode("3q2+7wABAgMEBQYHCAkKCwwNDg8QERIT");
        when(bootstrapStateRepository.findByIdForUpdate(BootstrapState.SINGLETON_ID))
                .thenReturn(Optional.of(usableSession()));
        when(platformAdminRepository.countCompletedFormalSuperAdmins()).thenReturn(0L);

        assertRefused(Code.BOOTSTRAP_SESSION_INVALID, () -> service().createFirstAdmin(firstAdmin()));
    }

    @Test
    void anEmailAnotherIdentityHasIsAConflictAndLeavesTheSessionUsable() {
        BootstrapState state = usableSession();
        when(bootstrapStateRepository.findByIdForUpdate(BootstrapState.SINGLETON_ID)).thenReturn(Optional.of(state));
        when(platformAdminRepository.countCompletedFormalSuperAdmins()).thenReturn(0L);
        when(identityRepository.existsByEmail(EMAIL)).thenReturn(true);

        assertRefused(Code.BOOTSTRAP_EMAIL_REGISTERED, () -> service().createFirstAdmin(firstAdmin()));
        assertTrue(state.isBootstrapSessionUsable("session-jti", OffsetDateTime.now()),
                "the installer can name another email under the same session");
    }

    @Test
    void withoutANotificationProviderNoAdministratorIsCreated() {
        when(bootstrapStateRepository.findByIdForUpdate(BootstrapState.SINGLETON_ID))
                .thenReturn(Optional.of(usableSession()));
        when(platformAdminRepository.countCompletedFormalSuperAdmins()).thenReturn(0L);
        when(identityRepository.existsByEmail(EMAIL)).thenReturn(false);

        assertRefused(Code.NOTIFICATION_PROVIDER_MISSING,
                () -> service(Optional.empty()).createFirstAdmin(firstAdmin()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"  ", "https://id.example.invalid/platform/setup"})
    void withoutTheAddressOfTheSetupPageNoAdministratorIsCreated(String page) {
        setupPage = page;
        when(bootstrapStateRepository.findByIdForUpdate(BootstrapState.SINGLETON_ID))
                .thenReturn(Optional.of(usableSession()));
        when(platformAdminRepository.countCompletedFormalSuperAdmins()).thenReturn(0L);
        when(identityRepository.existsByEmail(EMAIL)).thenReturn(false);

        assertRefused(Code.SETUP_BASE_URL_NOT_CONFIGURED, () -> service().createFirstAdmin(firstAdmin()));
    }

    @Test
    void aMissingBootstrapStateIsABrokenInvariantAndNoRefusal() {
        // The runtime verified a session that nobody gets before the state is written; 500 is right.
        when(bootstrapStateRepository.findByIdForUpdate(BootstrapState.SINGLETON_ID)).thenReturn(Optional.empty());

        assertThrows(IllegalStateException.class, () -> service().createFirstAdmin(firstAdmin()));
    }

    private void assertRefused(Code code, Executable call) {
        PlatformBootstrapAdministrationException refused =
                assertThrows(PlatformBootstrapAdministrationException.class, call);

        assertSame(code, refused.code());
        verify(bootstrapStateRepository, never()).save(any(BootstrapState.class));
        verify(identityRepository, never()).save(any(Identity.class));
        verify(platformAdminRepository, never()).save(any(PlatformAdmin.class));
        verifyNoInteractions(setupTokenRepository);
        assertEquals(List.of(), audit.facts());
    }

    private static BootstrapState completed() {
        BootstrapState state = new BootstrapState();
        state.complete(42L);
        return state;
    }

    private static BootstrapState usableSession() {
        BootstrapState state = new BootstrapState();
        state.openSetupCode(SecretHashing.sha256Base64Url(CODE), OffsetDateTime.now().plusMinutes(15));
        state.activateSession("session-jti", OffsetDateTime.now().plusMinutes(5));
        return state;
    }

    private static CreateFirstPlatformAdminCommand firstAdmin() {
        return new CreateFirstPlatformAdminCommand("session-jti", "Owner", EMAIL, null);
    }

    private static NotificationCapability notification() {
        return mock(NotificationCapability.class);
    }

    private PlatformBootstrapAdministrationService service() {
        return service(Optional.of(notification()));
    }

    private PlatformBootstrapAdministrationService service(Optional<NotificationCapability> notificationCapability) {
        return new PlatformBootstrapAdministrationService(
                properties,
                bootstrapStateRepository,
                identityRepository,
                platformAdminRepository,
                setupTokenRepository,
                new PlatformSetupLinks(setupTokenRepository, new NoIds(), notificationCapability::orElseThrow, setupPage,
                        audit.publisher()),
                new NoIds(),
                notificationCapability,
                audit.publisher());
    }

    /** No refusal gets as far as an id. */
    private static final class NoIds implements IdGenerator {

        @Override
        public long nextId() {
            throw new AssertionError("a refusal creates nothing");
        }

        @Override
        public long parseTimestamp(long id) {
            return id;
        }

        @Override
        public long parseWorkerId(long id) {
            return 0L;
        }
    }
}
