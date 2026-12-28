/*
 * Copyright 2026 Runtime SDK Authors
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
package io.runtime.sdk.capability;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import io.runtime.sdk.annotation.Since;

/**
 * Signs the platform's tokens (multi-tenant §8, super-admin §7).
 *
 * <p>The identity protocol surface, the platform console's own login and the bootstrap use it.
 * {@code platform-auth} provides it with RS256. This contract says what a token names; the
 * algorithm, the key and where the key comes from are the implementation's. Each kind of token is
 * issued in one way:</p>
 * <ul>
 *   <li>an Actor's access token, a platform administrator's and the client's ID token, all with the
 *       authentication event;</li>
 *   <li>the identity token, which says who somebody is and names no tenant;</li>
 *   <li>the access token of the platform console's own login and the challenge between its two
 *       steps, neither with a tenant;</li>
 *   <li>the bootstrap setup session.</li>
 * </ul>
 *
 * <p>Nothing issues a Subject's access token yet, for there is no login for subjects. The host
 * verifies one all the same: its audience, its context and its authorization version (multi-tenant
 * §8.1, §8.2).</p>
 *
 * <p>A request names everything its token is checked by, or it cannot be made.</p>
 *
 * <p>An implementation keeps its private key safe; a production host does not load it from the
 * class path.</p>
 *
 * @author Brix Platform Team
 * @since 3.2.0
 * @see AuthFlowCapability
 */
@Since("3.2.0")
public interface JwtIssuerCapability {

    /** Audience of an Actor's access token. */
    String AUDIENCE_ACTOR = "brix-actor";
    /** Audience of a Subject's access token. */
    String AUDIENCE_SUBJECT = "brix-subject";
    /** Audience of an identity token. */
    String AUDIENCE_IDENTITY = "brix-identity";

    // ========== Identity protocol surface (identity-auth) ==========

    /**
     * Upper bound for access tokens issued through the identity protocol surface
     * (identity-auth {@code BRX-IA-SESSION-001}: at most 15 minutes).
     *
     * @since 3.2.0
     */
    long MAX_SESSION_ACCESS_TOKEN_SECONDS = 900;

    /**
     * Signs an Actor's access token.
     *
     * <p>The token carries the Actor claims of multi-tenant §8 but {@code tcode} and {@code uid},
     * which nothing reads, and the authentication event: {@code acr}, {@code amr},
     * {@code auth_time} and {@code sid} (identity-auth {@code BRX-IA-SESSION-003}). It carries no
     * permission list (multi-tenant T-30). The lifetime is the configured access-token lifetime
     * capped at {@link #MAX_SESSION_ACCESS_TOKEN_SECONDS}.</p>
     *
     * @param request        the member the token is for
     * @param authentication how and when the identity authenticated
     * @return the signed token and its validity window
     * @since 3.2.0
     */
    IssuedToken issueActorAccessToken(ActorTokenRequest request, AuthenticationContext authentication);

    /**
     * Signs the access token of a platform administrator who signed in at the hosted login
     * (super-admin §7).
     *
     * <p>The token names no tenant, member or principal (super-admin {@code BRX-SA-AUTH-001}). It
     * carries the authentication event as an Actor's token does, and the permissions that the
     * platform's catalog gives the role: none for a role that is not in it. Its lifetime follows
     * {@link #issueActorAccessToken(ActorTokenRequest, AuthenticationContext)}.</p>
     *
     * @param request        the administrator the token is for
     * @param authentication how and when the administrator authenticated
     * @return the signed token and its validity window
     * @throws IllegalArgumentException      when the administrator did not authenticate with
     *                                       {@link AuthenticationContext#PHISHING_RESISTANT} (root
     *                                       S-19, super-admin {@code BRX-SA-AUTH-003})
     * @throws UnsupportedOperationException when this issuer does not sign such a token
     * @since 3.4.0
     */
    default IssuedToken issuePlatformAccessToken(PlatformAccessTokenRequest request,
                                                 AuthenticationContext authentication) {
        throw new UnsupportedOperationException("This issuer signs no access token for a platform login");
    }

