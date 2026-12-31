/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 */
package io.brix.platform.identity.service;

import java.security.SecureRandom;
import java.text.Normalizer;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.brix.platform.audit.api.PlatformAuditActions;
import io.brix.platform.identity.core.IdGenerator;
import io.brix.platform.identity.entity.Identity;
import io.brix.platform.identity.entity.PlatformAdmin;
import io.brix.platform.identity.entity.PlatformPasskey;
import io.brix.platform.identity.entity.PlatformRecoveryCode;
import io.brix.platform.identity.enums.IdentityStatus;
import io.brix.platform.identity.repository.IdentityRepository;
import io.brix.platform.identity.repository.PlatformAdminRepository;
import io.brix.platform.identity.repository.PlatformPasskeyRepository;
import io.brix.platform.identity.repository.PlatformRecoveryCodeRepository;
import io.brix.platform.identity.security.SecretHashing;
import io.runtime.sdk.capability.IdentityAccountCapability.NewPlatformPasskey;
import io.runtime.sdk.capability.IdentityAccountCapability.PlatformAccountRecord;
import io.runtime.sdk.capability.IdentityAccountCapability.PlatformLoginRefusal;
import io.runtime.sdk.capability.IdentityAccountCapability.PlatformPasskeyRecord;
import io.runtime.sdk.capability.IdentityAccountCapability.PlatformPasskeySummary;
import io.runtime.sdk.capability.IdentityAccountCapability.PlatformPasskeyUse;
import io.runtime.sdk.capability.IdentityAccountCapability.PlatformSessionEnd;

/**
 * What platform administrators sign in and recover with: their passkeys and the hashes of their recovery codes
 * (identity-auth {@code BRX-IA-CRED-002}, {@code BRX-IA-RECOVERY-001}). They belong to the platform grant. The password
 * and the TOTP factor that the same person may have for the staff console are not touched here, nor is the version of
 * the identity's tokens.
 *
 * <p>Every method runs in its caller's unit of work. One that changes something locks the identity's row before it
 * reads what it decides by, so changes for one administrator happen one after the other; its caller must not have read
 * that identity before, except behind the same lock. Whoever may not sign in gets no new credentials either: their
 * grant has to be active, and nobody may have locked or disabled the identity.</p>
 */
public class PlatformCredentials {

    private static final Logger log = LoggerFactory.getLogger(PlatformCredentials.class);

    /** How many recovery codes an administrator has. */
    static final int RECOVERY_CODES = 10;

    /**
     * A recovery code as it is hashed: 25 characters of Crockford's Base32, which has no I, L, O and U. They are 125
     * random bits; from 112 on a plain hash is enough (NIST SP 800-63B-4 §3.1.2.2), so a code is found by its hash.
     */
    private static final Pattern RECOVERY_CODE = Pattern.compile("[0-9A-HJKMNP-TV-Z]{25}");
    private static final String RECOVERY_CODE_ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";
    private static final int RECOVERY_CODE_GROUPS = 5;
    /**
     * What may be typed between the letters and digits of a code: spaces, dashes and characters that nobody sees. The
     * last two are the minus sign and the sound mark that a Japanese keyboard gives for a dash.
     */
    private static final Pattern BETWEEN_GROUPS = Pattern.compile("[\\s\\p{Z}\\p{Pd}\\p{Cf}\\u2212\\u30FC]");

    /** Error codes of the audit: the code or its address is wrong, or the person may not sign in. */
    static final String CODE_UNKNOWN = "code-unknown";
    static final String IDENTITY_NOT_ACTIVE = "identity-not-active";
    static final String GRANT_NOT_ACTIVE = "grant-not-active";

    private static final Pattern CREDENTIAL_ID = Pattern.compile("[A-Za-z0-9_-]{1,1364}");
    private static final Pattern ATTESTATION_OBJECT = Pattern.compile("[A-Za-z0-9_-]{1,65536}");
    private static final Pattern TRANSPORT = Pattern.compile("[a-z0-9-]{1,32}");
    private static final Pattern LABEL = Pattern.compile("\\P{Cc}{1,64}");

