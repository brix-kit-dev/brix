/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 */
package io.runtime.sdk.capability;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

import io.runtime.sdk.annotation.Since;

/**
 * Global identity account capability.
 *
 * <p>This narrow contract owns identity credentials and their setup, the version
 * of an identity's tokens, the lock of the platform login, platform administrators'
 * passkeys, and platform-admin grant lookup. It intentionally excludes
 * tenant membership/principalship state.</p>
 *
 * @since 3.2.0
 */
@Since("3.2.0")
public interface IdentityAccountCapability {

    /**
     * How many passkeys a platform administrator may have: more than a person needs, and few enough to look through.
     *
     * @since 3.4.0
     */
    int MAX_PLATFORM_PASSKEYS = 10;

    Optional<IdentityRecord> findIdentityByEmail(String email);

    Optional<IdentityRecord> findIdentityById(Long id);

    long getTokenVersion(Long identityId);

    /**
     * Decides an attempt at the first step of the platform console's own login, the password, which the caller has
     * checked before: that is slow on purpose and must not hold up others. {@link #completePlatformLogin} decides the
     * second step. Both share one count of failures: the {@code maxAttempts}-th since the last login that got through
     * both locks that login for {@code lockMinutes}; once the lock has run out, the count starts anew.
     *
     * <p>Attempts of one identity are decided one after the other, so however many arrive together, no more of them are
     * tried than one by one. The caller answers by the decision alone. While the login is locked, the right password or
     * code is refused like a wrong one, so the answer does not tell that a guess was right.</p>
     *
     * <p>Only that login is locked, see {@link #platformLoginLockedUntil(Long)}. The identity keeps its status and
     * its token version, so whoever fails there keeps nobody out of the other entries and ends no session (root
     * {@code BRX-RS-SECURITY-014}).</p>
     *
     * @param identityId identity ID
     * @param matched whether the password was right; if so, the count of failures stays as it is, or whoever knows the
     *     password could try codes without an end
     * @param maxAttempts failures that lock the platform login
     * @param lockMinutes how long the lock lasts
     * @param clientIp source address for the audit record of a lock, may be {@code null}
     * @return what the caller answers
     * @since 3.3.0
     */
    PlatformLoginDecision decidePlatformLogin(
            Long identityId, boolean matched, int maxAttempts, int lockMinutes, String clientIp);

    /**
     * Checks the code of the second step of the platform console's own login and decides the attempt.
     * {@link PlatformLoginDecision#PASSED} completes the login: the code is used up, the count of failures that both
     * steps share starts anew and the login is recorded, all at once. A code that was used before fails like a wrong
     * one (RFC 6238 §5.2); while the login is locked, no code is used up.
     *
     * @param identityId identity ID
     * @param code user supplied code
     * @param maxAttempts failures that lock the platform login, as for the first step
     * @param lockMinutes how long the lock lasts
     * @param clientIp source address of the login, may be {@code null}
     * @return what the caller answers
     * @since 3.3.0
     */
    PlatformLoginDecision completePlatformLogin(
            Long identityId, String code, int maxAttempts, int lockMinutes, String clientIp);

    /**
     * Until when failed logins keep the identity out of the platform console's own login. The other entries do not
     * ask: a lock applies only to the entry where the failures happened (root {@code BRX-RS-SECURITY-014}).
     *
     * @param identityId identity ID
     * @return the end of the lock, or empty when that login is not locked now
     * @since 3.3.0
     */
    Optional<Instant> platformLoginLockedUntil(Long identityId);

    Optional<PlatformAdminRecord> findActivePlatformAdmin(Long identityId);

    /**
     * Returns whether the identity has a bound TOTP factor.
     *
     * <p>Owners that do not manage TOTP factors keep this default; callers then treat the
     * identity as having no second factor.</p>
     *
     * @param identityId identity ID
     * @return {@code true} when a TOTP factor is bound
     * @since 3.2.0
     */
    default boolean isTotpEnabled(Long identityId) {
        return false;
    }

