/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.tenant.service;

import java.net.URI;
import java.net.URISyntaxException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import org.springframework.web.util.UriComponentsBuilder;

import io.brix.platform.tenant.internal.TenantAdministrationException;
import io.brix.platform.tenant.internal.TenantAdministrationException.Code;
import io.brix.platform.tenant.security.SecretHashing;
import io.runtime.sdk.capability.NotificationCapability;
import io.runtime.sdk.capability.NotificationRequest;

/**
 * The mail that brings an invitee the link, the first owner and every later member. The link is nowhere else: the
 * database keeps the hash of its token, and no answer, log or audit record has the token (multi-tenant §5.7 rule 4).
 */
final class InvitationMail {

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final Optional<NotificationCapability> notifications;
    private final String pageUrl;

    /**
     * @param notifications what sends the mail; without it no invitation is made
     * @param pageUrl the hosted page that the link opens, from the host's configuration
     */
    InvitationMail(Optional<NotificationCapability> notifications, String pageUrl) {
        this.notifications = notifications;
        this.pageUrl = pageUrl;
    }

    /** A token that nobody guesses, with the hash to store. */
    static Token newToken() {
        byte[] bytes = new byte[32];
        SECURE_RANDOM.nextBytes(bytes);
        String raw = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        return new Token(raw, SecretHashing.sha256Base64Url(raw));
    }

    /**
     * Sends the link before the invitation commits, so that an invitation which cannot be sent is not made.
     *
     * @param locale the language of the mail; {@code null} for the host's own
     * @param variables what the template takes besides {@code inviteUrl}
     */
    void send(Long tenantId, String inviteeEmail, String template, String locale, Token token,
            Map<String, String> variables) {
        NotificationCapability notification = notifications.orElseThrow(
            () -> new TenantAdministrationException(Code.NOTIFICATION_PROVIDER_MISSING));
        Map<String, String> all = new HashMap<>(variables);
        // The token rides in the fragment: browsers never send it to a server or in a Referer, and
        // the hosted invitation page reads it into memory only (frontend BRX-FE-ROUTE-004, FE-7).
        all.put("inviteUrl", UriComponentsBuilder.fromUriString(requirePageUrl())
            .fragment("token=" + token.raw())
            .build(true)
            .toUriString());
        notification.send(new NotificationRequest(tenantId, inviteeEmail, template, locale, all));
    }

    private String requirePageUrl() {
        if (pageUrl == null || pageUrl.isBlank()) {
            throw new TenantAdministrationException(Code.FIRST_OWNER_INVITE_BASE_URL_NOT_CONFIGURED);
        }
        String normalized = pageUrl.trim();
        try {
            URI uri = new URI(normalized);
            String scheme = uri.getScheme();
            if (scheme == null
                    || (!"https".equalsIgnoreCase(scheme) && !"http".equalsIgnoreCase(scheme))
                    || uri.getHost() == null
                    || containsTokenQuery(uri.getRawQuery())
                    || uri.getRawFragment() != null
                    || isPlatformConsolePath(uri.getPath())) {
                throw new TenantAdministrationException(Code.FIRST_OWNER_INVITE_BASE_URL_INVALID);
            }
            return normalized;
        } catch (URISyntaxException ex) {
            throw new TenantAdministrationException(Code.FIRST_OWNER_INVITE_BASE_URL_INVALID, ex);
        }
    }

    /**
     * The invitation opens the hosted invitation page of the identity protocol surface, never a
     * page under /platform/** (identity-auth BRX-IA-ONBOARD-002, multi-tenant 5.1 §11.3).
     */
    private static boolean isPlatformConsolePath(String path) {
        return path != null && (path.equals("/platform") || path.startsWith("/platform/"));
    }

    private static boolean containsTokenQuery(String rawQuery) {
        if (rawQuery == null || rawQuery.isBlank()) {
            return false;
        }
        for (String parameter : rawQuery.split("&")) {
            String name = parameter;
            int equals = parameter.indexOf('=');
            if (equals >= 0) {
                name = parameter.substring(0, equals);
            }
            if ("token".equalsIgnoreCase(name)) {
                return true;
            }
        }
        return false;
    }

    /**
     * The secret of one link.
     *
     * @param raw what the link has
     * @param hash what the database keeps
     */
    record Token(String raw, String hash) {

        /** Neither of them, for whoever prints it. */
        @Override
        public String toString() {
            return "Token[***]";
        }
    }
}
