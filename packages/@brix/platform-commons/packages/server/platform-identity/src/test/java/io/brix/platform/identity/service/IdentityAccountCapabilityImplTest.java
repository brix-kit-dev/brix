package io.brix.platform.identity.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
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
import io.brix.platform.identity.enums.IdentityStatus;
import io.brix.platform.identity.enums.PlatformAdminRole;
import io.brix.platform.identity.enums.PlatformAdminStatus;
import io.brix.platform.identity.repository.IdentityRepository;
import io.brix.platform.identity.repository.PlatformAdminRepository;
import io.runtime.sdk.capability.IdentityAccountCapability.LoginFailureRecord;
import io.runtime.sdk.capability.IdentityAccountCapability.PlatformAdminRecord;
import io.runtime.sdk.capability.SecretEncryptionCapability;
import io.runtime.sdk.capability.TotpCapability;

class IdentityAccountCapabilityImplTest {

    private IdentityRepository identityRepository;
    private PlatformAdminRepository platformAdminRepository;
    private RecordingUnitOfWork unitOfWork;
    private IdentityAccountCapabilityImpl capability;

    @BeforeEach
    void setUp() {
        identityRepository = mock(IdentityRepository.class);
        platformAdminRepository = mock(PlatformAdminRepository.class);
        unitOfWork = new RecordingUnitOfWork();
        capability = new IdentityAccountCapabilityImpl(
                identityRepository,
                platformAdminRepository,
                Optional.empty(),
                unitOfWork);
    }

    /** Identity 7, active, with a bound second factor. */
    private static Identity staff() {
        Identity identity = new Identity("staff@example.invalid", "Staff");
        identity.setId(7L);
        identity.setStatus(IdentityStatus.ACTIVE);
        identity.setMfaEnabled(true);
        identity.setMfaSecretEncrypted("v1.iv.ciphertext");
        return identity;
    }

    /** A capability whose second factor takes the code 123456 of {@link #staff()}. */
    private IdentityAccountCapabilityImpl capabilityThatAcceptsItsCode(Identity identity) {
        TotpCapability totp = mock(TotpCapability.class);
        SecretEncryptionCapability encryption = mock(SecretEncryptionCapability.class);
        when(identityRepository.findById(7L)).thenReturn(Optional.of(identity));
        when(encryption.decryptSecret("v1.iv.ciphertext")).thenReturn("SECRET");
        when(totp.matchTimeStep("SECRET", "123456")).thenReturn(OptionalLong.of(42L));
        when(identityRepository.acceptTotpStep(eq(7L), eq(42L), any())).thenReturn(1);
        return new IdentityAccountCapabilityImpl(identityRepository, platformAdminRepository, Optional.empty(), unitOfWork,
                Optional.of(totp), Optional.of(encryption));
    }

    @Test
    void updatesPasswordHashThroughIdentityRepositoryOnly() {
        when(identityRepository.updatePasswordHash(
                org.mockito.ArgumentMatchers.eq(1L),
                org.mockito.ArgumentMatchers.eq("new-hash"),
                org.mockito.ArgumentMatchers.any(OffsetDateTime.class)))
                .thenReturn(1);

        capability.updatePasswordHash(1L, "new-hash");

        verify(identityRepository).updatePasswordHash(
                org.mockito.ArgumentMatchers.eq(1L),
                org.mockito.ArgumentMatchers.eq("new-hash"),
                org.mockito.ArgumentMatchers.any(OffsetDateTime.class));
    }

    @Test
    void rejectsPasswordHashUpdateWhenIdentityIsMissing() {
        when(identityRepository.updatePasswordHash(
                org.mockito.ArgumentMatchers.eq(404L),
                org.mockito.ArgumentMatchers.eq("new-hash"),
                org.mockito.ArgumentMatchers.any(OffsetDateTime.class)))
                .thenReturn(0);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> capability.updatePasswordHash(404L, "new-hash"));

