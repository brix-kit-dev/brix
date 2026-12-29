/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 */
package io.brix.platform.identity.service;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.function.Function;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.brix.platform.audit.api.PlatformAuditActions;
import io.brix.platform.identity.entity.Identity;
import io.brix.platform.identity.entity.PlatformAdmin;
import io.brix.platform.identity.entity.SetupToken;
import io.brix.platform.identity.enums.IdentityStatus;
import io.brix.platform.identity.event.InviteeSetupCompletedEvent;
import io.brix.platform.identity.repository.IdentityRepository;
import io.brix.platform.identity.repository.PlatformAdminRepository;
import io.brix.platform.identity.repository.SetupTokenRepository;
import io.brix.platform.identity.security.PasswordPolicy;
import io.brix.platform.identity.security.SecretHashing;
import io.runtime.sdk.capability.EventBusCapability;
import io.runtime.sdk.capability.IdentityAccountCapability;
import io.runtime.sdk.capability.IdentityAccountCapability.IdentityRecord;
import io.runtime.sdk.capability.IdentityAccountCapability.PlatformAdminRecord;
import io.runtime.sdk.capability.SecretEncryptionCapability;
import io.runtime.sdk.capability.TotpCapability;
import io.runtime.sdk.capability.UnitOfWork;

/**
 * Identity-owned implementation for global credentials and platform-admin grants.
 *
 * <p>Other platform modules still call this capability directly instead of through a runtime
 * entry, so every method opens the identity owner's own unit of work. A caller's transaction is
 * suspended for the duration of the call (root blueprint BRX-RS-DATA-029).</p>
 *
 * <p>It also completes the credential setups of the hosted setup page (identity-auth
 * {@code BRX-IA-ONBOARD-002}): FIRST_OWNER invitees set their password and bind TOTP there, never
 * on a {@code /platform/**} page. Platform administrators set up with passkeys, see {@link PlatformSetup}.</p>
 */
public class IdentityAccountCapabilityImpl implements IdentityAccountCapability {

    private static final Logger log = LoggerFactory.getLogger(IdentityAccountCapabilityImpl.class);
    /** Setup purposes the hosted setup page completes. */
    private static final Set<String> HOSTED_SETUP_PURPOSES = Set.of(SetupTokenPurposes.TENANT_FIRST_OWNER_SETUP);

    private final IdentityRepository identityRepository;
    private final PlatformAdminRepository platformAdminRepository;
    private final Optional<IdentityAuditFacts> auditFacts;
    private final UnitOfWork unitOfWork;
    private final Optional<TotpCapability> totpCapability;
    private final Optional<SecretEncryptionCapability> secretEncryptionCapability;
    private final CredentialSetup credentialSetup;
    private final PlatformCredentials platformCredentials;
    private final PlatformSetup platformSetup;
    private final PlatformAccount platformAccount;

    /**
     * What completing credential setups needs besides the identities: the setup tokens, the
     * password policy and the identity Owner's outbox, which records the setup-completed fact the
     * tenant Owner subscribes to (P4 design §4.3).
     *
     * @param setupTokens one-time setup tokens of the identity Owner
     * @param passwordPolicy security profile for new passwords
     * @param outbox the identity Owner's outbox event bus
     */
    public record CredentialSetup(SetupTokenRepository setupTokens, PasswordPolicy passwordPolicy,
                                  EventBusCapability outbox) {
        public CredentialSetup {
            Objects.requireNonNull(setupTokens, "setupTokens must not be null");
            Objects.requireNonNull(passwordPolicy, "passwordPolicy must not be null");
            Objects.requireNonNull(outbox, "outbox must not be null");
        }
    }

    /** A usable setup token and the identity it sets up. */
    private record PendingSetup(SetupToken token, Identity identity) {
    }