    /**
     * Verifies a TOTP code against the identity's bound factor inside the identity Owner;
     * the shared secret never leaves the Owner (identity-auth {@code BRX-IA-CRED-003}).
     * A code is accepted at most once (RFC 6238 §5.2): a code whose time step is not later
     * than the last accepted step is rejected.
     *
     * <p>Owners that do not manage TOTP factors keep this default and fail closed.</p>
     *
     * @param identityId identity ID
     * @param code user supplied code
     * @return {@code true} when the code is valid and has not been used before
     * @since 3.2.0
     */
    default boolean verifyTotp(Long identityId, String code) {
        return false;
    }

    /**
     * Finds the credential setup a one-time setup token opens on the hosted setup page of the
     * identity protocol surface (identity-auth {@code BRX-IA-ONBOARD-002}). Only setups of that
     * page are found; a token of another purpose, or one that is used, expired or superseded,
     * finds nothing.
     *
     * <p>Owners that do not manage setup tokens keep this default.</p>
     *
     * @param setupToken raw token of the setup link
     * @return the setup, while the token can still complete it
     * @since 3.2.0
     */
    default Optional<CredentialSetupRecord> findCredentialSetup(String setupToken) {
        return Optional.empty();
    }

    /**
     * Checks a password the identity is about to set against the security profile
     * (identity-auth {@code BRX-IA-CRED-001}): its length, the list of breached passwords and the
     * identity's own account name. There are no composition rules.
     *
     * <p>Owners that do not manage passwords keep this default and accept none.</p>
     *
     * @param identityId identity ID
     * @param password new password
     * @return empty when the password is acceptable, otherwise why it is not
     * @since 3.2.0
     */
    default Optional<PasswordRejection> rejectNewPassword(Long identityId, String password) {
        return Optional.of(PasswordRejection.UNAVAILABLE);
    }

    /**
     * Starts the TOTP enrollment of a credential setup: the Owner generates a new shared secret,
     * keeps it encrypted and returns the {@code otpauth} URI for the authenticator app. A later
     * call replaces the secret; the factor is only bound when the setup completes.
     *
     * <p>Owners that do not manage TOTP factors keep this default.</p>
     *
     * @param setupToken raw token of the setup link
     * @return the {@code otpauth} URI, while the token can still complete its setup
     * @since 3.2.0
     */
    default Optional<String> beginTotpEnrollment(String setupToken) {
        return Optional.empty();
    }

    /**
     * Completes a credential setup in one Owner transaction: verifies the code against the
     * enrolled secret, sets the password, binds the TOTP factor, activates the identity and
     * consumes the token (identity-auth {@code BRX-IA-ONBOARD-002}).
     *
     * <p>Owners that do not manage setup tokens keep this default and complete nothing.</p>
     *
     * @param setupToken raw token of the setup link
     * @param passwordHash hash of the new password from {@link PasswordCapability}, of a password
     *                     {@link #rejectNewPassword(Long, String)} accepted
     * @param totpCode code the authenticator app shows
     * @return the outcome
     * @since 3.2.0
     */
    default CredentialSetupOutcome completeCredentialSetup(String setupToken, String passwordHash, String totpCode) {
        return CredentialSetupOutcome.UNAVAILABLE;
    }

    /**
     * What the platform's login page needs to check a signature with a platform administrator's passkey. It says
     * nothing about whether that administrator may sign in; {@link #completePlatformPasskeyLogin} decides that.
     *
     * <p>Owners that keep no passkeys keep this default and find none.</p>
     *
     * @param credentialId the passkey's credential ID in base64url without padding, as the browser sends it
     * @return the passkey, or empty if there is none with this ID
     * @since 3.4.0
     */
    default Optional<PlatformPasskeyRecord> findPlatformPasskey(String credentialId) {
        return Optional.empty();
    }

    /**
     * Decides a platform login with a passkey, the only step there is, and records it (identity-auth
     * {@code BRX-IA-CRED-002}). The caller has verified the signature, the challenge, the origin and that the
     * authenticator verified its user.
     *
     * <p>Refused are a passkey that is no longer there, an identity or a platform grant that is not active, and a
     * signature counter that has not grown: the passkey may have been copied, or the same signature came before. The
     * login and its refusal are both in the platform audit, or this throws and nobody is signed in. The caller's answer
     * must not tell why a login was refused.</p>
     *
     * <p>Owners that keep no passkeys keep this default and sign nobody in.</p>
     *
     * @param use the passkey and what its authenticator said about it
     * @return whether the administrator is signed in
     * @since 3.4.0
     */
    default boolean completePlatformPasskeyLogin(PlatformPasskeyUse use) {
        return false;
    }

