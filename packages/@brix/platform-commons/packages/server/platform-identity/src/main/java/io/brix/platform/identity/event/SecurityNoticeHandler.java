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
package io.brix.platform.identity.event;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;

import io.brix.platform.audit.api.PlatformAuditActions;
import io.brix.platform.identity.entity.Identity;
import io.brix.platform.identity.repository.IdentityRepository;
import io.brix.platform.identity.repository.PlatformAdminRepository;
import io.brix.platform.identity.service.IdentityAuditFacts;
import io.brix.platform.identity.service.PlatformCredentials;
import io.runtime.sdk.capability.IdentityAccountCapability.PlatformSessionEnd;
import io.runtime.sdk.capability.NotificationCapability;
import io.runtime.sdk.capability.NotificationRequest;
import io.runtime.sdk.capability.NotificationTemplateKeys;
import io.runtime.sdk.plugin.EventHandler;
import io.runtime.sdk.plugin.EventInvocation;

/**
 * Tells platform administrators by mail what happened to their account: every login, a completed setup, every change on
 * the account page, and a session that was ended because it may have been stolen (identity-auth
 * {@code BRX-IA-ABUSE-002} and §12). And it tells all of them when another one has been added.
 *
 * <p>Bound for the manifest subscription {@code identity-security-notice}, which takes the owner's own audit facts
 * after their commit. So a mail server that is down keeps nobody from signing in: the delivery is tried again and then
 * parked, where it is counted and alerted. A mail that says where a request came from names the network, not the
 * address.</p>
 */
public final class SecurityNoticeHandler implements EventHandler<IdentityAuditFact> {

    private static final DateTimeFormatter TIME =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'").withZone(ZoneOffset.UTC);

    private final IdentityRepository identities;
    private final PlatformAdminRepository administrators;
    private final Supplier<NotificationCapability> notifications;

    /**
     * Creates the handler.
     *
     * @param identities the owner's identities, for the address of the mail
     * @param administrators the platform grants: who is told of a new administrator, and whose a revoked one was
     * @param notifications sends the mail; asked only when there is one to send
     */
    public SecurityNoticeHandler(IdentityRepository identities, PlatformAdminRepository administrators,
                                 Supplier<NotificationCapability> notifications) {
        this.identities = Objects.requireNonNull(identities, "identities must not be null");
        this.administrators = Objects.requireNonNull(administrators, "administrators must not be null");
        this.notifications = Objects.requireNonNull(notifications, "notifications must not be null");
    }

    /** A time as the mails to administrators name it. */
    public static String timeOf(Instant time) {
        return TIME.format(time);
    }

    @Override
    public CompletionStage<Void> handle(EventInvocation<IdentityAuditFact> invocation) {
        IdentityAuditFact fact = invocation.event().payload();
        if (fact.success()) {
            tell(fact, TIME.format(invocation.event().occurredAt()), Objects.requireNonNullElse(fact.sourceIp(), "-"),
                invocation.deliveryAttempt());
        }
        return CompletableFuture.completedFuture(null);
    }

