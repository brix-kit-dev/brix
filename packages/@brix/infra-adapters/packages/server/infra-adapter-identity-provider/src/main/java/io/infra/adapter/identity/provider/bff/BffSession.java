package io.infra.adapter.identity.provider.bff;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.springframework.security.oauth2.jwt.Jwt;

import io.infra.adapter.identity.provider.support.Secrets;
import io.runtime.sdk.capability.TenantAccessCapability.TenantMembershipRecord;

/**
 * Server-side state of one browser session of a console (root {@code BRX-RS-SECURITY-012}).
 * The tokens never leave the server; the browser only holds the opaque session ID cookie.
 *
 * @since 3.2.0
 */
public record BffSession(
        String csrfToken,
        long createdAt,
        long absoluteExpiresAt,
        long lastSeenAt,
        String accessToken,
        long accessTokenExpiresAt,
        String refreshToken,
        String idToken,
        String subject,
        String email,
        String username,
        String contextKind,
        String contextId,
        String tenantId,
        String tenantName,
        String memberType,
        String acr,
        List<String> amr,
        long authTime,
        String sid
) {

    /**
     * A new session for the tokens of a login.
     *
     * @param tokens  the tokens, whose ID token is validated
     * @param context where in the tenants the login opens the console
     * @param now     when the session begins
     * @param longest after which time the user signs in again, however busy the session was
     */
    static BffSession of(BffTokenClient.TokenSet tokens, TenantContext context, Instant now, Duration longest) {
        Jwt idToken = tokens.idToken();
        Instant authTime = idToken.getClaimAsInstant("auth_time");
        return new BffSession(Secrets.randomToken(32), now.getEpochSecond(), now.plus(longest).getEpochSecond(),
                now.getEpochSecond(), tokens.accessToken(), tokens.accessTokenExpiresAt(), tokens.refreshToken(),
                idToken.getTokenValue(), idToken.getSubject(), idToken.getClaimAsString("email"),
                idToken.getClaimAsString("preferred_username"), idToken.getClaimAsString("ctx"), context.contextId(),
                context.tenantId(), context.tenantName(), context.memberType(), idToken.getClaimAsString("acr"),
                idToken.getClaimAsStringList("amr"), (authTime == null ? now : authTime).getEpochSecond(),
                idToken.getClaimAsString("sid"));
    }

    boolean expiredAt(Instant now) {
        return now.getEpochSecond() >= absoluteExpiresAt;
    }

    /** Whether the access token must be refreshed before it is used at {@code now}. */
    boolean accessTokenStaleAt(Instant now) {
        return now.getEpochSecond() + 30 >= accessTokenExpiresAt;
    }

    BffSession seenAt(Instant now) {
        return new BffSession(csrfToken, createdAt, absoluteExpiresAt, now.getEpochSecond(), accessToken,
                accessTokenExpiresAt, refreshToken, idToken, subject, email, username, contextKind, contextId,
                tenantId, tenantName, memberType, acr, amr, authTime, sid);
    }

    BffSession withTokens(String newAccessToken, long newAccessTokenExpiresAt, String newRefreshToken,
                          String newIdToken) {
        return new BffSession(csrfToken, createdAt, absoluteExpiresAt, lastSeenAt, newAccessToken,
                newAccessTokenExpiresAt, newRefreshToken == null ? refreshToken : newRefreshToken,
                newIdToken == null ? idToken : newIdToken, subject, email, username, contextKind, contextId,
                tenantId, tenantName, memberType, acr, amr, authTime, sid);
    }

    @Override
    public String toString() {
        return "BffSession{subject=" + subject + ", contextKind=" + contextKind + ", tenantId=" + tenantId
                + ", acr=" + acr + ", absoluteExpiresAt=" + absoluteExpiresAt + "}";
    }

    /** The tenant context that a session acts in. */
    record TenantContext(String contextId, String tenantId, String tenantName, String memberType) {

        /** A session of the platform console, which acts in no tenant (super-admin {@code BRX-SA-AUTH-001}). */
        static final TenantContext NONE = new TenantContext(null, null, null, null);

        static TenantContext of(TenantMembershipRecord membership) {
            return new TenantContext(membership.contextId(), String.valueOf(membership.tenantId()),
                    membership.tenantName(), membership.memberType());
        }
    }
}