    /**
     * Records that the platform's login page refused a login by itself, so that {@link #completePlatformPasskeyLogin}
     * was not asked (identity-auth {@code BRX-IA-AUDIT-001}). The refusal is in the platform audit, or this throws.
     *
     * <p>Owners that keep no passkeys keep this default, which throws.</p>
     *
     * @param credentialId the credential ID that the browser named, may be {@code null}
     * @param reason why the login was refused
     * @param clientIp source address for the audit record, may be {@code null}
     * @since 3.4.0
     */
    default void recordPlatformLoginRefusal(String credentialId, PlatformLoginRefusal reason, String clientIp) {
        throw new UnsupportedOperationException("This identity Owner records no logins with a passkey");
    }

    /**
     * Records that a session of the platform console was ended (identity-auth {@code BRX-IA-AUDIT-001}). The caller
     * ends it first, so that it is over even when this throws. A session that merely runs out is not recorded.
     *
     * <p>Owners that keep no passkeys keep this default, which throws.</p>
     *
     * @param identityId whose session it was
     * @param reason why it was ended
     * @param clientIp source address for the audit record, may be {@code null}
     * @since 3.4.0
     */
    default void recordPlatformSessionEnd(Long identityId, PlatformSessionEnd reason, String clientIp) {
        throw new UnsupportedOperationException("This identity Owner records no logins with a passkey");
    }

    /**
     * Sends a platform administrator the link to a new setup, for one of their recovery codes (identity-auth
     * {@code BRX-IA-RECOVERY-001}). The code is used up, and so are the setup links of before. The link goes to the
     * registered mailbox, and its setup asks for the same code again, so that neither of the two is enough. What the
     * administrator signs in with works until that setup is completed.
     *
     * <p>The start is in the platform audit and the mail is handed over, or this throws and the code still works. A
     * refusal is in the platform audit as well, or this throws.</p>
     *
     * <p>Owners that keep no recovery codes keep this default and send none.</p>
     *
     * @param email the mail address, as the person typed it
     * @param recoveryCode the recovery code, as the person typed it
     * @param clientIp source address for the audit record and the mail, may be {@code null}
     * @return whether a link was sent; why not is only in the audit, and no answer may tell a wrong address from a
     *         wrong code
     * @since 3.4.0
     */
    default boolean sendPlatformSetupLink(String email, String recoveryCode, String clientIp) {
        return false;
    }

    /**
     * Sends a platform administrator the link to a new setup, because an operator of the host asks for it (identity-auth
     * {@code BRX-IA-RECOVERY-001}): for somebody who has neither a passkey nor a recovery code, or never had one. The
     * setup links of before are used up. What the administrator signs in with works until the new setup is completed.
     *
     * <p>The link goes to the registered mailbox and nowhere else: the operator never sees it. The start is in the
     * platform audit with who asked, why, and how they made sure of the person, and the mail is handed over, or this
     * throws and there is no new link. A refusal is in the platform audit as well, or this throws.</p>
     *
     * @param request what the operator asks for
     * @return whether a link was sent; {@code false} when nobody with this address may set up as a platform
     *         administrator, and the audit and the log say why
     * @throws UnsupportedOperationException when this identity Owner keeps no passkeys
     * @since 3.4.0
     */
    default boolean sendPlatformSetupLink(OperatorSetupRequest request) {
        throw new UnsupportedOperationException("This identity Owner sends no setup links for operators");
    }

