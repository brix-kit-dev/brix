package io.infra.adapter.identity.provider.authorization;

import java.io.IOException;
import java.time.Duration;
import java.util.Arrays;
import java.util.Objects;
import java.util.Optional;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationToken;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.web.util.UriComponentsBuilder;

import io.infra.adapter.identity.provider.support.LoginCookie;

/**
 * Where an authorization request without a login session goes. Normally to the console's hosted login.
 * With {@code prompt=none} (a silent context switch, identity-auth {@code BRX-IA-FLOW-004}) no
 * page may be shown: the client gets {@code login_required} at its redirect URI (OpenID
 * Connect Core §3.1.2.6).
 *
 * <p>The error only goes to a redirect URI the authorization server has already validated for
 * this request; otherwise the answer is a plain 400, never an unvalidated redirect.</p>
 *
 * <p>The browser keeps the query of the request, which the login continues with
 * ({@link LoginCookie#REQUEST}, for the platform console {@link LoginCookie#PLATFORM_REQUEST}); the
 * host keeps nothing of it.</p>
 *
 * @since 3.2.0
 */
public final class AuthorizationEntryPoint implements AuthenticationEntryPoint {

    /** A cookie holds no more than 4 KB; the query of the BFF has about 300 characters. */
    private static final int MAX_QUERY_LENGTH = 2048;

    private final AuthenticationEntryPoint login;
    private final AuthenticationEntryPoint platformLogin;
    private final Duration loginTimeout;

    public AuthorizationEntryPoint(AuthenticationEntryPoint login, AuthenticationEntryPoint platformLogin,
                                   Duration loginTimeout) {
        this.login = Objects.requireNonNull(login, "login must not be null");
        this.platformLogin = Objects.requireNonNull(platformLogin, "platformLogin must not be null");
        this.loginTimeout = Objects.requireNonNull(loginTimeout, "loginTimeout must not be null");
    }

    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response, AuthenticationException exception)
            throws IOException, jakarta.servlet.ServletException {
        if (!promptNone(request)) {
            if (HostedLoginSessionFilter.isPlatformAuthorizationRequest(request)) {
                keep(LoginCookie.PLATFORM_REQUEST, request, response);
                platformLogin.commence(request, response, exception);
                return;
            }
            if (HostedLoginSessionFilter.isAuthorizationRequest(request)) {
                keep(LoginCookie.REQUEST, request, response);
            }
            login.commence(request, response, exception);
            return;
        }
        Object validated = request.getAttribute(OAuth2AuthorizationCodeRequestAuthenticationToken.class.getName());
        if (validated instanceof OAuth2AuthorizationCodeRequestAuthenticationToken token && token.getRedirectUri() != null) {
            String location = UriComponentsBuilder.fromUriString(token.getRedirectUri())
                    .queryParam("error", "login_required")
                    .queryParamIfPresent("state", Optional.ofNullable(token.getState()))
                    .encode()
                    .build()
                    .toUriString();
            response.sendRedirect(location);
            return;
        }
        response.sendError(HttpServletResponse.SC_BAD_REQUEST);
    }

    /** One that cannot be kept still ends what the login continued with before. */
    private void keep(LoginCookie cookie, HttpServletRequest request, HttpServletResponse response) {
        String query = "GET".equals(request.getMethod()) ? request.getQueryString() : null;
        if (query != null && query.length() <= MAX_QUERY_LENGTH) {
            cookie.write(response, query, loginTimeout);
        } else {
            cookie.clear(response);
        }
    }

    private static boolean promptNone(HttpServletRequest request) {
        String prompt = request.getParameter("prompt");
        return prompt != null && Arrays.asList(prompt.split(" ")).contains("none");
    }
}
