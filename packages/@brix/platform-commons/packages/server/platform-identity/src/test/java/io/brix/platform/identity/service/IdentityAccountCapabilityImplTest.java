package io.brix.platform.identity.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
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
import io.runtime.sdk.capability.IdentityAccountCapability.PlatformAdminRecord;
import io.runtime.sdk.capability.IdentityAccountCapability.PlatformLoginDecision;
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

    private void stored(Identity identity) {
        when(identityRepository.findById(identity.getId())).thenReturn(Optional.of(identity));
        when(identityRepository.findByIdForUpdate(identity.getId())).thenReturn(Optional.of(identity));
    }

    /** A capability whose second factor takes the code 123456 of {@link #staff()}, of the time step 42. */
    private IdentityAccountCapabilityImpl capabilityThatAcceptsItsCode(Identity identity) {
        TotpCapability totp = mock(TotpCapability.class);
        SecretEncryptionCapability encryption = mock(SecretEncryptionCapability.class);
        stored(identity);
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

        for (int attempt = 1; attempt <= 5; attempt++) {
            assertEquals(Optional.empty(), withTotp.platformLoginLockedUntil(7L));
            assertEquals(PlatformLoginDecision.FAILED, withTotp.decidePlatformLogin(7L, false, 5, 15, "203.0.113.9"));
        }
        assertTrue(withTotp.platformLoginLockedUntil(7L).isPresent());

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
        assertEquals(PlatformLoginDecision.LOCKED, withTotp.completePlatformLogin(7L, "123456", 5, 15, "203.0.113.9"));

        identity.setLockedUntil(OffsetDateTime.now().minusSeconds(1));
        assertEquals("ACTIVE", withTotp.findIdentityById(7L).orElseThrow().status());
        assertEquals(Optional.empty(), withTotp.platformLoginLockedUntil(7L));

        assertEquals(PlatformLoginDecision.FAILED, withTotp.decidePlatformLogin(7L, false, 5, 15, "203.0.113.9"));
        assertEquals(1, identity.getFailedLoginCount());
        assertEquals("ACTIVE", withTotp.findIdentityById(7L).orElseThrow().status(), "the lock goes with its end");
    }

    /** Without its end, the status that the earlier version wrote would lock the account in every entry for good. */
    @Test
    void aSuccessfulPlatformLoginTakesAwayALockOfAnEarlierVersionWithItsStatus() {
        Identity identity = staff();
        identity.setStatus(IdentityStatus.LOCKED);
        identity.setFailedLoginCount(5);
        identity.setLockedUntil(OffsetDateTime.now().minusSeconds(1));
        IdentityAccountCapabilityImpl withTotp = capabilityThatAcceptsItsCode(identity);

        assertEquals(PlatformLoginDecision.PASSED, withTotp.completePlatformLogin(7L, "123456", 5, 15, "203.0.113.9"));

        assertEquals(Optional.empty(), withTotp.platformLoginLockedUntil(7L));
        assertEquals(0, identity.getFailedLoginCount());
        assertEquals("ACTIVE", withTotp.findIdentityById(7L).orElseThrow().status());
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
        // Two logins that were already on their way.
        withTotp.decidePlatformLogin(7L, false, 5, 15, "203.0.113.9");
        assertEquals(PlatformLoginDecision.FAILED, withTotp.completePlatformLogin(7L, "123456", 5, 15, "203.0.113.9"));
        assertEquals("LOCKED", withTotp.findIdentityById(7L).orElseThrow().status(), "they give the lock no end");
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
        stored(identity);
        assertEquals(Optional.empty(), audited.platformLoginLockedUntil(1L));
        assertEquals(Optional.empty(), audited.platformLoginLockedUntil(404L));

        assertEquals(PlatformLoginDecision.FAILED, audited.decidePlatformLogin(1L, false, 5, 15, "203.0.113.9"));

        Instant end = audited.platformLoginLockedUntil(1L).orElseThrow();
        for (boolean matched : List.of(false, true)) { // two attempts that were already on their way
            assertEquals(PlatformLoginDecision.LOCKED, audited.decidePlatformLogin(1L, matched, 5, 15, "203.0.113.9"));
        }
        assertEquals(5, identity.getFailedLoginCount(), "what comes after the lock does not count");
        assertEquals(end, audited.platformLoginLockedUntil(1L).orElseThrow(), "nor does it make the lock longer");
        assertEquals(List.of("IDENTITY_LOCKED"), audit.actions(), "one record when the lock starts");
        assertEquals("203.0.113.0/24", audit.facts().get(0).sourceIp());

        identity.setLockedUntil(OffsetDateTime.now().minusSeconds(1));
        assertEquals(Optional.empty(), audited.platformLoginLockedUntil(1L));

        assertEquals(PlatformLoginDecision.FAILED, audited.decidePlatformLogin(1L, false, 5, 15, "203.0.113.9"));

        assertEquals(1, identity.getFailedLoginCount());
        assertEquals(Optional.empty(), audited.platformLoginLockedUntil(1L), "one more failure does not lock it again");
    }

    /** Else whoever knows the password could try codes without an end: the password between them would clear the count. */
    @Test
    void onlyALoginThatGotThroughBothStepsStartsTheCountAnew() {
        Identity identity = staff();
        identity.setFailedLoginCount(4);
        IdentityAccountCapabilityImpl withTotp = capabilityThatAcceptsItsCode(identity);

        assertEquals(PlatformLoginDecision.PASSED, withTotp.decidePlatformLogin(7L, true, 5, 15, "203.0.113.9"));
        assertEquals(4, identity.getFailedLoginCount());

        assertEquals(PlatformLoginDecision.PASSED, withTotp.completePlatformLogin(7L, "123456", 5, 15, "203.0.113.9"));
        assertEquals(0, identity.getFailedLoginCount());
        assertEquals("203.0.113.9", identity.getLastLoginIp());
    }

    @Test
    void aWrongOrUsedCodeCountsLikeAWrongPassword() {
        Identity identity = staff();
        identity.setFailedLoginCount(2);
        identity.setMfaLastUsedStep(42L);
        IdentityAccountCapabilityImpl withTotp = capabilityThatAcceptsItsCode(identity);

        for (String code : List.of("654321", "123456")) { // a wrong one, and one that another login has used up
            assertEquals(PlatformLoginDecision.FAILED, withTotp.completePlatformLogin(7L, code, 5, 15, "203.0.113.9"));
        }
        assertEquals(4, identity.getFailedLoginCount());

        assertEquals(PlatformLoginDecision.FAILED, withTotp.decidePlatformLogin(7L, false, 5, 15, "203.0.113.9"));
        assertTrue(withTotp.platformLoginLockedUntil(7L).isPresent());
    }

    /** Nor does it lock the row: whoever keeps trying a locked login would hold up every other use of the database. */
    @Test
    void whileThePlatformLoginIsLockedACodeIsNotUsedUp() {
        Identity identity = staff();
        identity.setFailedLoginCount(5);
        identity.setLockedUntil(OffsetDateTime.now().plusMinutes(15));
        IdentityAccountCapabilityImpl withTotp = capabilityThatAcceptsItsCode(identity);

        assertEquals(PlatformLoginDecision.LOCKED, withTotp.completePlatformLogin(7L, "123456", 5, 15, "203.0.113.9"));

        assertNull(identity.getMfaLastUsedStep());
        assertEquals(5, identity.getFailedLoginCount());
        assertEquals(List.of("readOnly"), unitOfWork.modes());
        verify(identityRepository, never()).findByIdForUpdate(any());
    }

    /** The host chooses how secrets are encrypted: with the key in a remote service, the row must not wait for it. */
    @Test
    void theSecretIsDecryptedBeforeTheRowIsLocked() {
        Identity identity = staff();
        stored(identity);
        TotpCapability totp = mock(TotpCapability.class);
        when(totp.matchTimeStep("SECRET", "123456")).thenReturn(OptionalLong.of(42L));
        SecretEncryptionCapability encryption = mock(SecretEncryptionCapability.class);
        when(encryption.decryptSecret("v1.iv.ciphertext")).thenAnswer(call -> {
            verify(identityRepository, never()).findByIdForUpdate(any());
            return "SECRET";
        });
        IdentityAccountCapabilityImpl withTotp = new IdentityAccountCapabilityImpl(identityRepository,
                platformAdminRepository, Optional.empty(), unitOfWork, Optional.of(totp), Optional.of(encryption));

        assertEquals(PlatformLoginDecision.PASSED, withTotp.completePlatformLogin(7L, "123456", 5, 15, "203.0.113.9"));

        verify(identityRepository).findByIdForUpdate(7L);
        assertEquals(42L, identity.getMfaLastUsedStep());
    }

    @Test
    void aHostThatCannotCheckCodesCountsNoFailedLogin() {
        IdentityAccountCapabilityImpl withoutEncryption = new IdentityAccountCapabilityImpl(identityRepository,
                platformAdminRepository, Optional.empty(), unitOfWork,
                Optional.of(mock(TotpCapability.class)), Optional.empty());

        for (IdentityAccountCapabilityImpl host : List.of(capability, withoutEncryption)) {
            assertEquals(PlatformLoginDecision.UNAVAILABLE,
                    host.completePlatformLogin(7L, "123456", 5, 15, "203.0.113.9"));
        }

        assertEquals(List.of(), unitOfWork.modes());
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