    private static final int USER_HANDLE_BYTES = 64;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final IdentityRepository identities;
    private final PlatformAdminRepository administrators;
    private final PlatformPasskeyRepository passkeys;
    private final PlatformRecoveryCodeRepository recoveryCodes;
    private final IdGenerator ids;
    private final IdentityAuditFacts auditFacts;

    public PlatformCredentials(
            IdentityRepository identities,
            PlatformAdminRepository administrators,
            PlatformPasskeyRepository passkeys,
            PlatformRecoveryCodeRepository recoveryCodes,
            IdGenerator ids,
            IdentityAuditFacts auditFacts) {
        this.identities = Objects.requireNonNull(identities, "identities must not be null");
        this.administrators = Objects.requireNonNull(administrators, "administrators must not be null");
        this.passkeys = Objects.requireNonNull(passkeys, "passkeys must not be null");
        this.recoveryCodes = Objects.requireNonNull(recoveryCodes, "recoveryCodes must not be null");
        this.ids = Objects.requireNonNull(ids, "ids must not be null");
        this.auditFacts = Objects.requireNonNull(auditFacts, "auditFacts must not be null");
    }

    Optional<PlatformPasskeyRecord> find(String credentialId) {
        return passkeys.findByCredentialId(credentialId).flatMap(passkey ->
                administrators.findUserHandle(passkey.getIdentityId()).map(userHandle -> new PlatformPasskeyRecord(
                        passkey.getIdentityId(),
                        userHandle,
                        passkey.getCredentialId(),
                        passkey.getAttestationObject(),
                        passkey.getTransports(),
                        passkey.isBackupEligible())));
    }

    /** What the administrator with this passkey has; nothing when it is registered no more or they may not sign in. */
    Optional<PlatformAccountRecord> account(String credentialId) {
        return passkeys.findIdentityIdByCredentialId(credentialId).flatMap(identities::findById)
                .filter(this::maySignIn).map(identity -> new PlatformAccountRecord(
                        identity.getId(),
                        identity.getEmail(),
                        administrators.findUserHandle(identity.getId()).orElseThrow(),
                        passkeys.findByIdentityIdOrderById(identity.getId()).stream()
                                .map(PlatformCredentials::summary).toList(),
                        recoveryCodes.countByIdentityIdAndUsedAtIsNull(identity.getId()),
                        recoveryCodes.findMadeAt(identity.getId()).map(OffsetDateTime::toInstant).orElse(null)));
    }

    private static PlatformPasskeySummary summary(PlatformPasskey passkey) {
        return new PlatformPasskeySummary(passkey.getCredentialId(), passkey.getLabel(), passkey.getTransports(),
                passkey.isBackupEligible(), passkey.getCreatedAt().toInstant(),
                passkey.getLastUsedAt() == null ? null : passkey.getLastUsedAt().toInstant());
    }

    /** Whose passkey this is, with that identity's row locked; nobody's when it is registered no more. */
    Optional<Identity> lockOwnerOf(String credentialId) {
        return passkeys.findIdentityIdByCredentialId(credentialId).flatMap(identities::findByIdForUpdate)
                // Asked again behind the lock: the passkey may have been removed meanwhile.
                .filter(identity -> passkeys.existsByCredentialId(credentialId));
    }

    /** Which of these identities have a passkey, without which nobody signs in. */
    Set<Long> withAPasskey(Collection<Long> identityIds) {
        return passkeys.findIdentityIdsWithAPasskey(identityIds);
    }

    boolean maySignIn(Identity identity) {
        return identity.getStatus() == IdentityStatus.ACTIVE
                && administrators.findByIdentityId(identity.getId()).filter(PlatformAdmin::isActive).isPresent();
    }

