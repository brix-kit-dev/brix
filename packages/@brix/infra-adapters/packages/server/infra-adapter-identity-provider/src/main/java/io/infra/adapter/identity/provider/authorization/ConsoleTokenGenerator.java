package io.infra.adapter.identity.provider.authorization;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.OAuth2Token;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.core.oidc.endpoint.OidcParameterNames;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.token.OAuth2RefreshTokenGenerator;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenGenerator;

import io.infra.adapter.identity.provider.support.LoginSessionRevocations;
import io.runtime.sdk.capability.IdentityAccountCapability;
import io.runtime.sdk.capability.IdentityAccountCapability.IdentityRecord;
import io.runtime.sdk.capability.IdentityAccountCapability.PlatformAdminRecord;
import io.runtime.sdk.capability.JwtIssuerCapability;
import io.runtime.sdk.capability.JwtIssuerCapability.ActorTokenRequest;
import io.runtime.sdk.capability.JwtIssuerCapability.IssuedToken;
import io.runtime.sdk.capability.JwtIssuerCapability.OidcIdTokenRequest;
import io.runtime.sdk.capability.JwtIssuerCapability.PlatformAccessTokenRequest;
import io.runtime.sdk.capability.TenantAccessCapability;
import io.runtime.sdk.capability.TenantAccessCapability.TenantMembershipRecord;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Issues the tokens of the consoles ({@link ConsoleClient}) by delegating signing to the Layer 2A
 * {@link JwtIssuerCapability}, so the Dispatcher validates them like every other token.
 *
 * <p>Before every access or ID token the identity is read again through Layer 2A contracts, and what
 * the login is for: the selected membership, or the platform administrator's grant. A disabled
 * identity, a membership or a grant that is no longer active or a revoked login session ends the
 * authorization ({@code invalid_grant}); the temporary lock of another entry does not (root
 * {@code BRX-RS-SECURITY-014}). A platform login also ends with its passkey, and when it has lasted
 * as long as it may, counted from the use of the passkey (identity-auth §12). The log says which of
 * these it was.</p>
 *
 * <p>Access tokens carry {@code acr}, {@code amr}, {@code auth_time} and {@code sid} next to the
 * Actor claims of multi-tenant §8, without a permission list (multi-tenant T-30), or the platform
 * claims of super-admin §7. Refresh tokens are opaque random values.</p>
 *
 * @since 3.2.0
 */
public final class ConsoleTokenGenerator implements OAuth2TokenGenerator<OAuth2Token> {

    private static final Logger audit = LoggerFactory.getLogger("brix.identity.audit");
    static final OAuth2TokenType ID_TOKEN = new OAuth2TokenType(OidcParameterNames.ID_TOKEN);
    private static final String IDENTITY_ACTIVE = "ACTIVE";
    private static final String MEMBERSHIP_ACTIVE = "ACTIVE";

    private final JwtIssuerCapability issuer;
    private final IdentityAccountCapability identities;
    private final TenantAccessCapability tenants;
    private final LoginSessionRevocations revocations;
    private final String issuerUri;
    private final JsonMapper json;
    private final Duration longestPlatformLogin;
    private final Clock clock;
    private final OAuth2RefreshTokenGenerator refreshTokens = new OAuth2RefreshTokenGenerator();