    public IdentityAccountCapabilityImpl(
            IdentityRepository identityRepository,
            PlatformAdminRepository platformAdminRepository,
            Optional<IdentityAuditFacts> auditFacts,
            UnitOfWork unitOfWork) {
        this(identityRepository, platformAdminRepository, auditFacts, unitOfWork,
                Optional.empty(), Optional.empty());
    }

    public IdentityAccountCapabilityImpl(
            IdentityRepository identityRepository,
            PlatformAdminRepository platformAdminRepository,
            Optional<IdentityAuditFacts> auditFacts,
            UnitOfWork unitOfWork,
            Optional<TotpCapability> totpCapability,
            Optional<SecretEncryptionCapability> secretEncryptionCapability) {
        this(identityRepository, platformAdminRepository, auditFacts, unitOfWork,
                totpCapability, secretEncryptionCapability, null, null, null, null);
    }

    /**
     * Creates the capability; without {@code credentialSetup} it completes no credential setup
     * and accepts no new password, without {@code platformCredentials} it knows no passkey, without
     * {@code platformSetup} it sets no platform administrator up, without {@code platformAccount} none
     * of them changes anything about their account.
     */
    public IdentityAccountCapabilityImpl(
            IdentityRepository identityRepository,
            PlatformAdminRepository platformAdminRepository,
            Optional<IdentityAuditFacts> auditFacts,
            UnitOfWork unitOfWork,
            Optional<TotpCapability> totpCapability,
            Optional<SecretEncryptionCapability> secretEncryptionCapability,
            CredentialSetup credentialSetup,
            PlatformCredentials platformCredentials,
            PlatformSetup platformSetup,
            PlatformAccount platformAccount) {
        this.identityRepository = identityRepository;
        this.platformAdminRepository = platformAdminRepository;
        this.auditFacts = auditFacts;
        this.unitOfWork = Objects.requireNonNull(unitOfWork, "unitOfWork must not be null");
        this.totpCapability = totpCapability == null ? Optional.empty() : totpCapability;
        this.secretEncryptionCapability =
                secretEncryptionCapability == null ? Optional.empty() : secretEncryptionCapability;
        this.credentialSetup = credentialSetup;
        this.platformCredentials = platformCredentials;
        this.platformSetup = platformSetup;
        this.platformAccount = platformAccount;
    }

    @Override
    public Optional<PlatformPasskeyRecord> findPlatformPasskey(String credentialId) {
        return platformCredentials == null || isBlank(credentialId)
                ? Optional.empty()
                : unitOfWork.readOnly(() -> platformCredentials.find(credentialId));
    }

    @Override
    public boolean completePlatformPasskeyLogin(PlatformPasskeyUse use) {
        return platformCredentials != null && unitOfWork.required(() -> platformCredentials.signIn(use));
    }

    @Override
    public void recordPlatformLoginRefusal(String credentialId, PlatformLoginRefusal reason, String clientIp) {
        PlatformCredentials credentials = requirePlatformCredentials();
        unitOfWork.required(() -> {
            credentials.recordRefusal(credentialId, reason, clientIp);
            return null;
        });
    }

    @Override
    public void recordPlatformSessionEnd(Long identityId, PlatformSessionEnd reason, String clientIp) {
        PlatformCredentials credentials = requirePlatformCredentials();
        unitOfWork.required(() -> {
            credentials.recordSessionEnd(identityId, reason, clientIp);
            return null;
        });
    }

    @Override
    public boolean sendPlatformSetupLink(String email, String recoveryCode, String clientIp) {
        return platformSetup != null
                && unitOfWork.required(() -> platformSetup.sendLink(email, recoveryCode, clientIp));
    }

    @Override
    public boolean sendPlatformSetupLink(OperatorSetupRequest request) {
        return platformSetup == null
                ? IdentityAccountCapability.super.sendPlatformSetupLink(request)
                : unitOfWork.required(() -> platformSetup.sendLink(request));
    }

    @Override
    public Optional<PlatformSetupRecord> openPlatformSetup(String setupToken, String recoveryCode, String clientIp) {
        return platformSetup == null
                ? Optional.empty()
                : unitOfWork.required(() -> platformSetup.open(setupToken, recoveryCode, clientIp));
    }

