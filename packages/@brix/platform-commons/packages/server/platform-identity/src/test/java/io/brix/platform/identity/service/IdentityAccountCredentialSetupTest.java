/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 */
package io.brix.platform.identity.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.brix.platform.identity.entity.Identity;
import io.brix.platform.identity.entity.PlatformAdmin;
import io.brix.platform.identity.entity.SetupToken;
import io.brix.platform.identity.enums.IdentityStatus;
import io.brix.platform.identity.enums.PlatformAdminRole;
import io.brix.platform.identity.enums.PlatformAdminStatus;
import io.brix.platform.identity.event.InviteeSetupCompletedEvent;
import io.brix.platform.identity.repository.IdentityRepository;
import io.brix.platform.identity.repository.PlatformAdminRepository;
import io.brix.platform.identity.repository.SetupTokenRepository;
import io.brix.platform.identity.security.PasswordPolicy;
import io.brix.platform.identity.security.SecretHashing;
import io.runtime.sdk.capability.IdentityAccountCapability.CredentialSetupOutcome;
import io.runtime.sdk.capability.IdentityAccountCapability.CredentialSetupRecord;
import io.runtime.sdk.capability.IdentityAccountCapability.PasswordRejection;
import io.runtime.sdk.capability.SecretEncryptionCapability;
import io.runtime.sdk.capability.TotpCapability;
import io.runtime.sdk.event.IntegrationEvent;
import io.runtime.sdk.event.identity.FirstOwnerInviteeSetupCompletedEvent;

/**
 * Credential setups of the hosted setup page (identity-auth BRX-IA-ONBOARD-002): only FIRST_OWNER
 * invitees without staff credentials, one Owner transaction, the setup-completed event for the
 * tenant Owner, and RFC 6238 §5.2 for the code that completes it.
 */
class IdentityAccountCredentialSetupTest {

    private static final String RAW_TOKEN = "hosted-setup-token";
    private static final long IDENTITY_ID = 77L;

    private IdentityRepository identityRepository;
    private PlatformAdminRepository platformAdminRepository;
    private SetupTokenRepository setupTokenRepository;
    private TotpCapability totp;
    private SecretEncryptionCapability encryption;
    private RecordedAuditFacts audit;
    private RecordingUnitOfWork unitOfWork;
    private IdentityAccountCapabilityImpl capability;
    private Identity identity;
    private SetupToken token;

    @BeforeEach
    void setUp() {
        identityRepository = mock(IdentityRepository.class);
        platformAdminRepository = mock(PlatformAdminRepository.class);
        setupTokenRepository = mock(SetupTokenRepository.class);
        totp = mock(TotpCapability.class);
        encryption = mock(SecretEncryptionCapability.class);
        audit = new RecordedAuditFacts();
        unitOfWork = new RecordingUnitOfWork();
        capability = new IdentityAccountCapabilityImpl(
                identityRepository,
                platformAdminRepository,
                Optional.of(audit.publisher()),
                unitOfWork,
                Optional.of(totp),
                Optional.of(encryption),
                new IdentityAccountCapabilityImpl.CredentialSetup(
                        setupTokenRepository, new PasswordPolicy(), audit),
                null, null, null);
        identity = new Identity("owner@clinic.test", "owner@clinic.test");
        identity.setId(IDENTITY_ID);
        identity.setStatus(IdentityStatus.PENDING_SETUP);
        token = new SetupToken();
        token.setId(10L);
        token.setIdentityId(IDENTITY_ID);
        token.setPurpose(SetupTokenPurposes.TENANT_FIRST_OWNER_SETUP);
        token.setTokenHash(SecretHashing.sha256Base64Url(RAW_TOKEN));
        token.setExpiresAt(OffsetDateTime.now().plusHours(1));
        String hash = SecretHashing.sha256Base64Url(RAW_TOKEN);
        when(setupTokenRepository.findByTokenHash(hash)).thenReturn(Optional.of(token));
        when(setupTokenRepository.findIdentityIdByTokenHash(hash)).thenReturn(Optional.of(IDENTITY_ID));
        when(setupTokenRepository.findByTokenHashForUpdate(hash)).thenReturn(Optional.of(token));
        when(identityRepository.findById(IDENTITY_ID)).thenReturn(Optional.of(identity));
        when(identityRepository.findByIdForUpdate(IDENTITY_ID)).thenReturn(Optional.of(identity));
        when(platformAdminRepository.findByIdentityId(IDENTITY_ID)).thenReturn(Optional.empty());
    }

    @Test
    void aFirstOwnerSetupTokenOpensTheSetupOfItsPendingIdentity() {
        Optional<CredentialSetupRecord> setup = capability.findCredentialSetup(RAW_TOKEN);

        assertTrue(setup.isPresent());
        assertEquals(IDENTITY_ID, setup.get().identityId());
        assertEquals("owner@clinic.test", setup.get().email());
        assertEquals("TENANT_FIRST_OWNER_SETUP", setup.get().purpose());
        assertEquals(List.of("readOnly"), unitOfWork.modes());
    }

