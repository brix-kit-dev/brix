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
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;

import io.brix.platform.audit.api.PlatformAuditActions;
import io.brix.platform.identity.entity.PlatformPasskey;
import io.brix.platform.identity.repository.IdentityRepository;
import io.brix.platform.identity.repository.PlatformPasskeyRepository;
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
 * {@code BRX-IA-ABUSE-002} and §12).
 *
 * <p>Bound for the manifest subscription {@code identity-security-notice}, which takes the owner's own audit facts
 * after their commit. So a mail server that is down keeps nobody from signing in: the delivery is tried again and then
 * parked, where it is counted and alerted. The mail names the network the request came from, not the address.</p>
 */
public final class SecurityNoticeHandler implements EventHandler<IdentityAuditFact> {

    private static final DateTimeFormatter TIME =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'").withZone(ZoneOffset.UTC);

    private final IdentityRepository identities;
    private final PlatformPasskeyRepository passkeys;
    private final Supplier<NotificationCapability> notifications;

    /**
     * Creates the handler.
     *
     * @param identities the owner's identities, for the address of the mail
     * @param passkeys the owner's passkeys, for the name that the administrator gave the one that was used
     * @param notifications sends the mail; asked only when there is one to send
     */
    public SecurityNoticeHandler(IdentityRepository identities, PlatformPasskeyRepository passkeys,
                                 Supplier<NotificationCapability> notifications) {
        this.identities = Objects.requireNonNull(identities, "identities must not be null");
        this.passkeys = Objects.requireNonNull(passkeys, "passkeys must not be null");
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
            tell(fact, TIME.format(invocation.event().occurredAt()), Objects.requireNonNullElse(fact.sourceIp(), "-"));
        }
        return CompletableFuture.completedFuture(null);
    }

    private void tell(IdentityAuditFact fact, String time, String source) {
        Map<String, String> when = Map.of("time", time, "source", source);
        boolean onAccountPage = IdentityAuditFacts.REASON_PLATFORM_ACCOUNT.equals(fact.reasonCode());
        switch (fact.action()) {
            case PlatformAuditActions.SUPER_ADMIN_LOGIN_SUCCESS -> send(fact.actorIdentityId(),
                NotificationTemplateKeys.PLATFORM_ADMIN_NOTICE_SIGNED_IN, withPasskey(when, fact.targetId()));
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
                        withPasskey(when, fact.targetId()));
                }
            }
            case PlatformAuditActions.PASSKEY_REMOVED -> {
                if (onAccountPage) {
                    send(fact.actorIdentityId(), NotificationTemplateKeys.PLATFORM_ADMIN_NOTICE_PASSKEY_REMOVED, when);
                }
            }
            default -> { }
        }
    }

    private Map<String, String> withPasskey(Map<String, String> when, String passkey) {
        Map<String, String> variables = new HashMap<>(when);
        variables.put("passkey", passkeys.findById(Long.valueOf(passkey)).map(PlatformPasskey::getLabel).orElse("-"));
        return variables;
    }

    private void send(Long administrator, String template, Map<String, String> variables) {
        identities.findById(administrator).ifPresent(identity -> notifications.get()
            .send(new NotificationRequest(null, identity.getEmail(), template, null, variables)));
    }
}