    /**
     * Opens the setup of a platform administrator with the token of a setup link (identity-auth
     * {@code BRX-IA-ONBOARD-001} and {@code BRX-IA-RECOVERY-001}). Opening a link does not use it up.
     *
     * <p>Refused are a token that is unknown, used, superseded or expired, and a person whose identity is locked or
     * disabled or whose platform grant is not active. The refusal is in the platform audit, or this throws; so is a
     * wrong recovery code.</p>
     *
     * <p>Owners that keep no passkeys keep this default and open none.</p>
     *
     * @param setupToken raw token of the setup link
     * @param recoveryCode the recovery code that the link was asked for with, as the person typed it, or {@code null}
     *        as long as they were not asked
     * @param clientIp source address for the audit record, may be {@code null}
     * @return the setup, or empty if the token opens none
     * @since 3.4.0
     */
    default Optional<PlatformSetupRecord> openPlatformSetup(String setupToken, String recoveryCode, String clientIp) {
        return Optional.empty();
    }

    /**
     * New recovery codes for the setup page to show. They work once {@link #completePlatformSetup} has taken them.
     *
     * <p>Owners that keep no recovery codes keep this default, which throws.</p>
     *
     * @return the codes, as a person reads and types them
     * @since 3.4.0
     */
    default List<String> newPlatformRecoveryCodes() {
        throw new UnsupportedOperationException("This identity Owner keeps no recovery codes");
    }

    /**
     * Completes the setup of a platform administrator, in one Owner transaction and with all of it in the platform
     * audit: these passkeys and recovery codes take the place of those before them, an identity that was never set up
     * becomes active, and all setup links of this person are used up. What the person has as staff stays as it is.
     *
     * <p>A completion whose answer was lost can come again; it is completed and changes nothing. That is so for the
     * same passkeys and recovery codes only: with others it brings a used link, for what the person has stored is not
     * what works.</p>
     *
     * <p>Owners that keep no passkeys keep this default and complete none.</p>
     *
     * @param setup what the setup page has collected, after the person confirmed that the recovery codes are stored
     * @return the outcome; nothing has changed unless it is {@code COMPLETED}
     * @since 3.4.0
     */
    default PlatformSetupOutcome completePlatformSetup(PlatformSetupCompletion setup) {
        return PlatformSetupOutcome.INVALID_TOKEN;
    }

    /**
     * What a platform administrator signs in and recovers with, for the page where they look after it.
     *
     * <p>That page asks for a passkey first, and this and the three changes below take the one that was used in the
     * place of the person: when it has been removed since, or its administrator may not sign in any more, they do
     * nothing.</p>
     *
     * <p>Owners that keep no passkeys keep this default and know no account.</p>
     *
     * @param verifiedWith credential ID of the passkey that the administrator has just signed in with
     * @return the account, or empty when that passkey stands for nobody any more
     * @since 3.4.0
     */
    default Optional<PlatformAccountRecord> findPlatformAccount(String verifiedWith) {
        return Optional.empty();
    }

    /**
     * Registers another passkey of a platform administrator, up to {@link #MAX_PLATFORM_PASSKEYS}. It is in the platform
     * audit, or this throws and it is not registered; so is a refusal. The administrator is told by mail.
     *
     * <p>Owners that keep no passkeys keep this default and register none.</p>
     *
     * @param verifiedWith as for {@link #findPlatformAccount}
     * @param passkey the new passkey
     * @param clientIp source address for the audit record, may be {@code null}
     * @return the outcome; nothing has changed unless it is {@code DONE}
     * @since 3.4.0
     */
    default PlatformAccountOutcome addPlatformPasskey(String verifiedWith, NewPlatformPasskey passkey,
                                                      String clientIp) {
        return PlatformAccountOutcome.NOT_VERIFIED;
    }

    /**
     * Removes a passkey of a platform administrator, but never the last one. Nobody signs in with it any more, and the
     * platform sessions that were opened with it are renewed no more. It is in the platform audit, or this throws and
     * the passkey stays; so is a refusal. The administrator is told by mail.
     *
     * <p>Owners that keep no passkeys keep this default and remove none.</p>
     *
     * @param verifiedWith as for {@link #findPlatformAccount}
     * @param credentialId the passkey to remove. One that the administrator does not have is as good as removed
     * @param clientIp source address for the audit record, may be {@code null}
     * @return the outcome; nothing has changed unless it is {@code DONE}
     * @since 3.4.0
     */
    default PlatformAccountOutcome removePlatformPasskey(String verifiedWith, String credentialId, String clientIp) {
        return PlatformAccountOutcome.NOT_VERIFIED;
    }