    /**
     * Whether a login still counts: they may sign in, and have a passkey that they had then, too. A reset and a completed
     * setup take all passkeys that they had. The exact passkey of the login is asked for when its tokens are renewed.
     *
     * @param authenticatedAt when they signed in, in whole seconds, which is all that the tokens have; so a passkey that
     *                        was made within that second counts as one they had
     */
    boolean loginStands(long identityId, Instant authenticatedAt) {
        OffsetDateTime afterwards = authenticatedAt.truncatedTo(ChronoUnit.SECONDS).plusSeconds(1)
                .atOffset(ZoneOffset.UTC);
        return identities.findById(identityId).filter(this::maySignIn).isPresent()
                && passkeys.existsByIdentityIdAndCreatedAtBefore(identityId, afterwards);
    }

    /**
     * Decides a login with a passkey whose signature is right, and records it. Whatever the answer, it is audited; the
     * record of a success names the passkey, that of a refusal the identity. Who is signed in already only confirms who
     * they are: the audit says so, and their last login stays as it was.
     *
     * @return whether the administrator is signed in
     */
    boolean signIn(PlatformPasskeyUse use) {
        Optional<Identity> identity = passkeys.findIdentityIdByCredentialId(use.credentialId())
                .flatMap(identities::findByIdForUpdate);
        // Read behind the lock: another login may have moved the counter, and the passkey may be gone.
        Optional<PlatformPasskey> passkey = identity.flatMap(found -> passkeys.findByCredentialId(use.credentialId()));
        if (passkey.isEmpty()) {
            return refused(null, codeOf(PlatformLoginRefusal.PASSKEY_UNKNOWN), use.clientIp());
        }
        PlatformPasskey used = passkey.get();
        Long identityId = used.getIdentityId();
        if (identity.get().getStatus() != IdentityStatus.ACTIVE) {
            return refused(used, IDENTITY_NOT_ACTIVE, use.clientIp());
        }
        if (administrators.findByIdentityId(identityId).filter(PlatformAdmin::isActive).isEmpty()) {
            return refused(used, GRANT_NOT_ACTIVE, use.clientIp());
        }
        if (!used.canFollow(use.signatureCount())) {
            return refused(used, "signature-counter", use.clientIp());
        }
        used.recordUse(use.signatureCount(), use.backedUp(), OffsetDateTime.now());
        passkeys.save(used);
        boolean login = !identityId.equals(use.signedInAs());
        if (login) {
            identity.get().recordPasskeyLogin(use.clientIp());
            identities.save(identity.get());
        }
        auditFacts.recordPasskey(login ? PlatformAuditActions.SUPER_ADMIN_LOGIN_SUCCESS
                : PlatformAuditActions.SUPER_ADMIN_REVERIFIED, used, IdentityAuditFacts.REASON_PASSKEY, use.clientIp());
        return true;
    }

    /** Records a login that the login page refused by itself; the browser may have named any credential ID. */
    void recordRefusal(String credentialId, PlatformLoginRefusal reason, String clientIp) {
        refused(credentialId == null ? null : passkeys.findByCredentialId(credentialId).orElse(null), codeOf(reason),
                clientIp);
    }

    private boolean refused(PlatformPasskey passkey, String errorCode, String clientIp) {
        Long identityId = passkey == null ? null : passkey.getIdentityId();
        log.warn("[PlatformIdentity] platform login refused: identity={} passkey={} reason={} source={}", identityId,
                passkey == null ? null : passkey.getId(), errorCode, clientIp);
        auditFacts.recordRefusal(PlatformAuditActions.SUPER_ADMIN_LOGIN_FAILED, "IDENTITY",
                identityId == null ? null : String.valueOf(identityId), IdentityAuditFacts.REASON_PASSKEY, errorCode,
                clientIp);
        return false;
    }

    /** Records that a session of the platform console was ended; only who signs out does it themselves. */
    void recordSessionEnd(long identityId, PlatformSessionEnd reason, String clientIp) {
        auditFacts.record(PlatformAuditActions.SUPER_ADMIN_LOGOUT,
                reason == PlatformSessionEnd.SIGNED_OUT ? identityId : null, "IDENTITY", String.valueOf(identityId),
                codeOf(reason), clientIp);
    }