    @Override
    public List<String> newPlatformRecoveryCodes() {
        requirePlatformCredentials();
        return PlatformCredentials.newRecoveryCodes();
    }

    @Override
    public PlatformSetupOutcome completePlatformSetup(PlatformSetupCompletion setup) {
        return platformSetup == null
                ? PlatformSetupOutcome.INVALID_TOKEN
                : unitOfWork.required(() -> platformSetup.complete(setup));
    }

    @Override
    public Optional<PlatformAccountRecord> findPlatformAccount(String verifiedWith) {
        return platformCredentials == null || isBlank(verifiedWith)
                ? Optional.empty()
                : unitOfWork.readOnly(() -> platformCredentials.account(verifiedWith));
    }

    @Override
    public PlatformAccountOutcome addPlatformPasskey(String verifiedWith, NewPlatformPasskey passkey,
                                                     String clientIp) {
        return changeAccount(account -> account.add(verifiedWith, passkey, clientIp));
    }

    @Override
    public PlatformAccountOutcome removePlatformPasskey(String verifiedWith, String credentialId, String clientIp) {
        return changeAccount(account -> account.remove(verifiedWith, credentialId, clientIp));
    }

    @Override
    public PlatformAccountOutcome replacePlatformRecoveryCodes(String verifiedWith, List<String> recoveryCodes,
                                                               String clientIp) {
        return changeAccount(account -> account.replaceRecoveryCodes(verifiedWith, recoveryCodes, clientIp));
    }

    private PlatformAccountOutcome changeAccount(Function<PlatformAccount, PlatformAccountOutcome> change) {
        return platformAccount == null
                ? PlatformAccountOutcome.NOT_VERIFIED
                : unitOfWork.required(() -> change.apply(platformAccount));
    }

    private PlatformCredentials requirePlatformCredentials() {
        if (platformCredentials == null) {
            throw new UnsupportedOperationException("No platform credentials are kept here");
        }
        return platformCredentials;
    }

    @Override
    public Optional<CredentialSetupRecord> findCredentialSetup(String setupToken) {
        if (credentialSetup == null || isBlank(setupToken)) {
            return Optional.empty();
        }
        return unitOfWork.readOnly(() -> pendingSetup(setupToken, false).map(found -> new CredentialSetupRecord(
                found.identity().getId(),
                found.identity().getEmail(),
                found.token().getPurpose(),
                found.token().getExpiresAt().toInstant())));
    }

    @Override
    public Optional<PasswordRejection> rejectNewPassword(Long identityId, String password) {
        if (credentialSetup == null || identityId == null) {
            return Optional.of(PasswordRejection.UNAVAILABLE);
        }
        Optional<Identity> identity = unitOfWork.readOnly(() -> identityRepository.findById(identityId));
        return identity.isEmpty()
                ? Optional.of(PasswordRejection.UNAVAILABLE)
                : credentialSetup.passwordPolicy().check(password, identity.get().getEmail(), identity.get().getUsername());
    }

    @Override
    public Optional<String> beginTotpEnrollment(String setupToken) {
        if (!canSetUp() || isBlank(setupToken)) {
            return Optional.empty();
        }
        return unitOfWork.required(() -> pendingSetup(setupToken, true).map(found -> {
            Identity identity = found.identity();
            String secret = totpCapability.get().generateSecret();
            // The factor stays unbound until the setup completes with a code of this secret.
            identity.setMfaSecretEncrypted(secretEncryptionCapability.get().encryptSecret(secret));
            identity.setMfaEnabled(false);
            identityRepository.save(identity);
            return totpCapability.get().buildOtpauthUri(identity.getEmail(), secret);
        }));
    }