    /**
     * Signs an OpenID Connect ID token for a client of the identity protocol surface.
     *
     * <p>The token carries {@code iss}, {@code sub}, {@code aud}, {@code azp}, {@code iat},
     * {@code exp}, the optional {@code nonce}, the authentication event ({@code acr},
     * {@code amr}, {@code auth_time}, {@code sid}) and the request's additional claims. Its
     * lifetime follows {@link #issueActorAccessToken(ActorTokenRequest, AuthenticationContext)}.
     * ID tokens are for the client (the BFF) only and are never access tokens.</p>
     *
     * @param request ID token request
     * @return the signed token and its validity window
     * @since 3.2.0
     */
    IssuedToken issueOidcIdToken(OidcIdTokenRequest request);

    /**
     * Returns the public signing keys as a JWK Set document (RFC 7517), for example
     * {@code {"keys":[{"kty":"RSA","kid":"...","use":"sig","alg":"RS256","n":"...","e":"AQAB"}]}}.
     * Every token signed by this issuer names its key in the {@code kid} header. The
     * document MUST NOT contain private key material.
     *
     * @return the JWK Set document
     * @since 3.2.0
     */
    Map<String, Object> publicJwkSet();

    /**
     * Signs an identity token: who the identity is, without a tenant, valid for
     * {@link #getIdentityTokenExpirationSeconds()} seconds.
     *
     * <p>It is used inside the authentication service only and never reaches a browser application
     * (identity-auth {@code BRX-IA-SESSION-003}). With it the hosted login proves to the tenant
     * owner who accepts a FIRST_OWNER invitation.</p>
     *
     * @param request the identity the token is for
     * @return signed JWT string
     */
    String issueIdentityToken(IdentityTokenRequest request);

    // ========== Platform console and bootstrap (super-admin) ==========

    /**
     * Signs the access token of a platform administrator who got through both steps of the platform
     * console's login. It names no tenant, member or principal (super-admin
     * {@code BRX-SA-AUTH-001}).
     *
     * @param request the administrator the token is for
     * @return signed JWT string
     * @since 3.2.0
     */
    String issuePlatformAdminToken(PlatformAdminTokenRequest request);

    /**
     * Signs a short-lived MFA challenge token for platform-admin login.
     *
     * <p>The token proves that password verification succeeded but must not be accepted as a
     * PLATFORM access token. It is valid only for the dedicated platform TOTP verification
     * endpoint.</p>
     *
     * @param request MFA challenge token request
     * @return signed JWT string
     * @since 3.2.0
     */
    String issuePlatformMfaChallengeToken(PlatformMfaChallengeTokenRequest request);

    /**
     * Signs a short-lived Bootstrap Setup token.
     *
     * <p>This token is not a PLATFORM login token. It is valid only for the dedicated bootstrap
     * setup endpoints and must carry the restricted bootstrap permission set.</p>
     *
     * @param request bootstrap setup token request
     * @return signed JWT string
     * @since 3.2.0
     */
    String issueBootstrapSetupToken(BootstrapSetupTokenRequest request);

    // ========== Lifetimes ==========

    /**
     * Returns the configured lifetime of an access token. It holds as it is for
     * {@link #issuePlatformAdminToken(PlatformAdminTokenRequest)}; every login at the hosted login has
     * {@link #MAX_SESSION_ACCESS_TOKEN_SECONDS} at most.
     *
     * @return lifetime in seconds
     */
    long getAccessTokenExpirationSeconds();

    /**
     * Returns how long an identity token and an MFA challenge are valid.
     *
     * @return lifetime in seconds
     */
    long getIdentityTokenExpirationSeconds();

    // ========== Requests and results ==========

    /**
     * How and when an identity authenticated (identity-auth §7, §8).
     *
     * <p>A login that is {@link #PHISHING_RESISTANT} names the key that makes it so in {@code amr}
     * (root S-19; RFC 8176): {@code hwk} for one that stays in its device, {@code swk} for one that
     * software keeps, such as a password manager that has it on all of a person's devices.</p>
     *
     * @param acr      authentication level, for example {@code brix:aal2}
     * @param amr      authentication methods used, for example {@code [pwd, otp]}
     * @param authTime when the identity authenticated
     * @param sid      login session ID of the identity protocol surface
     * @since 3.2.0
     */
    record AuthenticationContext(String acr, List<String> amr, Instant authTime, String sid) {

        /** The level of a passkey or a hardware security key (identity-auth {@code BRX-IA-MFA-001}). */
        public static final String PHISHING_RESISTANT = "brix:aal2-phr";
        private static final Set<String> KEYS = Set.of("hwk", "swk");