    /** The stable code of a reason, for example {@code signature-invalid}. */
    public static String codeOf(Enum<?> reason) {
        return reason.name().toLowerCase(Locale.ROOT).replace('_', '-');
    }

    /**
     * The WebAuthn user handle that all passkeys of an administrator are registered under. The first call makes it.
     */
    String userHandle(long identityId) {
        lock(identityId);
        byte[] handle = new byte[USER_HANDLE_BYTES];
        RANDOM.nextBytes(handle);
        administrators.giveUserHandle(identityId, Base64.getUrlEncoder().withoutPadding().encodeToString(handle));
        return administrators.findUserHandle(identityId).orElseThrow();
    }

    /**
     * Registers a passkey under the administrator's user handle.
     *
     * @param reason stable reason of the audit record
     * @return {@code false} when the passkey is registered already, no matter to whom; nothing changes then
     */
    boolean register(long identityId, NewPlatformPasskey passkey, String reason, String clientIp) {
        requireWellFormed(passkey);
        lock(identityId);
        if (administrators.findUserHandle(identityId).isEmpty()) {
            throw new IllegalStateException("identity " + identityId + " has no user handle for a passkey");
        }
        if (passkeys.existsByCredentialId(passkey.credentialId())) {
            return false;
        }
        PlatformPasskey registered = passkeys.save(new PlatformPasskey(ids.nextId(), identityId, passkey.credentialId(),
                passkey.attestationObject(), passkey.transports(), passkey.signatureCount(), passkey.backupEligible(),
                passkey.backedUp(), passkey.label(), OffsetDateTime.now()));
        auditFacts.recordPasskey(PlatformAuditActions.PASSKEY_REGISTERED, registered, reason, clientIp);
        return true;
    }

    private static void requireWellFormed(NewPlatformPasskey passkey) {
        require(CREDENTIAL_ID.matcher(passkey.credentialId()).matches(), "credentialId");
        require(ATTESTATION_OBJECT.matcher(passkey.attestationObject()).matches(), "attestationObject");
        require(passkey.transports().size() < 8
                && passkey.transports().stream().allMatch(name -> TRANSPORT.matcher(name).matches()), "transports");
        require(passkey.signatureCount() >= 0, "signatureCount");
        require(!passkey.label().isBlank() && LABEL.matcher(passkey.label()).matches(), "label");
    }

    private static void require(boolean valid, String field) {
        if (!valid) {
            throw new IllegalArgumentException(field + " is malformed");
        }
    }

    /**
     * Gives an administrator new passkeys and recovery codes in the place of all that they have.
     *
     * @param reason stable reason of the audit records
     * @return {@code false} when one of the passkeys is registered already, no matter to whom; nothing changes then
     */
    boolean replaceAll(long identityId, List<NewPlatformPasskey> registrations, List<String> codes, String reason,
                       String clientIp) {
        List<String> credentialIds = registrations.stream().map(NewPlatformPasskey::credentialId).distinct().toList();
        if (registrations.isEmpty() || credentialIds.size() != registrations.size()) {
            throw new IllegalArgumentException("not at least one passkey, and each of them once");
        }
        lock(identityId);
        if (credentialIds.stream().anyMatch(passkeys::existsByCredentialId)) {
            return false;
        }
        passkeys.findByIdentityIdOrderById(identityId).forEach(old -> remove(old, identityId, reason, clientIp));
        registrations.forEach(passkey -> register(identityId, passkey, reason, clientIp));
        replaceRecoveryCodes(identityId, codes, reason, clientIp);
        return true;
    }

    /**
     * Removes a passkey of an administrator, unless it is their last one. One that they do not have is as good as
     * removed.
     *
     * @param reason stable reason of the audit record
     * @return {@code false} when it is the last one, which stays
     */
    boolean remove(long identityId, String credentialId, String reason, String clientIp) {
        lock(identityId);
        List<PlatformPasskey> all = passkeys.findByIdentityIdOrderById(identityId);
        Optional<PlatformPasskey> removed =
                all.stream().filter(passkey -> passkey.getCredentialId().equals(credentialId)).findFirst();
        if (removed.isPresent() && all.size() == 1) {
            return false;
        }
        removed.ifPresent(passkey -> remove(passkey, identityId, reason, clientIp));
        return true;
    }