    private void tell(IdentityAuditFact fact, String time, String source, int attempt) {
        Map<String, String> when = Map.of("time", time, "source", source);
        boolean onAccountPage = IdentityAuditFacts.REASON_PLATFORM_ACCOUNT.equals(fact.reasonCode());
        switch (fact.action()) {
            case PlatformAuditActions.SUPER_ADMIN_LOGIN_SUCCESS -> send(fact.actorIdentityId(),
                NotificationTemplateKeys.PLATFORM_ADMIN_NOTICE_SIGNED_IN, withPasskey(when, fact));
            case PlatformAuditActions.SUPER_ADMIN_LOGOUT -> {
                if (PlatformCredentials.codeOf(PlatformSessionEnd.REFRESH_TOKEN_REPLAYED).equals(fact.reasonCode())) {
                    send(Long.valueOf(fact.targetId()), NotificationTemplateKeys.PLATFORM_ADMIN_NOTICE_SESSION_ENDED,
                        Map.of("time", time));
                }
            }
            case PlatformAuditActions.RECOVERY_CODES_GENERATED -> send(Long.valueOf(fact.targetId()), onAccountPage
                ? NotificationTemplateKeys.PLATFORM_ADMIN_NOTICE_RECOVERY_CODES_REPLACED
                // A completed setup makes them together with the passkeys, so one mail tells of both.
                : NotificationTemplateKeys.PLATFORM_ADMIN_NOTICE_SETUP_COMPLETED, when);
            case PlatformAuditActions.PASSKEY_REGISTERED -> {
                if (onAccountPage) {
                    send(fact.actorIdentityId(), NotificationTemplateKeys.PLATFORM_ADMIN_NOTICE_PASSKEY_ADDED,
                        withPasskey(when, fact));
                }
            }
            case PlatformAuditActions.PASSKEY_REMOVED -> {
                if (onAccountPage) {
                    send(fact.actorIdentityId(), NotificationTemplateKeys.PLATFORM_ADMIN_NOTICE_PASSKEY_REMOVED,
                        withPasskey(when, fact));
                }
            }
            case PlatformAuditActions.SETUP_TOKEN_ISSUED -> {
                // Nobody has added the first administrator, and there is nobody else to tell.
                if (fact.actorIdentityId() != null
                        && IdentityAuditFacts.REASON_INITIAL_SETUP.equals(fact.reasonCode())) {
                    tellOfAnother(fact, time, attempt);
                }
            }
            case PlatformAuditActions.SUPER_ADMIN_REVOKED -> {
                // Without a person who did it, it is a first administrator who was replaced before they had set up: they
                // never were one, and the target is their account.
                if (fact.actorIdentityId() != null) {
                    administrators.findIdentityIdById(Long.valueOf(fact.targetId())).ifPresent(person -> send(person,
                        NotificationTemplateKeys.PLATFORM_ADMIN_NOTICE_REVOKED, Map.of("time", time)));
                }
            }
            default -> { }
        }
    }

    /**
     * Tells every administrator of a new one, and so whoever added them, too: their session may have been somebody
     * else's. The mail has to be believed, so it names both by their addresses and leaves out the new one's name, which
     * is whatever was typed.
     *
     * <p>The mails of a delivery go out one after the other until the server refuses one or the delivery's time is
     * over, and the next delivery starts anew (root {@code BRX-RS-ERROR-017}). So each starts with somebody else, from
     * the two ends in turn. While there are no more administrators than deliveries, mailboxes that the server never
     * takes keep the mail from nobody else, and with more of them a single one still does not. The others may get it
     * more than once. A replay is a first delivery: it needs all the mailboxes.</p>
     */
    private void tellOfAnother(IdentityAuditFact fact, String time, int attempt) {
        Long added = Long.valueOf(fact.targetId());
        Map<String, String> who = Map.of("time", time, "newAdministrator", addressOf(added), "addedBy",
            addressOf(fact.actorIdentityId()));
        List<Identity> told = new ArrayList<>(administrators.findSuperAdminsInForce());
        told.removeIf(administrator -> added.equals(administrator.getId()));
        if (attempt % 2 == 0) {
            Collections.reverse(told);
        }
        Collections.rotate(told, (1 - attempt) / 2);
        told.forEach(administrator ->
            send(administrator, NotificationTemplateKeys.PLATFORM_ADMIN_NOTICE_ADMINISTRATOR_ADDED, who));
    }

    private String addressOf(Long person) {
        return identities.findById(person).map(Identity::getEmail).orElse("-");
    }

    /** With the name that the administrator gave the passkey; a fact of version 1.0.0 does not have it. */
    private static Map<String, String> withPasskey(Map<String, String> when, IdentityAuditFact fact) {
        Map<String, String> variables = new HashMap<>(when);
        variables.put("passkey", Objects.requireNonNullElse(fact.targetName(), "-"));
        return variables;
    }

    private void send(Long administrator, String template, Map<String, String> variables) {
        identities.findById(administrator).ifPresent(identity -> send(identity, template, variables));
    }

    private void send(Identity administrator, String template, Map<String, String> variables) {
        notifications.get().send(new NotificationRequest(null, administrator.getEmail(), template, null, variables));
    }
}