    /**
     * Gives a platform administrator new recovery codes in the place of the ones before, used or not. A setup link that
     * was asked for with one of those stops working too. It is in the platform audit, or this throws and the codes
     * before still work; so is a refusal. The administrator is told by mail. The same codes once more, because the
     * answer was lost, are {@code DONE} and change nothing.
     *
     * <p>Owners that keep no recovery codes keep this default and replace none.</p>
     *
     * @param verifiedWith as for {@link #findPlatformAccount}
     * @param recoveryCodes the codes of {@link #newPlatformRecoveryCodes()} that the person has stored
     * @param clientIp source address for the audit record, may be {@code null}
     * @return the outcome; nothing has changed unless it is {@code DONE}
     * @since 3.4.0
     */
    default PlatformAccountOutcome replacePlatformRecoveryCodes(String verifiedWith, List<String> recoveryCodes,
                                                                String clientIp) {
        return PlatformAccountOutcome.NOT_VERIFIED;
    }

    /**
     * A credential setup the hosted setup page may complete.
     *
     * @param identityId identity being set up
     * @param email its email, shown on the page
     * @param purpose stable purpose of the setup token
     * @param expiresAt when the token expires
     * @since 3.2.0
     */
    record CredentialSetupRecord(Long identityId, String email, String purpose, Instant expiresAt) {
    }

    /**
     * Why a new password is not accepted.
     *
     * @since 3.2.0
     */
    enum PasswordRejection {
        /** Shorter than the security profile allows. */
        TOO_SHORT,
        /** Longer than the security profile allows. */
        TOO_LONG,
        /** On the list of passwords known from breaches, or a trivial sequence. */
        BREACHED,
        /** Contains the identity's account name. */
        CONTAINS_ACCOUNT_NAME,
        /** The Owner cannot check passwords. */
        UNAVAILABLE
    }

    /**
     * Result of completing a credential setup.
     *
     * @since 3.2.0
     */
    enum CredentialSetupOutcome {
        /** The identity is active with its password and TOTP factor. */
        COMPLETED,
        /** The token no longer opens a setup. */
        INVALID_TOKEN,
        /** The code does not match the enrolled secret, or no enrollment was started. */
        INVALID_CODE,
        /** The Owner cannot complete setups. */
        UNAVAILABLE
    }

    /**
     * Identity record containing credential state. Sensitive fields such as
     * {@code passwordHash} are server-side only and must never be exposed.
     */
    record IdentityRecord(
            Long id,
            String email,
            String username,
            String passwordHash,
            String status,
            boolean passwordMustChange,
            long tokenVersion
    ) {
        @Override
        public String toString() {
            return "IdentityRecord{id=%s,email=%s,username=%s,status=%s,passwordMustChange=%s,tokenVersion=%s}"
                    .formatted(id, email, username, status, passwordMustChange, tokenVersion);
        }
    }

    /**
     * What becomes of an attempt at the platform console's own login.
     *
     * @since 3.3.0
     */
    enum PlatformLoginDecision {
        /** The password or code was right: the login goes on, or is complete. */
        PASSED,
        /** It was wrong and counts as a failure, perhaps as the one that locks the login. */
        FAILED,
        /** Failures before it lock the login: it does not count, and the answer must not tell whether it was right. */
        LOCKED,
        /** This host cannot check codes, only at the second step: nobody gets through, and it does not count. */
        UNAVAILABLE
    }

    record PlatformAdminRecord(Long adminId, Long identityId, String adminRole, boolean mfaEnabled) {
    }

    /**
     * A platform administrator's passkey. It holds no secret: the private key never leaves the authenticator. Binary
     * values are in base64url without padding.
     *
     * @param identityId whose passkey it is
     * @param userHandle the WebAuthn user handle it was registered under; an answer of the authenticator that names
     *     another one is not from this passkey
     * @param credentialId its credential ID
     * @param attestationObject the attestation object of its registration, which holds the public key
     * @param transports how the authenticator can be reached, as the browser named it
     * @param backupEligible whether the authenticator may copy it to other devices
     * @since 3.4.0
     */
    record PlatformPasskeyRecord(Long identityId, String userHandle, String credentialId, String attestationObject,
                                 List<String> transports, boolean backupEligible) {
    }

