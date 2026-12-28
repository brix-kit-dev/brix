/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.identity.service;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.LongFunction;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.brix.platform.audit.api.PlatformAuditActions;
import io.brix.platform.identity.entity.Identity;
import io.brix.platform.identity.repository.SetupTokenRepository;
import io.runtime.sdk.capability.IdentityAccountCapability;
import io.runtime.sdk.capability.IdentityAccountCapability.NewPlatformPasskey;
import io.runtime.sdk.capability.IdentityAccountCapability.PlatformAccountOutcome;

/**
 * What platform administrators change about their own account: they add and remove passkeys and make new recovery codes
 * (identity-auth {@code BRX-IA-CRED-002}, {@code BRX-IA-CRED-004}). Each change and each refusal is in the platform
 * audit ({@code BRX-IA-AUDIT-001}), and {@link io.brix.platform.identity.event.SecurityNoticeHandler} mails the
 * administrator about each change.
 *
 * <p>The page has no session of its own: it says which passkey the person has just signed in with, and a change needs
 * that passkey to be registered still. So whoever took somebody's device can change nothing any more once its passkey
 * is removed. Every method works in the caller's unit of work and locks the identity's row first, then the links.</p>
 */
public class PlatformAccount {

    private static final Logger log = LoggerFactory.getLogger(PlatformAccount.class);

    private final PlatformCredentials credentials;
    private final SetupTokenRepository links;
    private final IdentityAuditFacts auditFacts;

    public PlatformAccount(PlatformCredentials credentials, SetupTokenRepository links, IdentityAuditFacts auditFacts) {
        this.credentials = Objects.requireNonNull(credentials, "credentials must not be null");
        this.links = Objects.requireNonNull(links, "links must not be null");
        this.auditFacts = Objects.requireNonNull(auditFacts, "auditFacts must not be null");
    }

    PlatformAccountOutcome add(String verifiedWith, NewPlatformPasskey passkey, String clientIp) {
        return change(PlatformAuditActions.PASSKEY_REGISTERED, verifiedWith, clientIp, person -> {
            if (credentials.countPasskeys(person) >= IdentityAccountCapability.MAX_PLATFORM_PASSKEYS) {
                return PlatformAccountOutcome.TOO_MANY_PASSKEYS;
            }
            return credentials.register(person, passkey, IdentityAuditFacts.REASON_PLATFORM_ACCOUNT, clientIp)
                    ? PlatformAccountOutcome.DONE : PlatformAccountOutcome.PASSKEY_TAKEN;
        });
    }

    PlatformAccountOutcome remove(String verifiedWith, String credentialId, String clientIp) {
        return change(PlatformAuditActions.PASSKEY_REMOVED, verifiedWith, clientIp, person ->
                credentials.remove(person, credentialId, IdentityAuditFacts.REASON_PLATFORM_ACCOUNT, clientIp)
                        ? PlatformAccountOutcome.DONE : PlatformAccountOutcome.LAST_PASSKEY);
    }

    PlatformAccountOutcome replaceRecoveryCodes(String verifiedWith, List<String> codes, String clientIp) {
        return change(PlatformAuditActions.RECOVERY_CODES_GENERATED, verifiedWith, clientIp, person -> {
            if (credentials.replaceRecoveryCodes(person, codes, IdentityAuditFacts.REASON_PLATFORM_ACCOUNT, clientIp)) {
                // Whoever fears that somebody has a code wants the link that it was used for to be over as well.
                links.useUp(person, Set.of(SetupTokenPurposes.RECOVERY_CODE), OffsetDateTime.now());
            }
            return PlatformAccountOutcome.DONE;
        });
    }

    private PlatformAccountOutcome change(String action, String verifiedWith, String clientIp,
                                          LongFunction<PlatformAccountOutcome> change) {
        Optional<Identity> person = credentials.lockOwnerOf(verifiedWith);
        PlatformAccountOutcome outcome = person.filter(credentials::maySignIn)
                .map(identity -> change.apply(identity.getId())).orElse(PlatformAccountOutcome.NOT_VERIFIED);
        if (outcome != PlatformAccountOutcome.DONE) {
            String identityId = person.map(identity -> String.valueOf(identity.getId())).orElse(null);
            String errorCode = PlatformCredentials.codeOf(outcome);
            log.warn("[PlatformIdentity] platform account change refused: identity={} action={} reason={} source={}",
                    identityId, action, errorCode, clientIp);
            // Whoever may not sign in any more is no actor of the platform's (super-admin §5), only whom it is about.
            auditFacts.recordRefusal(action, outcome == PlatformAccountOutcome.NOT_VERIFIED ? null
                    : person.map(Identity::getId).orElse(null), "IDENTITY", identityId,
                    IdentityAuditFacts.REASON_PLATFORM_ACCOUNT, errorCode, clientIp);
        }
        return outcome;
    }
}