        public AuthenticationContext {
            acr = requireText(acr, "acr");
            Objects.requireNonNull(amr, "amr must not be null");
            amr = List.copyOf(amr);
            if (amr.isEmpty()) {
                throw new IllegalArgumentException("amr must not be empty");
            }
            if (PHISHING_RESISTANT.equals(acr) && amr.stream().noneMatch(KEYS::contains)) {
                throw new IllegalArgumentException("A login that is " + acr + " names its key in amr, hwk or swk: "
                        + amr);
            }
            Objects.requireNonNull(authTime, "authTime must not be null");
            sid = requireText(sid, "sid");
        }
    }

    /**
     * OpenID Connect ID token request.
     *
     * @param issuer           issuer identifier of the identity protocol surface (an https or
     *                         http URL)
     * @param subject          identity ID
     * @param audience         client ID; also written to {@code azp}
     * @param nonce            the authorization request's nonce, or {@code null} when the token
     *                         is issued on refresh
     * @param authentication   the authentication event
     * @param additionalClaims client-facing claims such as the selected context; they MUST NOT
     *                         replace registered or authentication claims
     * @since 3.2.0
     */
    record OidcIdTokenRequest(
            String issuer,
            String subject,
            String audience,
            String nonce,
            AuthenticationContext authentication,
            Map<String, Object> additionalClaims
    ) {
        /** Claims the issuer owns; additional claims cannot replace them. */
        public static final Set<String> RESERVED_CLAIMS = Set.of(
                "iss", "sub", "aud", "azp", "exp", "iat", "nbf", "jti", "nonce",
                "acr", "amr", "auth_time", "sid", "typ");

        public OidcIdTokenRequest {
            issuer = requireText(issuer, "issuer");
            subject = requireText(subject, "subject");
            audience = requireText(audience, "audience");
            Objects.requireNonNull(authentication, "authentication must not be null");
            additionalClaims = additionalClaims == null ? Map.of() : Map.copyOf(additionalClaims);
            for (String claim : additionalClaims.keySet()) {
                if (RESERVED_CLAIMS.contains(claim)) {
                    throw new IllegalArgumentException("additional claim '" + claim + "' is reserved");
                }
            }
        }
    }

    /**
     * A signed token and its validity window.
     *
     * @param value     the compact JWS
     * @param issuedAt  {@code iat}
     * @param expiresAt {@code exp}
     * @since 3.2.0
     */
    record IssuedToken(String value, Instant issuedAt, Instant expiresAt) {
        public IssuedToken {
            value = requireText(value, "value");
            Objects.requireNonNull(issuedAt, "issuedAt must not be null");
            Objects.requireNonNull(expiresAt, "expiresAt must not be null");
        }

        @Override
        public String toString() {
            return "IssuedToken{issuedAt=" + issuedAt + ", expiresAt=" + expiresAt + "}";
        }
    }

