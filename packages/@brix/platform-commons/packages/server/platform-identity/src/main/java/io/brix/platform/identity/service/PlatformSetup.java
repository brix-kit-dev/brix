/*
 * Copyright 2026 Brix Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.brix.platform.identity.service;

import java.time.OffsetDateTime;
import java.util.Objects;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.brix.platform.audit.api.PlatformAuditActions;
import io.brix.platform.identity.entity.Identity;
import io.brix.platform.identity.entity.PlatformAdmin;
import io.brix.platform.identity.entity.SetupToken;
import io.brix.platform.identity.enums.IdentityStatus;
import io.brix.platform.identity.repository.IdentityRepository;
import io.brix.platform.identity.repository.PlatformAdminRepository;
import io.brix.platform.identity.repository.SetupTokenRepository;
import io.brix.platform.identity.security.SecretHashing;
import io.runtime.sdk.capability.IdentityAccountCapability.OperatorSetupRequest;
import io.runtime.sdk.capability.IdentityAccountCapability.PlatformSetupCompletion;
import io.runtime.sdk.capability.IdentityAccountCapability.PlatformSetupOutcome;
import io.runtime.sdk.capability.IdentityAccountCapability.PlatformSetupRecord;

/**
 * The setup of platform administrators with a setup link, for the first time or again (identity-auth
 * {@code BRX-IA-ONBOARD-001} and {@code BRX-IA-RECOVERY-001}, super-admin §15.5). What the hosted page collects is
 * kept by the page's own server until the person has confirmed it; here it becomes true in one step.
 *
 * <p>Every method works in the caller's unit of work. Rows are locked in one order: the state of the bootstrap, the
 * identity, the link, the grant. Whoever changes an administrator's row in between waits, or is seen.</p>
 */
public class PlatformSetup {

    private static final Logger log = LoggerFactory.getLogger(PlatformSetup.class);

    private final SetupTokenRepository links;
    private final IdentityRepository identities;
    private final PlatformAdminRepository administrators;
    private final PlatformCredentials credentials;
    private final BootstrapCompletionListener bootstrap;
    private final PlatformSetupLinks mail;
    private final IdentityAuditFacts auditFacts;

    public PlatformSetup(
            SetupTokenRepository links,
            IdentityRepository identities,
            PlatformAdminRepository administrators,
            PlatformCredentials credentials,
            BootstrapCompletionListener bootstrap,
            PlatformSetupLinks mail,
            IdentityAuditFacts auditFacts) {
        this.links = Objects.requireNonNull(links, "links must not be null");
        this.identities = Objects.requireNonNull(identities, "identities must not be null");
        this.administrators = Objects.requireNonNull(administrators, "administrators must not be null");
        this.credentials = Objects.requireNonNull(credentials, "credentials must not be null");
        this.bootstrap = Objects.requireNonNull(bootstrap, "bootstrap must not be null");
        this.mail = Objects.requireNonNull(mail, "mail must not be null");
        this.auditFacts = Objects.requireNonNull(auditFacts, "auditFacts must not be null");
    }

    /** What a link opens; the three rows are locked. */
    private record Opened(SetupToken link, Identity identity, PlatformAdmin grant) {

        boolean first() {
            return identity.getStatus() == IdentityStatus.PENDING_SETUP;
        }
    }

    /**
     * Sends the administrator with this mail address a link to a new setup and uses the recovery code up; a refusal is
     * audited.
     */
    boolean sendLink(String email, String recoveryCode, String clientIp) {
        Optional<Identity> person =
                credentials.useRecoveryCode(email, recoveryCode, clientIp).flatMap(identities::findById);
        person.ifPresent(administrator -> mail.sendForRecoveryCode(administrator,
                PlatformCredentials.hashOf(recoveryCode).orElseThrow(), clientIp));
        return person.isPresent();
    }

    /** Sends the administrator with this mail address the link that an operator asks for; a refusal is audited. */
    boolean sendLink(OperatorSetupRequest request) {
        Optional<Long> person = identities.findIdByEmail(request.email());
        Optional<String> obstacle = person.isEmpty()
                ? Optional.of("identity-unknown") : credentials.lockedObstacle(person.get());
        if (obstacle.isPresent()) {
            log.warn("[PlatformIdentity] setup link refused: operator={} identity={} reason={}", request.operator(),
                    person.orElse(null), obstacle.get());
            auditFacts.recordForOperator(PlatformAuditActions.SETUP_TOKEN_ISSUED, "IDENTITY",
                    person.map(String::valueOf).orElse(null),
                    IdentityAuditFacts.setupReason(SetupTokenPurposes.OPERATOR_RESET), obstacle.get(), request);
            return false;
        }
        mail.sendForOperator(identities.findById(person.get()).orElseThrow(), request);
        return true;
    }

    /** Opens the setup of a link, which is not used up by that; a refusal is audited, and so is a wrong code. */
    Optional<PlatformSetupRecord> open(String token, String recoveryCode, String clientIp) {
        return opened(find(token), clientIp).map(setup -> {
            boolean codeNeeded = !setup.link().isAskedForWith(PlatformCredentials.hashOf(recoveryCode));
            if (codeNeeded && recoveryCode != null) {
                refused(setup.link(), PlatformCredentials.CODE_UNKNOWN, clientIp);
            }
            return new PlatformSetupRecord(setup.identity().getId(), setup.identity().getEmail(),
                    credentials.userHandle(setup.identity().getId()), setup.first(), codeNeeded);
        });
    }

