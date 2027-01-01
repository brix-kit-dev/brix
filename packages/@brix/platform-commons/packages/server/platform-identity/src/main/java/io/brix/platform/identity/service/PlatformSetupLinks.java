/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.identity.service;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.util.UriComponentsBuilder;

import io.brix.platform.audit.api.PlatformAuditActions;
import io.brix.platform.identity.core.IdGenerator;
import io.brix.platform.identity.entity.Identity;
import io.brix.platform.identity.entity.SetupToken;
import io.brix.platform.identity.event.SecurityNoticeHandler;
import io.brix.platform.identity.repository.SetupTokenRepository;
import io.brix.platform.identity.security.SecretHashing;
import io.runtime.sdk.capability.IdentityAccountCapability.OperatorSetupRequest;
import io.runtime.sdk.capability.NotificationCapability;
import io.runtime.sdk.capability.NotificationRequest;
import io.runtime.sdk.capability.NotificationTemplateKeys;
import io.runtime.sdk.security.RequestMetadataMasking;

/**
 * Makes the setup links of platform administrators and mails them (identity-auth {@code BRX-IA-RECOVERY-001},
 * super-admin {@code BRX-SA-SETUP-001}). A link is in the mail to the registered mailbox and nowhere else; the database
 * has the hash of its token.
 *
 * <p>The mail goes out right before the caller's unit of work commits. So no link is sent that the platform audit does
 * not have, and when the mail server takes nothing, whatever led to the link has not happened either.</p>
 */
public class PlatformSetupLinks {

    /** The page of the identity protocol surface, under the issuer: encrypted, or on the machine of a developer. */
    private static final Pattern PAGE = Pattern.compile(
            "(https://[^/?#]+|http://([^/?#:]+\\.)?localhost(:\\d+)?)/auth/platform/setup");
    private static final String NO_PAGE = "no platform administrator can be sent a setup link: "
            + "brix.identity.platform-admin-setup.setup-base-url is not the issuer and /auth/platform/setup";
    private static final Logger log = LoggerFactory.getLogger(PlatformSetupLinks.class);
    private static final SecureRandom RANDOM = new SecureRandom();
    /** The person who asks with a recovery code waits for the mail. */
    private static final Duration FOR_A_RECOVERY_CODE = Duration.ofHours(1);
    /** Whom an operator or another administrator helps may read the mail later; Keycloak gives such links as long. */
    private static final Duration FROM_SOMEBODY_ELSE = Duration.ofHours(12);
    /** Whoever becomes an administrator does not know that the mail comes. */
    private static final Duration FOR_A_FIRST_SETUP = Duration.ofHours(24);

    private final SetupTokenRepository links;
    private final IdGenerator ids;
    private final Supplier<NotificationCapability> notifications;
    private final String page;
    private final IdentityAuditFacts auditFacts;

    /**
     * Creates the sender.
     *
     * @param links         keeps the links
     * @param ids           names them
     * @param notifications sends the mail; asked only when there is one to send
     * @param page          address of the hosted setup page; without a right one no link is made, and the log says so
     *                      at once, not only when somebody needs a link
     * @param auditFacts    records every link
     */
    public PlatformSetupLinks(SetupTokenRepository links, IdGenerator ids,
                              Supplier<NotificationCapability> notifications, String page,
                              IdentityAuditFacts auditFacts) {
        this.links = Objects.requireNonNull(links, "links must not be null");
        this.ids = Objects.requireNonNull(ids, "ids must not be null");
        this.notifications = Objects.requireNonNull(notifications, "notifications must not be null");
        // Hosts put it together from the issuer, and the identity provider takes one that ends with a slash.
        this.page = page == null ? "" : page.trim().replace("//auth/platform/setup", "/auth/platform/setup");
        this.auditFacts = Objects.requireNonNull(auditFacts, "auditFacts must not be null");
        if (!hasPage()) {
            log.warn("[PlatformIdentity] {}", NO_PAGE);
        }
    }

    /** Whether the host names the page that a link opens; without it no link can be made. */
    boolean hasPage() {
        return PAGE.matcher(page).matches();
    }

    /**
     * Sends whoever becomes an administrator the link to their setup (super-admin {@code BRX-SA-BOOT-005}, §15.4). The
     * record of it is what tells the other administrators ({@link SecurityNoticeHandler}).
     *
     * @param person  whose link it is, just created
     * @param addedBy the administrator who adds them, or {@code null} for the first one, whom the bootstrap creates
     */
    void sendForFirstSetup(Identity person, Long addedBy) {
        auditFacts.record(PlatformAuditActions.SETUP_TOKEN_ISSUED, addedBy, "IDENTITY", String.valueOf(person.getId()),
                addedBy == null ? IdentityAuditFacts.REASON_BOOTSTRAP
                        : IdentityAuditFacts.REASON_INITIAL_SETUP);
        send(person, SetupTokenPurposes.INITIAL_SETUP, null, FOR_A_FIRST_SETUP,
                NotificationTemplateKeys.PLATFORM_ADMIN_SETUP_INITIAL, Map.of());
    }