    private static String requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value;
    }

    /**
     * The member an Actor's access token is for.
     *
     * @param identityId   identity ({@code sys_identity.id}), the token's {@code sub}
     * @param email        the identity's email, or {@code null}
     * @param username     the identity's display name, or {@code null}
     * @param tenantId     tenant, the token's {@code tid}
     * @param memberId     member ({@code sys_tenant_member.id}), the token's {@code mid}
     * @param memberType   OWNER, ADMIN or MEMBER, the token's {@code mtype}
     * @param roles        the token's {@code roles}, which multi-tenant §8 keeps for later custom
     *                     roles: no authorization reads it
     * @param tokenVersion the identity's token version, the token's {@code tv}: a new password ends
     *                     the tokens issued before it
     * @param contextId    stable context, the token's {@code cid}: the tenant owner finds the member
     *                     by it
     * @param authzVersion the member's authorization version, the token's {@code mver}
     */
    record ActorTokenRequest(
            Long identityId,
            String email,
            String username,
            Long tenantId,
            Long memberId,
            String memberType,
            List<String> roles,
            long tokenVersion,
            String contextId,
            long authzVersion
    ) {
        public ActorTokenRequest {
            Objects.requireNonNull(identityId, "identityId must not be null");
            Objects.requireNonNull(tenantId, "tenantId must not be null");
            Objects.requireNonNull(memberId, "memberId must not be null");
            memberType = requireText(memberType, "memberType");
            roles = List.copyOf(Objects.requireNonNull(roles, "roles must not be null"));
            contextId = requireText(contextId, "contextId");
        }
    }

    /**
     * The platform administrator an access token of the hosted login is for.
     *
     * @param identityId   the administrator's identity ({@code sys_identity.id}), the token's
     *                     {@code sub}
     * @param email        the identity's email, or {@code null}
     * @param username     the identity's display name, or {@code null}
     * @param platformRole platform role (PLATFORM_SUPER_ADMIN), the token's {@code platform_role}
     * @param tokenVersion the identity's token version, the token's {@code tv}
     * @since 3.4.0
     */
    record PlatformAccessTokenRequest(
            Long identityId,
            String email,
            String username,
            String platformRole,
            long tokenVersion
    ) {
        public PlatformAccessTokenRequest {
            Objects.requireNonNull(identityId, "identityId must not be null");
            platformRole = requireText(platformRole, "platformRole");
        }
    }

    /**
     * The identity an identity token is for.
     *
     * @param identityId   identity ({@code sys_identity.id}), the token's {@code sub}
     * @param email        the identity's email, or {@code null}
     * @param username     the identity's display name, or {@code null}
     * @param tokenVersion the identity's own token version, the token's {@code tv}: a new password
     *                     ends the tokens issued before it
     */
    record IdentityTokenRequest(
            Long identityId,
            String email,
            String username,
            long tokenVersion
    ) {
        public IdentityTokenRequest {
            Objects.requireNonNull(identityId, "identityId must not be null");
        }
    }

    /**
     * The platform administrator an access token is for.
     *
     * @param adminId      platform administrator ({@code sys_platform_admin.id})
     * @param identityId   the administrator's identity ({@code sys_identity.id}), the token's
     *                     {@code sub}: the host checks the token version by it
     * @param email        the identity's email, or {@code null}
     * @param username     the identity's display name, or {@code null}
     * @param adminRole    platform role (PLATFORM_SUPER_ADMIN)
     * @param permissions  permission IDs, possibly none
     * @param tokenVersion the identity's token version, the token's {@code tv}
     */
    record PlatformAdminTokenRequest(
            Long adminId,
            Long identityId,
            String email,
            String username,
            String adminRole,
            List<String> permissions,
            long tokenVersion
    ) {
        public PlatformAdminTokenRequest {
            Objects.requireNonNull(adminId, "adminId must not be null");
            Objects.requireNonNull(identityId, "identityId must not be null");
            adminRole = requireText(adminRole, "adminRole");
            permissions = List.copyOf(Objects.requireNonNull(permissions, "permissions must not be null"));
        }
    }

    /**
     * Platform-admin MFA challenge token signing request.
     *
     * @param adminId      platform-admin ID
     * @param identityId   the administrator's identity ID
     * @param email        identity email, or {@code null}
     * @param username     identity display name, or {@code null}
     * @param adminRole    platform role code
     * @param tokenVersion current token version
     */
    record PlatformMfaChallengeTokenRequest(
            Long adminId,
            Long identityId,
            String email,
            String username,
            String adminRole,
            long tokenVersion
    ) {
        public PlatformMfaChallengeTokenRequest {
            Objects.requireNonNull(adminId, "adminId must not be null");
            Objects.requireNonNull(identityId, "identityId must not be null");
            adminRole = requireText(adminRole, "adminRole");
        }
    }

    /**
     * Bootstrap Setup token signing request. No administrator and no identity stand behind a
     * bootstrap session (super-admin {@code BRX-SA-BOOT-003}): its {@code jti} names it, and both IDs
     * are 0.
     *
     * @param bootstrapAdminId 0, written to {@code admin_id}
     * @param identityId       0, written to {@code sub}
     * @param email            bootstrap identity email
     * @param username         bootstrap display name
     * @param permissions      restricted bootstrap permissions
     * @param tokenVersion     written to {@code tv}, which the host does not check for this token
     * @param expiresInSeconds token TTL in seconds
     * @param jti              one-time bootstrap session identifier
     */
    record BootstrapSetupTokenRequest(
            Long bootstrapAdminId,
            Long identityId,
            String email,
            String username,
            List<String> permissions,
            long tokenVersion,
            long expiresInSeconds,
            String jti
    ) {
        public BootstrapSetupTokenRequest {
            Objects.requireNonNull(bootstrapAdminId, "bootstrapAdminId must not be null");
            Objects.requireNonNull(identityId, "identityId must not be null");
            permissions = List.copyOf(Objects.requireNonNull(permissions, "permissions must not be null"));
            jti = requireText(jti, "jti");
        }
    }
}