    /** Completes the setup of a link, or changes nothing. */
    PlatformSetupOutcome complete(PlatformSetupCompletion setup) {
        bootstrap.lock();
        Optional<SetupToken> link = find(setup.setupToken());
        if (link.filter(used -> used.getUsedAt() != null
                && credentials.areInForce(used.getIdentityId(), setup.passkeys(), setup.recoveryCodes())).isPresent()) {
            // Its answer was lost, so it came again.
            return PlatformSetupOutcome.COMPLETED;
        }
        Optional<Opened> opened = opened(link, setup.clientIp());
        if (opened.isEmpty()) {
            return PlatformSetupOutcome.INVALID_TOKEN;
        }
        if (!opened.get().link().isAskedForWith(PlatformCredentials.hashOf(setup.usedRecoveryCode()))) {
            refused(opened.get().link(), PlatformCredentials.CODE_UNKNOWN, setup.clientIp());
            return PlatformSetupOutcome.INVALID_TOKEN;
        }
        Identity identity = opened.get().identity();
        Long identityId = identity.getId();
        boolean first = opened.get().first();
        String reason = IdentityAuditFacts.setupReason(opened.get().link().getPurpose());
        if (!credentials.replaceAll(identityId, setup.passkeys(), setup.recoveryCodes(), reason, setup.clientIp())) {
            // No authenticator makes a passkey that is there already, so somebody may have made this one by hand.
            logRefusal(opened.get().link(), "passkey-registered", setup.clientIp());
            return PlatformSetupOutcome.PASSKEY_TAKEN;
        }
        if (first) {
            identity.setStatus(IdentityStatus.ACTIVE);
            identities.save(identity);
        }
        PlatformAdmin grant = opened.get().grant();
        grant.setMfaEnabled(true);
        administrators.save(grant);
        links.useUp(identityId, SetupTokenPurposes.PLATFORM, OffsetDateTime.now());
        auditFacts.record(PlatformAuditActions.SETUP_TOKEN_USED, identityId, "SETUP_TOKEN",
                String.valueOf(opened.get().link().getId()), reason, setup.clientIp());
        if (first) {
            auditFacts.record(PlatformAuditActions.IDENTITY_ACTIVATED, identityId, "IDENTITY",
                    String.valueOf(identityId), reason, setup.clientIp());
        }
        bootstrap.completeIfEligible(identityId, setup.clientIp());
        return PlatformSetupOutcome.COMPLETED;
    }

    private Optional<SetupToken> find(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        String hash = SecretHashing.sha256Base64Url(token);
        return links.findIdentityIdByTokenHash(hash)
                .flatMap(identities::findByIdForUpdate)
                .flatMap(identity -> links.findByTokenHashForUpdate(hash))
                .filter(link -> SetupTokenPurposes.PLATFORM.contains(link.getPurpose()));
    }

    private Optional<Opened> opened(Optional<SetupToken> found, String clientIp) {
        if (found.isEmpty()) {
            return refused(null, "link-unknown", clientIp);
        }
        SetupToken link = found.get();
        if (link.getUsedAt() != null) {
            return refused(link, "link-used", clientIp);
        }
        if (!link.isUsable(OffsetDateTime.now())) {
            return refused(link, "link-expired", clientIp);
        }
        Optional<Identity> identity = identities.findByIdForUpdate(link.getIdentityId())
                .filter(PlatformCredentials::maySetUp);
        if (identity.isEmpty()) {
            return refused(link, PlatformCredentials.IDENTITY_NOT_ACTIVE, clientIp);
        }
        Optional<PlatformAdmin> grant = administrators.findByIdentityIdForUpdate(link.getIdentityId())
                .filter(PlatformAdmin::isActive);
        if (grant.isEmpty()) {
            return refused(link, PlatformCredentials.GRANT_NOT_ACTIVE, clientIp);
        }
        return Optional.of(new Opened(link, identity.get(), grant.get()));
    }

    /** Whoever has the link is not signed in, so the record has no actor; it says whose link it was, if anybody's. */
    private Optional<Opened> refused(SetupToken link, String errorCode, String clientIp) {
        logRefusal(link, errorCode, clientIp);
        auditFacts.recordRefusal(PlatformAuditActions.SETUP_TOKEN_INVALID, "IDENTITY",
                link == null ? null : String.valueOf(link.getIdentityId()),
                link == null ? IdentityAuditFacts.REASON_PLATFORM_SETUP
                        : IdentityAuditFacts.setupReason(link.getPurpose()), errorCode, clientIp);
        return Optional.empty();
    }

    private static void logRefusal(SetupToken link, String errorCode, String clientIp) {
        log.warn("[PlatformIdentity] platform setup refused: identity={} link={} reason={} source={}",
                link == null ? null : link.getIdentityId(), link == null ? null : link.getId(), errorCode, clientIp);
    }
}