    public ConsoleTokenGenerator(JwtIssuerCapability issuer, IdentityAccountCapability identities,
                                 TenantAccessCapability tenants, LoginSessionRevocations revocations,
                                 String issuerUri, JsonMapper json, Duration longestPlatformLogin, Clock clock) {
        this.issuer = Objects.requireNonNull(issuer, "issuer must not be null");
        this.identities = Objects.requireNonNull(identities, "identities must not be null");
        this.tenants = Objects.requireNonNull(tenants, "tenants must not be null");
        this.revocations = Objects.requireNonNull(revocations, "revocations must not be null");
        this.issuerUri = Objects.requireNonNull(issuerUri, "issuerUri must not be null");
        this.json = Objects.requireNonNull(json, "json must not be null");
        this.longestPlatformLogin =
                Objects.requireNonNull(longestPlatformLogin, "longestPlatformLogin must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    @Override
    public OAuth2Token generate(OAuth2TokenContext context) {
        OAuth2TokenType type = context.getTokenType();
        if (OAuth2TokenType.REFRESH_TOKEN.equals(type)) {
            return refreshTokens.generate(context);
        }
        boolean accessToken = OAuth2TokenType.ACCESS_TOKEN.equals(type);
        if (!accessToken && !ID_TOKEN.equals(type)) {
            return null;
        }
        HostedLoginAuthentication login = loginOf(context);
        if (revocations.isRevoked(login.getSid())) {
            throw refused(context, "login_ended", "The login session has ended");
        }
        boolean platform = HostedLoginAuthentication.CONTEXT_PLATFORM.equals(login.getContextKind());
        if (platform && !login.getAuthTime().plus(longestPlatformLogin).isAfter(clock.instant())) {
            throw refused(context, "login_too_old", "The login has lasted as long as it may");
        }
        IdentityRecord identity = activeIdentity(context, login);
        if (platform) {
            PlatformAdminRecord administrator = activeAdministrator(context, login);
            requirePasskey(context, login);
            return accessToken
                    ? bearer(context, issuer.issuePlatformAccessToken(new PlatformAccessTokenRequest(
                            identity.id(), identity.email(), identity.username(), administrator.adminRole(),
                            identity.tokenVersion()), login.authenticationContext()))
                    : idToken(context, login, identity, Map.of());
        }
        TenantMembershipRecord membership = activeMembership(context, login);
        return accessToken
                ? bearer(context, issuer.issueActorAccessToken(new ActorTokenRequest(
                        identity.id(), identity.email(), identity.username(),
                        membership.tenantId(), membership.memberId(), membership.memberType(),
                        List.of(membership.memberType()), identity.tokenVersion(),
                        membership.contextId(), membership.authzVersion()), login.authenticationContext()))
                : idToken(context, login, identity, Map.of(
                        "cid", membership.contextId(), "tid", String.valueOf(membership.tenantId())));
    }

    private static OAuth2AccessToken bearer(OAuth2TokenContext context, IssuedToken token) {
        return new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, token.value(),
                token.issuedAt(), token.expiresAt(), context.getAuthorizedScopes());
    }

    private Jwt idToken(OAuth2TokenContext context, HostedLoginAuthentication login, IdentityRecord identity,
                        Map<String, Object> tenantContext) {
        Map<String, Object> contextClaims = new LinkedHashMap<>(tenantContext);
        if (context.getAuthorizedScopes().contains("email") && identity.email() != null) {
            contextClaims.put("email", identity.email());
        }
        if (context.getAuthorizedScopes().contains("profile") && identity.username() != null) {
            contextClaims.put("preferred_username", identity.username());
        }
        contextClaims.put("ctx", login.getContextKind());
        return toJwt(issuer.issueOidcIdToken(new OidcIdTokenRequest(
                issuerUri, login.getName(), context.getRegisteredClient().getClientId(),
                nonceOf(context), login.authenticationContext(), contextClaims)));
    }

    /** The login behind the authorization; no client gets tokens for another client's kind of login. */
    private static HostedLoginAuthentication loginOf(OAuth2TokenContext context) {
        Authentication principal = context.getPrincipal();
        if (principal instanceof HostedLoginAuthentication login
                && ConsoleClient.of(context.getRegisteredClient().getClientId())
                        .filter(client -> client.takes(login)).isPresent()) {
            return login;
        }
        throw refused(context, "login_not_taken", "The authorization was not granted by a login for this client");
    }

    private IdentityRecord activeIdentity(OAuth2TokenContext context, HostedLoginAuthentication login) {
        return identities.findIdentityById(login.getIdentityId())
                .filter(identity -> IDENTITY_ACTIVE.equals(identity.status()))
                .orElseThrow(() -> refused(context, "identity_not_active", "The identity is no longer active"));
    }

    private PlatformAdminRecord activeAdministrator(OAuth2TokenContext context, HostedLoginAuthentication login) {
        return identities.findActivePlatformAdmin(login.getIdentityId())
                .orElseThrow(() -> refused(context, "grant_ended", "The identity no longer administers the platform"));
    }

    private void requirePasskey(OAuth2TokenContext context, HostedLoginAuthentication login) {
        if (identities.findPlatformPasskey(login.getPasskeyId())
                .filter(passkey -> login.getIdentityId().equals(passkey.identityId())).isEmpty()) {
            throw refused(context, "passkey_ended", "The passkey of the login is no longer registered");
        }
    }

    private TenantMembershipRecord activeMembership(OAuth2TokenContext context, HostedLoginAuthentication login) {
        return tenants.findMembershipByContext(login.getTenantId(), login.getContextId())
                .filter(membership -> MEMBERSHIP_ACTIVE.equals(membership.status()))
                .filter(membership -> login.getIdentityId().equals(membership.identityId()))
                .filter(membership -> login.getTenantId().equals(membership.tenantId()))
                .orElseThrow(() -> refused(context, "membership_ended",
                        "The selected tenant context is no longer active"));
    }

    private static String nonceOf(OAuth2TokenContext context) {
        if (!AuthorizationGrantType.AUTHORIZATION_CODE.equals(context.getAuthorizationGrantType())
                || context.getAuthorization() == null) {
            return null;
        }
        OAuth2AuthorizationRequest request =
                context.getAuthorization().getAttribute(OAuth2AuthorizationRequest.class.getName());
        Object nonce = request == null ? null : request.getAdditionalParameters().get(OidcParameterNames.NONCE);
        return nonce instanceof String value ? value : null;
    }

    /** The authorization server keeps ID tokens as {@link Jwt}s; read back exactly what was signed. */
    private Jwt toJwt(IssuedToken token) {
        String[] parts = token.value().split("\\.");
        Map<String, Object> headers = decode(parts[0]);
        Map<String, Object> claims = new LinkedHashMap<>(decode(parts[1]));
        claims.put("iat", token.issuedAt());
        claims.put("exp", token.expiresAt());
        return new Jwt(token.value(), token.issuedAt(), token.expiresAt(), headers, claims);
    }

    private Map<String, Object> decode(String part) {
        String value = new String(Base64.getUrlDecoder().decode(part), StandardCharsets.UTF_8);
        return json.readValue(value, new TypeReference<Map<String, Object>>() {});
    }

    private static OAuth2AuthenticationException refused(OAuth2TokenContext context, String reason,
                                                         String description) {
        audit.warn("event=identity.token.refused client={} identity={} reason={}",
                context.getRegisteredClient().getClientId(), context.getPrincipal().getName(), reason);
        return new OAuth2AuthenticationException(new OAuth2Error(OAuth2ErrorCodes.INVALID_GRANT, description, null));
    }
}