    /**
     * Sends an administrator the link that they asked for with a recovery code.
     *
     * @param person           whose link it is; the caller has locked the row, so of two links one is the last
     * @param recoveryCodeHash hash of the code, which the setup asks for again
     * @param clientIp         where they asked from; the mail and the audit have only the network
     */
    void sendForRecoveryCode(Identity person, String recoveryCodeHash, String clientIp) {
        auditFacts.record(PlatformAuditActions.SETUP_TOKEN_ISSUED, null, "IDENTITY", String.valueOf(person.getId()),
                IdentityAuditFacts.REASON_RECOVERY_CODE, clientIp);
        send(person, SetupTokenPurposes.RECOVERY_CODE, recoveryCodeHash, FOR_A_RECOVERY_CODE,
                NotificationTemplateKeys.PLATFORM_ADMIN_SETUP_RECOVERY,
                Map.of("source", Objects.requireNonNullElse(RequestMetadataMasking.maskAddress(clientIp), "-")));
    }

    /**
     * Sends an administrator the link that an operator asks for.
     *
     * @param person  whose link it is; the caller has locked the row, so of two links one is the last
     * @param request what the operator asks for
     */
    void sendForOperator(Identity person, OperatorSetupRequest request) {
        auditFacts.recordForOperator(PlatformAuditActions.SETUP_TOKEN_ISSUED, "IDENTITY",
                String.valueOf(person.getId()), IdentityAuditFacts.setupReason(SetupTokenPurposes.OPERATOR_RESET),
                null, request);
        send(person, SetupTokenPurposes.OPERATOR_RESET, null, FROM_SOMEBODY_ELSE,
                NotificationTemplateKeys.PLATFORM_ADMIN_SETUP_OPERATOR, Map.of("operator", request.operator()));
    }

    /**
     * Sends an administrator the link that another administrator asks for, who has just taken what they signed in with.
     *
     * @param person whose link it is; the caller has locked the row, so of two links one is the last
     * @param actor  the administrator who asks; the mail names them
     */
    void sendForAdministrator(Identity person, Identity actor) {
        auditFacts.record(PlatformAuditActions.SETUP_TOKEN_ISSUED, actor.getId(), "IDENTITY",
                String.valueOf(person.getId()), IdentityAuditFacts.setupReason(SetupTokenPurposes.ADMINISTRATOR_RESET));
        send(person, SetupTokenPurposes.ADMINISTRATOR_RESET, null, FROM_SOMEBODY_ELSE,
                NotificationTemplateKeys.PLATFORM_ADMIN_SETUP_ADMINISTRATOR,
                Map.of("administrator", inAMail(actor.getUsername())));
    }

    /** Somebody's name as a mail takes it: any text may be one, and a mail takes no control characters. */
    private static String inAMail(String name) {
        String shown = name.replaceAll("\\p{Cc}+", " ").strip();
        return shown.isEmpty() ? "-" : shown;
    }

    /**
     * Makes every link useless that a person was sent and has not used.
     *
     * @param identityId whose links; the caller has locked the row, so no link is on its way meanwhile
     */
    void withdraw(long identityId) {
        links.useUp(identityId, SetupTokenPurposes.PLATFORM, OffsetDateTime.now());
    }

    /** Makes a link, which takes the place of all that the person was sent before, and mails it. */
    private void send(Identity person, String purpose, String recoveryCodeHash, Duration lifetime, String template,
                      Map<String, String> askedBy) {
        if (!hasPage()) {
            throw new IllegalStateException(NO_PAGE);
        }
        OffsetDateTime now = OffsetDateTime.now();
        links.useUp(person.getId(), SetupTokenPurposes.PLATFORM, now);
        byte[] random = new byte[32];
        RANDOM.nextBytes(random);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        SetupToken link = new SetupToken();
        link.setId(ids.nextId());
        link.setIdentityId(person.getId());
        link.setPurpose(purpose);
        link.setTokenHash(SecretHashing.sha256Base64Url(token));
        link.setRecoveryCodeHash(recoveryCodeHash);
        link.setExpiresAt(now.plus(lifetime));
        links.save(link);
        Map<String, String> told = new HashMap<>(askedBy);
        // In the fragment: a browser sends that to no server and names it in no referrer (BRX-IA-ONBOARD-003).
        told.put("setupUrl", UriComponentsBuilder.fromUriString(page).fragment("token=" + token).build(true)
                .toUriString());
        told.put("hours", String.valueOf(lifetime.toHours()));
        told.put("time", SecurityNoticeHandler.timeOf(now.toInstant()));
        notifications.get().send(new NotificationRequest(null, person.getEmail(), template, null, told));
    }
}