    /**
     * Takes everything from an administrator that they sign in and recover with. Nothing takes its place here: whoever
     * does this sends them the link to a new setup.
     *
     * @param actor the administrator who does it
     * @param reason stable reason of the audit records
     */
    void removeAll(long identityId, Long actor, String reason) {
        lock(identityId);
        passkeys.findByIdentityIdOrderById(identityId).forEach(passkey -> remove(passkey, actor, reason, null));
        recoveryCodes.deleteByIdentityId(identityId);
    }

    private void remove(PlatformPasskey passkey, Long actor, String reason, String clientIp) {
        passkeys.delete(passkey);
        auditFacts.recordPasskey(PlatformAuditActions.PASSKEY_REMOVED, actor, passkey, reason, clientIp);
    }

    int countPasskeys(long identityId) {
        return passkeys.findByIdentityIdOrderById(identityId).size();
    }

    /** Whether this identity has these passkeys, and there are some, and these recovery codes, used or not. */
    boolean areInForce(long identityId, List<NewPlatformPasskey> registrations, List<String> codes) {
        return !registrations.isEmpty() && registrations.stream()
                .allMatch(passkey -> passkeys.findIdentityIdByCredentialId(passkey.credentialId())
                        .filter(owner -> owner == identityId).isPresent())
                && recoveryCodes.findCodeHashes(identityId).equals(Set.copyOf(hashesOf(codes)));
    }

    /** {@value #RECOVERY_CODES} new recovery codes, in groups that a person can copy by hand. */
    static List<String> newRecoveryCodes() {
        return Stream.generate(() -> Stream.generate(PlatformCredentials::randomGroup).limit(RECOVERY_CODE_GROUPS)
                .collect(Collectors.joining("-"))).limit(RECOVERY_CODES).toList();
    }

    private static String randomGroup() {
        return RANDOM.ints(5, 0, RECOVERY_CODE_ALPHABET.length())
                .mapToObj(index -> RECOVERY_CODE_ALPHABET.substring(index, index + 1)).collect(Collectors.joining());
    }

    /**
     * Gives an administrator new recovery codes; the ones before stop working, used or not. Only hashes are kept.
     *
     * @param codes {@value #RECOVERY_CODES} different codes
     * @param reason stable reason of the audit record
     * @return {@code false} when these are the ones that the administrator has; nothing changes then, and those that
     *         were used stay used
     */
    boolean replaceRecoveryCodes(long identityId, List<String> codes, String reason, String clientIp) {
        List<String> hashes = hashesOf(codes);
        if (codes.size() != RECOVERY_CODES || hashes.size() != RECOVERY_CODES) {
            throw new IllegalArgumentException("not " + RECOVERY_CODES + " different recovery codes");
        }
        lock(identityId);
        if (recoveryCodes.findCodeHashes(identityId).equals(Set.copyOf(hashes))) {
            return false;
        }
        recoveryCodes.deleteByIdentityId(identityId);
        OffsetDateTime now = OffsetDateTime.now();
        hashes.forEach(hash -> recoveryCodes.save(new PlatformRecoveryCode(ids.nextId(), identityId, hash, now)));
        auditFacts.record(PlatformAuditActions.RECOVERY_CODES_GENERATED, identityId, "IDENTITY",
                String.valueOf(identityId), reason, clientIp);
        return true;
    }