        assertEquals("Identity not found: id=404", ex.getMessage());
    }

    /** Root BRX-RS-SECURITY-014, identity-auth IA-5: the lock belongs to the login that failed, not to the identity. */
    @Test
    void tooManyFailedPlatformLoginsLeaveTheOtherEntriesOfTheIdentityAlone() {
        Identity identity = staff();
        identity.setTokenVersion(4L);
        IdentityAccountCapabilityImpl withTotp = capabilityThatAcceptsItsCode(identity);

        for (int attempt = 1; attempt < 5; attempt++) {
            assertFalse(withTotp.recordFailedLogin(7L, 5, 15, "203.0.113.9").locked());
        }
        assertTrue(withTotp.recordFailedLogin(7L, 5, 15, "203.0.113.9").locked());

        assertEquals("ACTIVE", withTotp.findIdentityById(7L).orElseThrow().status(), "the other entries go by the status");
        assertEquals(4L, withTotp.getTokenVersion(7L), "the tokens of the other entries stay valid");
        assertTrue(withTotp.verifyTotp(7L, "123456"), "the second factor of the other entries still works");
    }

    /**
     * Versions before 3.3.0 locked the account as a whole. A host of such a version may run beside this one while an
     * upgrade rolls out (root BRX-RS-HOST-013), or take over again when it is undone.
     */
    @Test
    void aLockThatAHostOfAnEarlierVersionSetsHoldsAtThePlatformLoginOnlyAndRunsOut() {
        Identity identity = staff();
        identity.setStatus(IdentityStatus.LOCKED);
        identity.setFailedLoginCount(5);
        identity.setLockedUntil(OffsetDateTime.now().plusMinutes(15));
        IdentityAccountCapabilityImpl withTotp = capabilityThatAcceptsItsCode(identity);

        assertEquals("ACTIVE", withTotp.findIdentityById(7L).orElseThrow().status());
        assertTrue(withTotp.verifyTotp(7L, "123456"));
        assertTrue(withTotp.platformLoginLockedUntil(7L).isPresent());

        identity.setLockedUntil(OffsetDateTime.now().minusSeconds(1));
        assertEquals("ACTIVE", withTotp.findIdentityById(7L).orElseThrow().status());
        assertEquals(Optional.empty(), withTotp.platformLoginLockedUntil(7L));

        assertEquals(1, withTotp.recordFailedLogin(7L, 5, 15, "203.0.113.9").failedLoginCount());
        assertEquals("ACTIVE", withTotp.findIdentityById(7L).orElseThrow().status(), "the lock goes with its end");
    }

    /** Without its end, the status that the earlier version wrote would lock the account in every entry for good. */
    @Test
    void aSuccessfulPlatformLoginTakesAwayALockOfAnEarlierVersionWithItsStatus() {
        for (OffsetDateTime end : List.of(OffsetDateTime.now().minusSeconds(1), OffsetDateTime.now().plusMinutes(15))) {
            Identity identity = staff();
            identity.setStatus(IdentityStatus.LOCKED);
            identity.setFailedLoginCount(5);
            identity.setLockedUntil(end);
            when(identityRepository.findById(7L)).thenReturn(Optional.of(identity));

            capability.recordSuccessfulLogin(7L, "203.0.113.9");

            assertEquals(Optional.empty(), capability.platformLoginLockedUntil(7L));
            assertEquals(0, identity.getFailedLoginCount());
            assertEquals("ACTIVE", capability.findIdentityById(7L).orElseThrow().status());
        }
    }

    /** Nobody but an operator locks an account without an end, so nothing but an operator releases it. */
    @Test
    void anAccountLockedWithoutAnEndStaysLockedInEveryEntry() {
        Identity identity = staff();
        identity.setStatus(IdentityStatus.LOCKED);
        IdentityAccountCapabilityImpl withTotp = capabilityThatAcceptsItsCode(identity);

        assertEquals("LOCKED", withTotp.findIdentityById(7L).orElseThrow().status());
        assertFalse(withTotp.verifyTotp(7L, "123456"));

        identity.setFailedLoginCount(4);
        withTotp.recordFailedLogin(7L, 5, 15, "203.0.113.9"); // a login that was already on its way
        assertEquals("LOCKED", withTotp.findIdentityById(7L).orElseThrow().status(), "it gives the lock no end");
    }

    @Test
    void thePlatformLoginStaysLockedUntilTheLockRunsOutAndThenCountsAnew() {
        RecordedAuditFacts audit = new RecordedAuditFacts();
        IdentityAccountCapabilityImpl audited = new IdentityAccountCapabilityImpl(
                identityRepository, platformAdminRepository, Optional.of(audit.publisher()), unitOfWork);
        Identity identity = new Identity("admin@example.invalid", "Admin");
        identity.setId(1L);
        identity.setStatus(IdentityStatus.ACTIVE);
        identity.setFailedLoginCount(4);
        when(identityRepository.findById(1L)).thenReturn(Optional.of(identity));
        assertEquals(Optional.empty(), audited.platformLoginLockedUntil(1L));
        assertEquals(Optional.empty(), audited.platformLoginLockedUntil(404L));

        LoginFailureRecord fifth = audited.recordFailedLogin(1L, 5, 15, "203.0.113.9");

        assertTrue(fifth.locked());
        assertEquals(5, fifth.failedLoginCount());
        assertEquals(Optional.of(fifth.lockedUntil()), audited.platformLoginLockedUntil(1L));
        audited.recordFailedLogin(1L, 5, 15, "203.0.113.9"); // a login that was already on its way
        assertEquals(List.of("IDENTITY_LOCKED"), audit.actions(), "one record when the lock starts");

        identity.setLockedUntil(OffsetDateTime.now().minusSeconds(1));
        assertEquals(Optional.empty(), audited.platformLoginLockedUntil(1L));

        LoginFailureRecord next = audited.recordFailedLogin(1L, 5, 15, "203.0.113.9");

        assertFalse(next.locked(), "one more failure does not lock the login again");
        assertEquals(1, next.failedLoginCount());
        assertEquals(Optional.empty(), audited.platformLoginLockedUntil(1L));
    }

    @Test
    void findsOnlyActivePlatformAdmin() {
        PlatformAdmin admin = new PlatformAdmin(1L, PlatformAdminRole.PLATFORM_SUPER_ADMIN);
        admin.setId(2L);
        admin.setStatus(PlatformAdminStatus.ACTIVE);
        admin.setMfaEnabled(true);
        when(platformAdminRepository.findByIdentityId(1L)).thenReturn(Optional.of(admin));

        Optional<PlatformAdminRecord> record = capability.findActivePlatformAdmin(1L);

        assertEquals(true, record.isPresent());
        assertEquals(2L, record.orElseThrow().adminId());
    }

    @Test
    void successfulLoginClearsFailureStateThroughIdentityOwner() {
        Identity identity = mock(Identity.class);
        when(identityRepository.findById(1L)).thenReturn(Optional.of(identity));

        capability.recordSuccessfulLogin(1L, "127.0.0.1");

        verify(identity).recordSuccessfulLogin("127.0.0.1");
        verify(identityRepository).save(identity);
    }

    @Test
    void readsRunInAReadOnlyUnitOfWorkAndWritesInAReadWriteOne() {
        when(identityRepository.findByEmail("owner@example.com")).thenReturn(Optional.empty());
        when(identityRepository.incrementTokenVersion(
                org.mockito.ArgumentMatchers.eq(1L),
                org.mockito.ArgumentMatchers.any(OffsetDateTime.class)))
                .thenReturn(1);

        capability.findIdentityByEmail("owner@example.com");
        capability.incrementTokenVersion(1L);

        assertEquals(List.of("readOnly", "required"), unitOfWork.modes());
    }

    @Test
    void argumentValidationHappensBeforeAnyUnitOfWorkIsOpened() {
        assertThrows(IllegalArgumentException.class, () -> capability.updatePasswordHash(null, "hash"));

        assertEquals(List.of(), unitOfWork.modes());
    }

    @Test
    void acceptsATotpCodeOnceAndRejectsItsReuse() {
        TotpCapability totp = mock(TotpCapability.class);
        SecretEncryptionCapability encryption = mock(SecretEncryptionCapability.class);
        IdentityAccountCapabilityImpl withTotp = new IdentityAccountCapabilityImpl(
                identityRepository, platformAdminRepository, Optional.empty(), unitOfWork,
                Optional.of(totp), Optional.of(encryption));
        Identity identity = new Identity("staff@example.invalid", "Staff");
        identity.setId(7L);
        identity.setStatus(IdentityStatus.ACTIVE);
        identity.setMfaEnabled(true);
        identity.setMfaSecretEncrypted("v1.iv.ciphertext");
        when(identityRepository.findById(7L)).thenReturn(Optional.of(identity));
        when(encryption.decryptSecret("v1.iv.ciphertext")).thenReturn("SECRET");
        when(totp.matchTimeStep("SECRET", "123456")).thenReturn(OptionalLong.of(42L));
        when(identityRepository.acceptTotpStep(eq(7L), eq(42L), any())).thenReturn(1, 0);

        assertTrue(withTotp.isTotpEnabled(7L));
        assertTrue(withTotp.verifyTotp(7L, "123456"));
        assertFalse(withTotp.verifyTotp(7L, "123456"), "the same time step must not be accepted twice");
    }

    @Test
    void totpVerificationFailsClosed() {
        TotpCapability totp = mock(TotpCapability.class);
        SecretEncryptionCapability encryption = mock(SecretEncryptionCapability.class);
        IdentityAccountCapabilityImpl withTotp = new IdentityAccountCapabilityImpl(
                identityRepository, platformAdminRepository, Optional.empty(), unitOfWork,
                Optional.of(totp), Optional.of(encryption));
        Identity unbound = new Identity("new@example.invalid", "New");
        unbound.setId(8L);
        unbound.setStatus(IdentityStatus.ACTIVE);
        Identity disabled = new Identity("gone@example.invalid", "Gone");
        disabled.setId(9L);
        disabled.setStatus(IdentityStatus.DISABLED);
        disabled.setMfaEnabled(true);
        disabled.setMfaSecretEncrypted("v1.iv.ciphertext");
        when(identityRepository.findById(8L)).thenReturn(Optional.of(unbound));
        when(identityRepository.findById(9L)).thenReturn(Optional.of(disabled));

        assertFalse(withTotp.isTotpEnabled(8L));
        assertFalse(withTotp.verifyTotp(8L, "123456"));
        assertFalse(withTotp.verifyTotp(9L, "123456"));
        assertFalse(withTotp.verifyTotp(404L, "123456"));
        assertFalse(capability.verifyTotp(8L, "123456"), "no TOTP capability means no second factor");
        verify(identityRepository, never()).acceptTotpStep(any(), anyLong(), any());
    }
}