    /**
     * A use of a platform administrator's passkey, as its authenticator signed it.
     *
     * @param credentialId the passkey's credential ID in base64url without padding
     * @param signatureCount the authenticator's signature counter
     * @param backedUp whether the authenticator has copied the passkey to other devices
     * @param clientIp source address for the audit record, may be {@code null}
     * @since 3.4.0
     */
    record PlatformPasskeyUse(String credentialId, long signatureCount, boolean backedUp, String clientIp) {
    }

    /**
     * What an operator of the host asks for when a platform administrator has to be set up again. All but the mail
     * address goes into the platform audit, which holds no mail addresses and no links; so neither do the two texts.
     *
     * @param email the administrator's registered mail address
     * @param operator who asks: the name under which the management port knows them
     * @param reason why
     * @param confirmation how the operator made sure, by another way than that mailbox, that this is what the
     *        administrator wants and that the mailbox is still theirs
     * @since 3.4.0
     */
    record OperatorSetupRequest(String email, String operator, String reason, String confirmation) {

        private static final int LONGEST_ADDRESS = 255;
        private static final int LONGEST_TEXT = 200;
        /** What nobody sees or what breaks the line, by which a text could pass for another one. */
        private static final Pattern UNSEEN = Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Cs}\\p{Zl}\\p{Zp}]");

        /**
         * Takes the texts without the spaces around them.
         *
         * @throws IllegalArgumentException when one is missing or cannot be recorded; the message says which
         */
        public OperatorSetupRequest {
            email = email == null ? "" : email.strip();
            if (email.isEmpty() || email.length() > LONGEST_ADDRESS) {
                throw new IllegalArgumentException("email has to be the administrator's registered mail address");
            }
            operator = line("operator", operator);
            reason = text("reason", reason);
            confirmation = text("confirmation", confirmation);
        }

        private static String line(String name, String value) {
            String line = value == null ? "" : value.strip();
            if (line.isEmpty() || line.length() > LONGEST_TEXT || UNSEEN.matcher(line).find()) {
                throw new IllegalArgumentException(name + " has to be one line of at most " + LONGEST_TEXT
                        + " characters, without hidden ones");
            }
            return line;
        }

        private static String text(String name, String value) {
            String text = line(name, value);
            if (text.indexOf('@') >= 0 || text.contains("://")) {
                throw new IllegalArgumentException(name + " goes into the audit, so it must not hold a mail address "
                        + "or a link");
            }
            return text;
        }
    }

    /**
     * The setup of a platform administrator that a setup link opened.
     *
     * @param identityId whose setup it is
     * @param email their email, shown on the page
     * @param userHandle the WebAuthn user handle to register their passkeys under, in base64url without padding
     * @param firstSetup whether they were never set up; otherwise the setup replaces what they have
     * @param recoveryCodeNeeded whether the link was asked for with a recovery code that has not been given again; the
     *        setup cannot be completed without it
     * @since 3.4.0
     */
    record PlatformSetupRecord(Long identityId, String email, String userHandle, boolean firstSetup,
                               boolean recoveryCodeNeeded) {
    }

    /**
     * A new passkey of a platform administrator. The caller has verified its registration: the challenge, the origin
     * and that the authenticator verified its user. Binary values are in base64url without padding.
     *
     * @param credentialId its credential ID, the one that the attestation object names
     * @param attestationObject the attestation object, which holds the public key
     * @param transports how the authenticator can be reached, as the browser named it
     * @param signatureCount the authenticator's signature counter
     * @param backupEligible whether the authenticator may copy it to other devices
     * @param backedUp whether the authenticator has done so
     * @param label the name that the person gave it
     * @since 3.4.0
     */
    record NewPlatformPasskey(String credentialId, String attestationObject, List<String> transports,
                              long signatureCount, boolean backupEligible, boolean backedUp, String label) {

        /** Keeps its own copy of the list. */
        public NewPlatformPasskey {
            transports = List.copyOf(transports);
        }
    }

    /**
     * What completes the setup of a platform administrator.
     *
     * @param setupToken raw token of the setup link
     * @param usedRecoveryCode the recovery code that the link was asked for with, as the person typed it on the setup
     *        page, or {@code null} for a link that was not
     * @param passkeys the new passkeys, at least one
     * @param recoveryCodes the codes of {@link #newPlatformRecoveryCodes()} that the page has shown
     * @param clientIp source address for the audit record, may be {@code null}
     * @since 3.4.0
     */
    record PlatformSetupCompletion(String setupToken, String usedRecoveryCode, List<NewPlatformPasskey> passkeys,
                                   List<String> recoveryCodes, String clientIp) {

        /** Keeps its own copies of the lists. */
        public PlatformSetupCompletion {
            passkeys = List.copyOf(passkeys);
            recoveryCodes = List.copyOf(recoveryCodes);
        }

        @Override
        public String toString() {
            return "PlatformSetupCompletion[passkeys=" + passkeys.size() + ", setupToken and codes=<redacted>]";
        }
    }

    /**
     * Result of completing the setup of a platform administrator.
     *
     * @since 3.4.0
     */
    enum PlatformSetupOutcome {
        /** The administrator signs in with the new passkeys from now on. */
        COMPLETED,
        /** The token no longer opens a setup. */
        INVALID_TOKEN,
        /** One of the passkeys is registered already. */
        PASSKEY_TAKEN
    }

    /**
     * What a platform administrator signs in and recovers with.
     *
     * @param identityId whose account it is
     * @param email their email, shown on the page
     * @param userHandle the WebAuthn user handle to register their passkeys under, in base64url without padding
     * @param passkeys their passkeys, the oldest first
     * @param recoveryCodesLeft how many of their recovery codes were not used yet
     * @param recoveryCodesMadeAt when these codes were made, by which the person knows them; {@code null} without any
     * @since 3.4.0
     */
    record PlatformAccountRecord(Long identityId, String email, String userHandle,
                                 List<PlatformPasskeySummary> passkeys, int recoveryCodesLeft,
                                 Instant recoveryCodesMadeAt) {

        /** Takes a copy of the list. */
        public PlatformAccountRecord {
            passkeys = List.copyOf(passkeys);
        }
    }

    /**
     * A platform administrator's passkey as they see it.
     *
     * @param credentialId its credential ID in base64url without padding
     * @param label the name that the person gave it
     * @param transports how the authenticator can be reached, as the browser named it
     * @param backupEligible whether the authenticator may copy it to other devices
     * @param registeredAt when it was registered
     * @param lastUsedAt when somebody last signed in with it, or {@code null}
     * @since 3.4.0
     */
    record PlatformPasskeySummary(String credentialId, String label, List<String> transports, boolean backupEligible,
                                  Instant registeredAt, Instant lastUsedAt) {
    }

    /**
     * What becomes of a change that a platform administrator makes to their own account.
     *
     * @since 3.4.0
     */
    enum PlatformAccountOutcome {
        /** It is as the person asked for. */
        DONE,
        /** The passkey that they signed in with is registered no more, or they may not sign in any more. */
        NOT_VERIFIED,
        /** The new passkey is registered already, no matter to whom. */
        PASSKEY_TAKEN,
        /** It is their only passkey. */
        LAST_PASSKEY,
        /** They have {@link IdentityAccountCapability#MAX_PLATFORM_PASSKEYS} already. */
        TOO_MANY_PASSKEYS
    }

    /**
     * Why the platform's login page refuses a login by itself.
     *
     * @since 3.4.0
     */
    enum PlatformLoginRefusal {
        /** The page had asked for no signature, or too long ago, or had got one already. */
        CHALLENGE_SPENT,
        /** There is no platform administrator's passkey with this credential ID. */
        PASSKEY_UNKNOWN,
        /** The signature is wrong or was made for something else, or its user was not verified. */
        SIGNATURE_INVALID
    }

    /**
     * Why a session of the platform console was ended.
     *
     * @since 3.4.0
     */
    enum PlatformSessionEnd {
        /** The administrator signed out. */
        SIGNED_OUT,
        /** Its refresh token was used twice, so somebody else may have it. */
        REFRESH_TOKEN_REPLAYED
    }
}