    /**
     * Uses up a recovery code of the administrator with this mail address. A code signs nobody in, so its audit record
     * has no actor (super-admin §5). Whatever the answer, it is audited.
     *
     * @param email the mail address as it was typed
     * @param code the code as it was typed: in small or full-width letters, with any spaces or dashes, with an O for
     *             the 0 or an I or L for the 1
     * @return whose code it was, with that identity's row locked. Nothing for a wrong code or one that was used before,
     *         for an address that is nobody's or no administrator's, and for whoever may not sign in
     */
    Optional<Long> useRecoveryCode(String email, String code, String clientIp) {
        String address = email == null ? "" : email.strip();
        Optional<String> hash = hashOf(code);
        // Anybody can send codes, and the administrator's own login needs the row: a wrong code does not wait for it.
        Optional<Long> owner = hash.flatMap(known -> recoveryCodes.findOwnerOfUnused(address, known));
        if (owner.isEmpty()) {
            return codeRefused(identities.findIdByEmail(address).orElse(null), CODE_UNKNOWN, clientIp);
        }
        Long identityId = owner.get();
        Optional<String> obstacle = lockedObstacle(identityId);
        if (obstacle.isPresent()) {
            return codeRefused(identityId, obstacle.get(), clientIp);
        }
        if (recoveryCodes.use(identityId, hash.get(), OffsetDateTime.now()) != 1) {
            return codeRefused(identityId, CODE_UNKNOWN, clientIp);
        }
        auditFacts.record(PlatformAuditActions.RECOVERY_CODE_USED, null, "IDENTITY", String.valueOf(identityId),
                IdentityAuditFacts.REASON_RECOVERY_CODE, clientIp);
        return owner;
    }

    /** The hashes of those that are recovery codes, each once. */
    private static List<String> hashesOf(List<String> codes) {
        return codes.stream().map(PlatformCredentials::hashOf).flatMap(Optional::stream).distinct().toList();
    }

    private Optional<Long> codeRefused(Long identityId, String errorCode, String clientIp) {
        log.warn("[PlatformIdentity] recovery code refused: identity={} reason={} source={}", identityId, errorCode,
                clientIp);
        auditFacts.recordRefusal(PlatformAuditActions.RECOVERY_CODE_USED, "IDENTITY",
                identityId == null ? null : String.valueOf(identityId), IdentityAuditFacts.REASON_RECOVERY_CODE,
                errorCode, clientIp);
        return Optional.empty();
    }

    /** The hash of a recovery code however it was typed, or nothing for what is none. */
    static Optional<String> hashOf(String typed) {
        String code = typed == null ? "" : BETWEEN_GROUPS.matcher(Normalizer.normalize(typed, Normalizer.Form.NFKC))
                .replaceAll("").toUpperCase(Locale.ROOT)
                .replace('O', '0').replace('I', '1').replace('L', '1');
        return RECOVERY_CODE.matcher(code).matches()
                ? Optional.of(SecretHashing.sha256Base64Url(code))
                : Optional.empty();
    }

    private void lock(long identityId) {
        lockedObstacle(identityId).ifPresent(obstacle -> {
            throw new IllegalStateException("identity " + identityId + " has no platform grant in force: " + obstacle);
        });
    }

    /** Locks the identity's row and says what keeps it from new credentials, if anything; a first setup does not. */
    Optional<String> lockedObstacle(long identityId) {
        if (identities.findByIdForUpdate(identityId).filter(PlatformCredentials::maySetUp).isEmpty()) {
            return Optional.of(IDENTITY_NOT_ACTIVE);
        }
        return administrators.findByIdentityId(identityId).filter(PlatformAdmin::isActive).isPresent()
                ? Optional.empty()
                : Optional.of(GRANT_NOT_ACTIVE);
    }

    /** Locks the identity's row and says whether this administrator is in force: not ended, and with a passkey. */
    boolean lockedInForce(long identityId) {
        return lockedObstacle(identityId).isEmpty() && countPasskeys(identityId) > 0;
    }

    /** Whether the identity itself keeps nobody from new credentials; one that was never set up does not, either. */
    static boolean maySetUp(Identity identity) {
        return identity.getStatus() == IdentityStatus.ACTIVE || identity.getStatus() == IdentityStatus.PENDING_SETUP;
    }
}