    @Test
    void otherPurposesUsedOrExpiredTokensAndSetUpIdentitiesOpenNothing() {
        token.setPurpose(SetupTokenPurposes.INITIAL_SETUP);
        opensNothing("platform administrators set up elsewhere");

        token.setPurpose(SetupTokenPurposes.TENANT_FIRST_OWNER_SETUP);
        token.setUsedAt(OffsetDateTime.now());
        opensNothing("used");

        token.setUsedAt(null);
        token.setExpiresAt(OffsetDateTime.now().minusSeconds(1));
        opensNothing("expired");

        token.setExpiresAt(OffsetDateTime.now().plusHours(1));
        for (IdentityStatus status : List.of(IdentityStatus.LOCKED, IdentityStatus.DISABLED)) {
            identity.setStatus(status);
            opensNothing("closed: " + status);
        }
        identity.setStatus(IdentityStatus.ACTIVE);
        identity.setPasswordHash("hash");
        identity.setMfaSecretEncrypted("encrypted");
        identity.setMfaEnabled(true);
        opensNothing("set up already");

        identity.setPasswordHash(null);
        for (IdentityStatus status : List.of(IdentityStatus.PENDING_SETUP, IdentityStatus.ACTIVE)) {
            identity.setStatus(status);
            when(platformAdminRepository.findByIdentityId(IDENTITY_ID))
                    .thenReturn(Optional.of(admin(PlatformAdminStatus.ACTIVE)));
            opensNothing("administers the platform: " + status);
        }

        assertTrue(capability.findCredentialSetup("another-token").isEmpty());
        assertTrue(capability.findCredentialSetup(" ").isEmpty());
        verify(identityRepository, never()).save(any());
    }

    /** Neither the page nor the two steps that write, which ask by themselves. */
    private void opensNothing(String why) {
        assertTrue(capability.findCredentialSetup(RAW_TOKEN).isEmpty(), why);
        assertTrue(capability.beginTotpEnrollment(RAW_TOKEN).isEmpty(), why);
        assertEquals(CredentialSetupOutcome.INVALID_TOKEN, capability.completeCredentialSetup(RAW_TOKEN, "new-hash", "123456"), why);
    }

    @Test
    void newPasswordsAreCheckedAgainstTheSecurityProfileAndTheAccountName() {
        assertEquals(Optional.empty(), capability.rejectNewPassword(IDENTITY_ID, "violet kettle harbour"));
        assertEquals(Optional.of(PasswordRejection.BREACHED), capability.rejectNewPassword(IDENTITY_ID, "password1"));
        assertEquals(Optional.of(PasswordRejection.CONTAINS_ACCOUNT_NAME),
                capability.rejectNewPassword(IDENTITY_ID, "owner of the clinic"));
        assertEquals(Optional.of(PasswordRejection.UNAVAILABLE), capability.rejectNewPassword(404L, "violet kettle harbour"));
    }

    @Test
    void enrollmentKeepsANewEncryptedSecretWithoutBindingTheFactor() {
        when(totp.generateSecret()).thenReturn("SECRET");
        when(encryption.encryptSecret("SECRET")).thenReturn("encrypted");
        when(totp.buildOtpauthUri("owner@clinic.test", "SECRET")).thenReturn("otpauth://totp/Brix:owner");

        assertEquals(Optional.of("otpauth://totp/Brix:owner"), capability.beginTotpEnrollment(RAW_TOKEN));

        assertEquals("encrypted", identity.getMfaSecretEncrypted());
        assertFalse(identity.isMfaEnabled());
        assertEquals(IdentityStatus.PENDING_SETUP, identity.getStatus());
        assertEquals(List.of("required"), unitOfWork.modes());
        verify(setupTokenRepository).findByTokenHashForUpdate(SecretHashing.sha256Base64Url(RAW_TOKEN));
    }

    @Test
    void completingActivatesTheIdentityConsumesTheTokenAndTellsTheTenantOwner() {
        identity.setMfaSecretEncrypted("encrypted");
        when(encryption.decryptSecret("encrypted")).thenReturn("SECRET");
        when(totp.matchTimeStep("SECRET", "123456")).thenReturn(OptionalLong.of(5_000L));

        assertEquals(CredentialSetupOutcome.COMPLETED, capability.completeCredentialSetup(RAW_TOKEN, "new-hash", " 123456 "));

        assertEquals(IdentityStatus.ACTIVE, identity.getStatus());
        assertEquals("new-hash", identity.getPasswordHash());
        assertTrue(identity.isMfaEnabled());
        assertEquals(5_000L, identity.getMfaLastUsedStep(), "the setup code cannot sign in again");
        assertTrue(token.getUsedAt() != null);
        verify(setupTokenRepository).save(token);
        assertEquals(List.of(new FirstOwnerInviteeSetupCompletedEvent(IDENTITY_ID)), setupFacts(),
                "the setup-completed fact goes to the identity outbox with the setup");
        assertEquals(List.of("IDENTITY_PASSWORD_SET", "TOTP_BOUND", "SETUP_TOKEN_USED", "IDENTITY_ACTIVATED"),
                audit.actions());
        assertTrue(audit.facts().stream().allMatch(fact -> fact.actorIdentityId().equals(IDENTITY_ID)
                && String.valueOf(IDENTITY_ID).equals(fact.targetId())
                && "tenant-first-owner-setup".equals(fact.reasonCode())),
                "the hosted setup records the invitee's own steps");

        // The consumed token opens nothing any more.
        assertEquals(CredentialSetupOutcome.INVALID_TOKEN, capability.completeCredentialSetup(RAW_TOKEN, "other-hash", "123456"));
        assertEquals("new-hash", identity.getPasswordHash());
    }