    @Override
    public CredentialSetupOutcome completeCredentialSetup(String setupToken, String passwordHash, String totpCode) {
        if (!canSetUp()) {
            return CredentialSetupOutcome.UNAVAILABLE;
        }
        if (isBlank(passwordHash)) {
            throw new IllegalArgumentException("passwordHash is required");
        }
        if (isBlank(setupToken)) {
            return CredentialSetupOutcome.INVALID_TOKEN;
        }
        return unitOfWork.required(() -> {
            Optional<PendingSetup> found = pendingSetup(setupToken, true);
            if (found.isEmpty()) {
                return CredentialSetupOutcome.INVALID_TOKEN;
            }
            Identity identity = found.get().identity();
            String encryptedSecret = identity.getMfaSecretEncrypted();
            if (isBlank(encryptedSecret) || isBlank(totpCode)) {
                return CredentialSetupOutcome.INVALID_CODE;
            }
            OptionalLong step = totpCapability.get().matchTimeStep(
                    secretEncryptionCapability.get().decryptSecret(encryptedSecret), totpCode.trim());
            if (step.isEmpty()) {
                return CredentialSetupOutcome.INVALID_CODE;
            }
            OffsetDateTime now = OffsetDateTime.now();
            identity.setPasswordHash(passwordHash);
            identity.setPasswordMustChange(false);
            identity.verifyEmail();
            identity.setStatus(IdentityStatus.ACTIVE);
            identity.setMfaEnabled(true);
            identity.setMfaBoundAt(now);
            // RFC 6238 §5.2: the code that completed the setup cannot also sign in.
            identity.setMfaLastUsedStep(step.getAsLong());
            identity.setTokenVersion(identity.getTokenVersion() + 1);
            identity.clearFailedLogins();
            identityRepository.save(identity);
            SetupToken token = found.get().token();
            token.setUsedAt(now);
            credentialSetup.setupTokens().save(token);
            String reason = IdentityAuditFacts.setupReason(token.getPurpose());
            audit(identity.getId(), PlatformAuditActions.IDENTITY_PASSWORD_SET, "IDENTITY", reason);
            audit(identity.getId(), PlatformAuditActions.TOTP_BOUND, "IDENTITY", reason);
            audit(identity.getId(), PlatformAuditActions.SETUP_TOKEN_USED, "SETUP_TOKEN", reason);
            audit(identity.getId(), PlatformAuditActions.IDENTITY_ACTIVATED, "IDENTITY", reason);
            if (SetupTokenPurposes.TENANT_FIRST_OWNER_SETUP.equals(token.getPurpose())) {
                // Committed with the setup; once delivered the tenant Owner resends the invitation link.
                credentialSetup.outbox().publishIntegration(new InviteeSetupCompletedEvent(identity.getId()));
            }
            return CredentialSetupOutcome.COMPLETED;
        });
    }

    /**
     * The setup a raw token opens: a hosted setup purpose, not used, superseded or expired, for an
     * identity still being set up that holds no platform administrator grant.
     */
    private Optional<PendingSetup> pendingSetup(String rawToken, boolean forUpdate) {
        String hash = SecretHashing.sha256Base64Url(rawToken);
        Optional<SetupToken> token = forUpdate
                ? credentialSetup.setupTokens().findByTokenHashForUpdate(hash)
                : credentialSetup.setupTokens().findByTokenHash(hash);
        return token
                .filter(found -> HOSTED_SETUP_PURPOSES.contains(found.getPurpose()))
                .filter(found -> found.isUsable(OffsetDateTime.now()))
                .flatMap(found -> identityRepository.findById(found.getIdentityId())
                        .filter(identity -> identity.getStatus() == IdentityStatus.PENDING_SETUP)
                        .filter(identity -> platformAdminRepository.findByIdentityId(identity.getId())
                                .filter(PlatformAdmin::isActive).isEmpty())
                        .map(identity -> new PendingSetup(found, identity)));
    }

    private boolean canSetUp() {
        return credentialSetup != null && totpCapability.isPresent() && secretEncryptionCapability.isPresent();
    }

