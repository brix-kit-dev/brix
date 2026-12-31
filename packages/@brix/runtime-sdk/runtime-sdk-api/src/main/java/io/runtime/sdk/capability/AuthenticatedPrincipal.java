/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.sdk.capability;

import java.security.Principal;
import java.time.Instant;
import java.util.Set;

/**
 * Authenticated principal details exposed by the Runtime Auth capability.
 *
 * <p>The interface carries stable, implementation-neutral authentication
 * attributes. Runtime endpoint adapters may use it to build trusted invocation
 * context without exposing bearer tokens, JWT claims, servlet security objects,
 * or platform-auth implementation classes to plugin handlers.</p>
 *
 * @author Runtime SDK Team
 * @since 3.0.10
 */
public interface AuthenticatedPrincipal extends Principal {

    /**
     * Returns the caller's user ID.
     *
     * @return user ID
     */
    String getUserId();

    /**
     * Returns the verified tenant of a tenant token. It is the tenant's number, such as {@code "42"}: the runtime holds
     * a call to its tenant by it, and refuses a caller of a tenant that has none.
     *
     * @return tenant ID, or {@code null} for a caller outside a tenant
     */
    String getTenantId();

    /**
     * Returns the identity email verified by the authentication provider.
     *
     * @return authenticated identity email, or {@code null} when not available
     */
    String getEmail();

    /**
     * Returns the authenticated token role such as {@code actor},
     * {@code subject}, {@code platform-admin}, or {@code bootstrap}.
     *
     * @return token role value; {@code null} when the token names none, as an identity token does (convergence list
     *         point 45m-1)
     */
    String getTokenRole();

    /**
     * Returns the authenticated token type such as {@code access}.
     *
     * @return token type value, or {@code null} when not available
     */
    String getTokenType();

    /**
     * Returns restricted actions allowed by the authenticated token.
     *
     * @return allowed actions; empty when no restricted action is present
     */
    default Set<String> getAllowedActions() {
        return Set.of();
    }

    /**
     * Returns the authenticated token scope such as {@code PLATFORM},
     * {@code actor}, or {@code subject}.
     *
     * @return token scope value, or {@code null} when not available
     * @since 3.2.0
     */
    default String getTokenScope() {
        return null;
    }

    /**
     * Returns the concrete permission IDs granted by the authenticated token.
     *
     * <p>Runtime endpoint dispatchers authorize declared endpoint permissions
     * against this set. Implementations that cannot provide it keep the empty
     * default, which denies every permission-protected endpoint.</p>
     *
     * @return granted permission IDs; empty when none are granted
     * @since 3.2.0
     */
    default Set<String> getPermissions() {
        return Set.of();
    }

    /**
     * Returns the verified tenant role type of a tenant token: the member type
     * ({@code OWNER}, {@code ADMIN}, {@code MEMBER}) of an actor token or the
     * principal type ({@code CUSTOMER}, {@code GUEST}) of a subject token.
     *
     * <p>Runtime endpoint dispatchers expand it through the Runtime grant table
     * into the effective permissions of tenant callers; permission lists
     * carried by tenant tokens are never trusted.</p>
     *
     * @return tenant role type, or {@code null} for non-tenant tokens
     * @since 3.2.0
     */
    default String getTenantRoleType() {
        return null;
    }

    /**
     * Returns the verified member id of an actor token or principal id of a
     * subject token.
     *
     * @return tenant member or principal id, or {@code null} for non-tenant tokens
     * @since 3.2.0
     */
    default String getTenantRefId() {
        return null;
    }

    /**
     * Returns how strongly the caller was authenticated: the token's {@code acr}, such as
     * {@link JwtIssuerCapability.AuthenticationContext#PHISHING_RESISTANT}.
     *
     * @return the authentication context class, or {@code null} when the token names none
     * @since 3.4.0
     */
    default String getAcr() {
        return null;
    }

    /**
     * Returns when the caller proved who they are: the token's {@code auth_time}. A renewed session keeps it.
     *
     * <p>Runtime endpoint dispatchers compare it with the age an endpoint allows (root BRX-RS-SECURITY-015).
     * Implementations that cannot provide it keep the default, for which such an endpoint asks everybody to confirm who
     * they are.</p>
     *
     * @return the time of the authentication, or {@code null} when the token names none
     * @since 3.4.0
     */
    default Instant getAuthTime() {
        return null;
    }
}