    /** Whoever administered the platform had a passkey there, and nothing to sign in with as staff. */
    @Test
    void anActiveAccountWithoutStaffCredentialsSetsThemUp() {
        identity.setStatus(IdentityStatus.ACTIVE);
        when(platformAdminRepository.findByIdentityId(IDENTITY_ID))
                .thenReturn(Optional.of(admin(PlatformAdminStatus.REVOKED)));
        when(totp.generateSecret()).thenReturn("SECRET");
        when(encryption.encryptSecret("SECRET")).thenReturn("encrypted");
        when(encryption.decryptSecret("encrypted")).thenReturn("SECRET");
        when(totp.buildOtpauthUri("owner@clinic.test", "SECRET")).thenReturn("otpauth://totp/Brix:owner");
        when(totp.matchTimeStep("SECRET", "123456")).thenReturn(OptionalLong.of(5_000L));

        long tokenVersion = identity.getTokenVersion();

        assertTrue(capability.findCredentialSetup(RAW_TOKEN).isPresent());
        assertTrue(capability.beginTotpEnrollment(RAW_TOKEN).isPresent());
        assertEquals(CredentialSetupOutcome.COMPLETED, capability.completeCredentialSetup(RAW_TOKEN, "new-hash", "123456"));

        assertEquals("new-hash", identity.getPasswordHash());
        assertTrue(identity.isMfaEnabled());
        assertEquals(IdentityStatus.ACTIVE, identity.getStatus());
        assertEquals(tokenVersion + 1, identity.getTokenVersion(), "tokens from before count no more");
        assertTrue(token.getUsedAt() != null, "the link opens nothing again");
        assertEquals(List.of(new FirstOwnerInviteeSetupCompletedEvent(IDENTITY_ID)), setupFacts());
        assertEquals(List.of("IDENTITY_PASSWORD_SET", "TOTP_BOUND", "SETUP_TOKEN_USED"), audit.actions(),
                "the account was active before");
    }

    @Test
    void aWrongCodeOrNoEnrollmentChangesNothing() {
        assertEquals(CredentialSetupOutcome.INVALID_CODE, capability.completeCredentialSetup(RAW_TOKEN, "new-hash", "123456"),
                "enrollment not started");

        identity.setMfaSecretEncrypted("encrypted");
        when(encryption.decryptSecret("encrypted")).thenReturn("SECRET");
        when(totp.matchTimeStep("SECRET", "000000")).thenReturn(OptionalLong.empty());
        assertEquals(CredentialSetupOutcome.INVALID_CODE, capability.completeCredentialSetup(RAW_TOKEN, "new-hash", "000000"));

        assertEquals(IdentityStatus.PENDING_SETUP, identity.getStatus());
        assertNull(identity.getPasswordHash());
        assertNull(token.getUsedAt());
        verify(identityRepository, never()).save(any());
        assertEquals(List.of(), audit.published(), "nothing is published");
    }

    @Test
    void withoutSetupSupportNothingIsSetUpAndNoPasswordIsAccepted() {
        IdentityAccountCapabilityImpl plain = new IdentityAccountCapabilityImpl(
                identityRepository, platformAdminRepository, Optional.empty(), unitOfWork,
                Optional.of(totp), Optional.of(encryption));

        assertTrue(plain.findCredentialSetup(RAW_TOKEN).isEmpty());
        assertTrue(plain.beginTotpEnrollment(RAW_TOKEN).isEmpty());
        assertEquals(CredentialSetupOutcome.UNAVAILABLE, plain.completeCredentialSetup(RAW_TOKEN, "hash", "123456"));
        assertEquals(Optional.of(PasswordRejection.UNAVAILABLE), plain.rejectNewPassword(IDENTITY_ID, "violet kettle harbour"));
    }

    private static PlatformAdmin admin(PlatformAdminStatus status) {
        PlatformAdmin admin = new PlatformAdmin();
        admin.setIdentityId(IDENTITY_ID);
        admin.setRole(PlatformAdminRole.PLATFORM_SUPER_ADMIN);
        admin.setStatus(status);
        return admin;
    }

    /** The setup-completed facts the identity outbox received, as platform-tenant decodes them. */
    private List<Object> setupFacts() {
        return audit.published().stream()
                .filter(InviteeSetupCompletedEvent.class::isInstance)
                .map(IntegrationEvent::payload)
                .toList();
    }
}