    private void audit(Long identityId, String action, String resourceType, String reason) {
        auditFacts.ifPresent(facts -> facts.record(action, identityId, resourceType, String.valueOf(identityId), reason));
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    @Override
    public boolean isTotpEnabled(Long identityId) {
        if (identityId == null) {
            return false;
        }
        return unitOfWork.readOnly(() -> identityRepository.findById(identityId)
                .map(IdentityAccountCapabilityImpl::hasBoundTotp)
                .orElse(false));
    }

    @Override
    public boolean verifyTotp(Long identityId, String code) {
        if (identityId == null || code == null
                || totpCapability.isEmpty() || secretEncryptionCapability.isEmpty()) {
            return false;
        }
        return unitOfWork.required(() -> {
            Identity identity = identityRepository.findById(identityId).orElse(null);
            OptionalLong step = identity == null ? OptionalLong.empty() : matchingTimeStep(identity, code);
            if (step.isEmpty()) {
                return false;
            }
            // RFC 6238 §5.2: the conditional update accepts each time step once.
            boolean accepted = identityRepository.acceptTotpStep(
                    identityId, step.getAsLong(), OffsetDateTime.now()) == 1;
            if (!accepted) {
                codeReused(identityId);
            }
            return accepted;
        });
    }

    /** The time step that the code is right for, if the identity is active and has a second factor. */
    private OptionalLong matchingTimeStep(Identity identity, String code) {
        if (identity.getStatus() != IdentityStatus.ACTIVE || !hasBoundTotp(identity)) {
            return OptionalLong.empty();
        }
        return totpCapability.get().matchTimeStep(
                secretEncryptionCapability.get().decryptSecret(identity.getMfaSecretEncrypted()), code);
    }

    /** Whether the identity still has the second factor that a code was checked against. */
    private static boolean hasSecondFactorOf(Identity checked, Identity identity) {
        return identity.getStatus() == IdentityStatus.ACTIVE && hasBoundTotp(identity)
                && identity.getMfaSecretEncrypted().equals(checked.getMfaSecretEncrypted());
    }

    private static void codeReused(Long identityId) {
        log.warn("[PlatformIdentity] TOTP code reuse rejected for identity={}", identityId);
    }

    private static boolean hasBoundTotp(Identity identity) {
        return identity.isMfaEnabled()
                && identity.getMfaSecretEncrypted() != null
                && !identity.getMfaSecretEncrypted().isBlank();
    }

    @Override
    public Optional<IdentityRecord> findIdentityByEmail(String email) {
        return unitOfWork.readOnly(() -> identityRepository.findByEmail(email).map(this::toIdentityRecord));
    }

    @Override
    public Optional<IdentityRecord> findIdentityById(Long id) {
        return unitOfWork.readOnly(() -> identityRepository.findById(id).map(this::toIdentityRecord));
    }

    @Override
    public long getTokenVersion(Long identityId) {
        return unitOfWork.readOnly(() -> identityRepository.findById(identityId)
                .map(Identity::getTokenVersion)
                .orElseThrow(() -> identityNotFound(identityId)));
    }

    @Override
    public PlatformLoginDecision decidePlatformLogin(
            Long identityId, boolean matched, int maxAttempts, int lockMinutes, String clientIp) {
        if (identityId == null) {
            throw new IllegalArgumentException("identityId is required");
        }
        return unitOfWork.required(() -> {
            Identity identity = lockedIdentity(identityId);
            if (identity.isPlatformLoginLocked()) {
                return PlatformLoginDecision.LOCKED;
            }
            return matched ? PlatformLoginDecision.PASSED : failed(identity, maxAttempts, lockMinutes, clientIp);
        });
    }

    /**
     * The code is checked before the row is locked, like the password: the key of the secret may be in a remote service,
     * and whoever keeps trying a locked login must not queue up for the row. What the check cannot know is decided
     * under the lock, in one transaction: a failure that commits between the right code and the new count would
     * otherwise be forgotten. Both units of work are opened here: in one that has read the identity already, the lock
     * would show it as it was then.
     */
    @Override
    public PlatformLoginDecision completePlatformLogin(
            Long identityId, String code, int maxAttempts, int lockMinutes, String clientIp) {
        if (identityId == null) {
            throw new IllegalArgumentException("identityId is required");
        }
        if (totpCapability.isEmpty() || secretEncryptionCapability.isEmpty()) {
            log.error("[PlatformIdentity] nobody can complete the platform login, this host cannot check codes:"
                    + " TotpCapability={} SecretEncryptionCapability={}",
                    totpCapability.isPresent(), secretEncryptionCapability.isPresent());
            return PlatformLoginDecision.UNAVAILABLE;
        }
        Identity checked = unitOfWork.readOnly(() -> identityRepository.findById(identityId)
                .orElseThrow(() -> identityNotFound(identityId)));
        if (checked.isPlatformLoginLocked()) {
            return PlatformLoginDecision.LOCKED;
        }
        OptionalLong step = matchingTimeStep(checked, code);
        return unitOfWork.required(() -> {
            Identity identity = lockedIdentity(identityId);
            if (identity.isPlatformLoginLocked()) {
                return PlatformLoginDecision.LOCKED;
            }
            if (step.isEmpty() || !hasSecondFactorOf(checked, identity)) {
                return failed(identity, maxAttempts, lockMinutes, clientIp);
            }
            if (!identity.useTotpStep(step.getAsLong())) {
                codeReused(identityId);
                return failed(identity, maxAttempts, lockMinutes, clientIp);
            }
            identity.recordSuccessfulLogin(clientIp);
            identityRepository.save(identity);
            return PlatformLoginDecision.PASSED;
        });
    }

    /** Counts a failed platform login; the one that locks it is audited. */
    private PlatformLoginDecision failed(Identity identity, int maxAttempts, int lockMinutes, String clientIp) {
        identity.recordFailedLogin(maxAttempts, lockMinutes);
        identityRepository.save(identity);
        if (identity.isPlatformLoginLocked()) {
            auditFacts.ifPresent(facts -> facts.record(PlatformAuditActions.IDENTITY_LOCKED, identity.getId(), "IDENTITY",
                    String.valueOf(identity.getId()), IdentityAuditFacts.REASON_LOGIN_FAILURES, clientIp));
        }
        return PlatformLoginDecision.FAILED;
    }

    /** The identity, its row locked until the unit of work ends. */
    private Identity lockedIdentity(Long identityId) {
        return identityRepository.findByIdForUpdate(identityId).orElseThrow(() -> identityNotFound(identityId));
    }

    private static IllegalArgumentException identityNotFound(Long identityId) {
        return new IllegalArgumentException("Identity not found: id=" + identityId);
    }

    @Override
    public Optional<Instant> platformLoginLockedUntil(Long identityId) {
        if (identityId == null) {
            throw new IllegalArgumentException("identityId is required");
        }
        return unitOfWork.readOnly(() -> identityRepository.findById(identityId)
                .filter(Identity::isPlatformLoginLocked)
                .map(identity -> identity.getLockedUntil().toInstant()));
    }

    @Override
    public Optional<PlatformAdminRecord> findActivePlatformAdmin(Long identityId) {
        if (identityId == null) {
            return Optional.empty();
        }
        return unitOfWork.readOnly(() -> platformAdminRepository.findByIdentityId(identityId)
                .filter(PlatformAdmin::isActive)
                .map(pa -> new PlatformAdminRecord(
                        pa.getId(),
                        pa.getIdentityId(),
                        pa.getRole().name(),
                        pa.isMfaEnabled())));
    }

    private IdentityRecord toIdentityRecord(Identity identity) {
        return new IdentityRecord(
                identity.getId(),
                identity.getEmail(),
                identity.getUsername(),
                identity.getPasswordHash(),
                identity.getStatus().name(),
                identity.isPasswordMustChange(),
                identity.getTokenVersion());
    }
}
