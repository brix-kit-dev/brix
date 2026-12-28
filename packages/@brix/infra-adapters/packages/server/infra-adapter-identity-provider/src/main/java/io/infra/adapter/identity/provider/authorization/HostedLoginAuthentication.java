package io.infra.adapter.identity.provider.authorization;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

import org.springframework.security.authentication.AbstractAuthenticationToken;

import io.runtime.sdk.capability.JwtIssuerCapability.AuthenticationContext;

/**
 * The result of a completed hosted login: who authenticated, how and when, and what the login is
 * for: the Actor context selected after authentication, or the platform, which has no tenant
 * (identity-auth {@code BRX-IA-FLOW-002}).
 *
 * <p>It lives in the login session of the identity protocol surface, a platform administrator's only
 * until the authorization request that follows ({@link PlatformLogin}). When an authorization
 * code is issued, it is stored with the authorization, so the code is bound to the selected
 * context ({@code BRX-IA-FLOW-003}). It carries no credentials and no authorities: tenant
 * permissions come from the Runtime grant table on every request.</p>
 *
 * @since 3.2.0
 */
public final class HostedLoginAuthentication extends AbstractAuthenticationToken {

    private static final long serialVersionUID = 1L;

    /** Context kind of Actor (B-side staff) logins. */
    public static final String CONTEXT_ACTOR = "actor";
    /** Context kind of platform administrators' logins. */
    public static final String CONTEXT_PLATFORM = "platform";

    private final Long identityId;
    private final String username;
    private final String email;
    private final String acr;
    private final List<String> amr;
    private final Instant authTime;
    private final String sid;
    private final String contextKind;
    private final String contextId;
    private final Long tenantId;
    private final String passkeyId;

    public HostedLoginAuthentication(Long identityId, String username, String email, String acr,
                                     List<String> amr, Instant authTime, String sid,
                                     String contextKind, String contextId, Long tenantId) {
        this(identityId, username, email, acr, amr, authTime, sid, contextKind, contextId, tenantId, null);
    }

    HostedLoginAuthentication(Long identityId, String username, String email, String acr, List<String> amr,
                              Instant authTime, String sid, String contextKind, String contextId, Long tenantId,
                              String passkeyId) {
        super(List.of());
        this.identityId = Objects.requireNonNull(identityId, "identityId must not be null");
        this.username = username;
        this.email = email;
        this.acr = Objects.requireNonNull(acr, "acr must not be null");
        this.amr = List.copyOf(amr);
        this.authTime = Objects.requireNonNull(authTime, "authTime must not be null");
        this.sid = Objects.requireNonNull(sid, "sid must not be null");
        this.contextKind = Objects.requireNonNull(contextKind, "contextKind must not be null");
        boolean platform = CONTEXT_PLATFORM.equals(contextKind);
        if (platform != (contextId == null) || platform != (tenantId == null)) {
            throw new IllegalArgumentException("A platform login names no tenant context, every other login names one");
        }
        if (platform != (passkeyId != null)) {
            throw new IllegalArgumentException("A platform login names its passkey, no other login does");
        }
        this.contextId = contextId;
        this.tenantId = tenantId;
        this.passkeyId = passkeyId;
        authenticationContext(); // refuses here what no token may say, before a code is issued for it
        setAuthenticated(true);
    }

    /** A platform administrator's login with the passkey of that credential ID; it lives no longer than the passkey. */
    public static HostedLoginAuthentication platform(Long identityId, String username, String email, String acr,
                                                     List<String> amr, Instant authTime, String sid,
                                                     String passkeyId) {
        return new HostedLoginAuthentication(identityId, username, email, acr, amr, authTime, sid, CONTEXT_PLATFORM,
                null, null, passkeyId);
    }

    @Override
    public String getName() {
        return String.valueOf(identityId);
    }

    @Override
    public Object getPrincipal() {
        return getName();
    }

    @Override
    public Object getCredentials() {
        return null;
    }

    /**
     * The same login (identity, authentication event, login session) in another Actor context of
     * that identity (multi-tenant T-26); the caller has checked the membership.
     */
    public HostedLoginAuthentication withContext(String targetContextId, Long targetTenantId) {
        return new HostedLoginAuthentication(identityId, username, email, acr, amr, authTime, sid,
                contextKind, targetContextId, targetTenantId);
    }

    public AuthenticationContext authenticationContext() {
        return new AuthenticationContext(acr, amr, authTime, sid);
    }

    public Long getIdentityId() {
        return identityId;
    }

    public String getUsername() {
        return username;
    }

    public String getEmail() {
        return email;
    }

    public String getAcr() {
        return acr;
    }

    public List<String> getAmr() {
        return amr;
    }

    public Instant getAuthTime() {
        return authTime;
    }

    public String getSid() {
        return sid;
    }

    public String getContextKind() {
        return contextKind;
    }

    public String getContextId() {
        return contextId;
    }

    public Long getTenantId() {
        return tenantId;
    }

    /** The credential ID of the passkey, for a platform administrator's login; {@code null} for every other. */
    public String getPasskeyId() {
        return passkeyId;
    }

    @Override
    public String toString() {
        return "HostedLoginAuthentication{identityId=" + identityId + ", acr=" + acr + ", amr=" + amr
                + ", contextKind=" + contextKind + ", tenantId=" + tenantId + "}";
    }
}
