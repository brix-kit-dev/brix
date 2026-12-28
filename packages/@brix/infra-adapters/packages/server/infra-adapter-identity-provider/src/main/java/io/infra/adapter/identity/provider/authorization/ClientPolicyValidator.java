package io.infra.adapter.identity.provider.authorization;

import java.util.List;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationContext;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationException;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationValidator;

/**
 * Checks the client policy before an authorization code is issued (identity-auth
 * {@code BRX-IA-CLIENT-002}): a console's codes are only issued to a hosted login that is for this
 * console and was strong enough for it ({@link ConsoleClient}, {@code BRX-IA-MFA-002}).
 *
 * <p>Requests without a logged-in user pass through, so the authorization endpoint sends the
 * browser to the hosted login first.</p>
 *
 * @since 3.2.0
 */
public final class ClientPolicyValidator implements Consumer<OAuth2AuthorizationCodeRequestAuthenticationContext> {

    private static final Logger audit = LoggerFactory.getLogger("brix.identity.audit");

    /** Adds this policy after the default redirect URI and scope validation. */
    public Consumer<List<AuthenticationProvider>> install() {
        Consumer<OAuth2AuthorizationCodeRequestAuthenticationContext> validator =
                new OAuth2AuthorizationCodeRequestAuthenticationValidator().andThen(this);
        return providers -> providers.forEach(provider -> {
            if (provider instanceof OAuth2AuthorizationCodeRequestAuthenticationProvider codeRequestProvider) {
                codeRequestProvider.setAuthenticationValidator(validator);
            }
        });
    }

    @Override
    public void accept(OAuth2AuthorizationCodeRequestAuthenticationContext context) {
        OAuth2AuthorizationCodeRequestAuthenticationToken request = context.getAuthentication();
        if (!(request.getPrincipal() instanceof Authentication user)
                || user instanceof AnonymousAuthenticationToken || !user.isAuthenticated()) {
            return;
        }
        ConsoleClient client = ConsoleClient.of(context.getRegisteredClient().getClientId())
                .orElseThrow(() -> refused(request, "unknown_client", "This client is not served by the hosted login"));
        if (!(user instanceof HostedLoginAuthentication login) || !client.takes(login)) {
            throw refused(request, "login_not_taken", "The login is not for this console, or not strong enough for it");
        }
        // A requested context the login could not switch to (another identity's, inactive, or a
        // Subject context, or any on the platform) is refused rather than silently replaced (multi-tenant T-26).
        Object requested = request.getAdditionalParameters().get(HostedLoginSessionFilter.CONTEXT_PARAMETER);
        if (requested != null && !requested.equals(login.getContextId())) {
            throw refused(request, "context_not_available", "The requested context is not available");
        }
    }

    private static OAuth2AuthorizationCodeRequestAuthenticationException refused(
            OAuth2AuthorizationCodeRequestAuthenticationToken request, String reason, String description) {
        audit.warn("event=identity.authorization.refused client={} identity={} reason={}", request.getClientId(),
                request.getName(), reason);
        return new OAuth2AuthorizationCodeRequestAuthenticationException(
                new OAuth2Error(OAuth2ErrorCodes.ACCESS_DENIED, description, null), request);
    }
}
