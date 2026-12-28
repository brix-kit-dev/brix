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
import io.runtime.sdk.capability.NotificationCapability;
import io.runtime.sdk.capability.NotificationRequest;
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
        this.page = page == null ? "" : page.trim();
        this.auditFacts = Objects.requireNonNull(auditFacts, "auditFacts must not be null");
        if (!PAGE.matcher(this.page).matches()) {
            log.warn("[PlatformIdentity] {}", NO_PAGE);
        }
    }

    /**
     * Sends an administrator a link, which takes the place of all that they were sent before.
     *
     * @param person           whose link it is; the caller has locked the row, so of two links one is the last
     * @param purpose          one of {@link SetupTokenPurposes#PLATFORM}
     * @param recoveryCodeHash hash of the recovery code that the setup has to ask for, or {@code null}
     * @param lifetime         how long the link works, in whole hours
     * @param template         the mail's template
     * @param clientIp         where the link was asked for from; the mail and the audit have only the network
     */
    void send(Identity person, String purpose, String recoveryCodeHash, Duration lifetime, String template,
              String clientIp) {
        if (!PAGE.matcher(page).matches()) {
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
        auditFacts.record(PlatformAuditActions.SETUP_TOKEN_ISSUED, null, "IDENTITY", String.valueOf(person.getId()),
                IdentityAuditFacts.setupReason(purpose), clientIp);
        notifications.get().send(new NotificationRequest(null, person.getEmail(), template, null, Map.of(
                // In the fragment: a browser sends that to no server and names it in no referrer (BRX-IA-ONBOARD-003).
                "setupUrl", UriComponentsBuilder.fromUriString(page).fragment("token=" + token).build(true)
                        .toUriString(),
                "hours", String.valueOf(lifetime.toHours()),
                "time", SecurityNoticeHandler.timeOf(now.toInstant()),
                "source", Objects.requireNonNullElse(RequestMetadataMasking.maskAddress(clientIp), "-"))));
    }
}
