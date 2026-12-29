package io.infra.adapter.identity.provider.bff;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

import io.infra.adapter.identity.provider.support.OutageFilter;
import io.infra.adapter.identity.provider.support.Secrets;

/**
 * Lets the Dispatcher authenticate {@code /api/**} requests of a BFF session (root
 * {@code BRX-RS-SECURITY-012}): the session cookie selects the server-side session, a
 * state-changing request must carry the session's CSRF token in {@code X-Brix-CSRF}, and the
 * session's access token is handed to the Dispatcher's authentication step inside this
 * process, which validates it like any other token ({@code BRX-RS-SECURITY-004}).
 *
 * <p>A browser can be signed in to both consoles, so the path says which session a request is of:
 * below {@code /api/platform/} the platform console's, everywhere else the tenant console's. No
 * token opens the other's endpoints (super-admin {@code BRX-SA-AUTH-002}). The creation of the first
 * administrator has the session of the bootstrap ({@code BRX-SA-BOOT-004}), and nothing else has it.</p>
 *
 * <p>Requests that already carry an {@code Authorization} header keep it (the exempted
 * legacy platform console, EX-2026-002), and that console's login has no session at all.
 * Requests without a live session continue without credentials, so protected endpoints answer
 * 401 as before. A request whose session cannot be looked up, or whose access token cannot be
 * renewed for now, is answered 503 here.</p>
 *
 * @since 3.2.0
 */
public final class BffSessionRelayFilter extends OncePerRequestFilter {

    private static final Logger audit = LoggerFactory.getLogger("brix.identity.audit");
    private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS", "TRACE");
    private static final String PLATFORM = "/api/platform/";
    private static final String FIRST_ADMINISTRATOR = "/api/platform/bootstrap/create-first-admin";
    /** The legacy console's login, whose pages know nothing of a session or its CSRF token. */
    private static final String LEGACY_PLATFORM_LOGIN = "/api/platform/auth/";

    private final ConsoleBff tenant;
    private final ConsoleBff platform;
    private final BootstrapSessionStore bootstrap;

    /**
     * Creates the filter.
     *
     * @param tenant    the tenant console's BFF
     * @param platform  the platform console's BFF
     * @param bootstrap the sessions in which the first administrator is created
     */
    public BffSessionRelayFilter(ConsoleBff tenant, ConsoleBff platform, BootstrapSessionStore bootstrap) {
        this.tenant = Objects.requireNonNull(tenant, "tenant must not be null");
        this.platform = Objects.requireNonNull(platform, "platform must not be null");
        this.bootstrap = Objects.requireNonNull(bootstrap, "bootstrap must not be null");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        // Decoded and without empty segments, as the Dispatcher reads it: /api//platform/ is /api/platform/ to both.
        // A slash at the end is nothing to the Dispatcher alone: that creation gets no session here, so it is refused.
        String path = request.getServletPath();
        if (request.getHeader(HttpHeaders.AUTHORIZATION) != null || path.startsWith(LEGACY_PLATFORM_LOGIN)) {
            chain.doFilter(request, response);
            return;
        }
        boolean firstAdministrator = path.equals(FIRST_ADMINISTRATOR);
        ConsoleBff bff = path.startsWith(PLATFORM) ? platform : tenant;
        Optional<String> accessToken;
        try {
            Optional<Held> session = firstAdministrator
                    ? bootstrap.find(request).map(found -> new Held(found.csrfToken(),
                            () -> Optional.of(found.accessToken())))
                    : bff.stored(request).map(stored -> new Held(stored.csrfToken(),
                            () -> bff.usable(stored, request, response).map(BffSession::accessToken)));
            if (session.isPresent() && !SAFE_METHODS.contains(request.getMethod())
                    && !Secrets.matches(session.get().csrfToken(), request.getHeader(BffController.CSRF_HEADER))) {
                response.setStatus(HttpServletResponse.SC_FORBIDDEN);
                response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                response.getOutputStream().write(error("BFF_CSRF_REJECTED", "CSRF token is missing or invalid")
                        .getBytes(StandardCharsets.UTF_8));
                return;
            }
            accessToken = session.flatMap(held -> held.accessToken().get());
        } catch (BffTokenRefresher.RenewalUnavailableException e) {
            OutageFilter.answer(response, error("BFF_RENEWAL_UNAVAILABLE", e.getMessage()));
            return;
        } catch (RuntimeException e) {
            // Without its session nobody can say who the caller is: a 401 would send the user to the login.
            audit.error("event=identity.bff.session_unavailable client={}",
                    firstAdministrator ? "bootstrap" : bff.tokens().clientId(), e);
            OutageFilter.answer(response, error("BFF_SESSION_UNAVAILABLE", "The session cannot be looked up for now"));
            return;
        }
        if (accessToken.isEmpty()) {
            chain.doFilter(request, response);
            return;
        }
        chain.doFilter(new BearerRequest(request, "Bearer " + accessToken.get()), response);
    }

    /** A session of this browser's: what a write must carry, and the token once it is asked for. */
    private record Held(String csrfToken, Supplier<Optional<String>> accessToken) {
    }

    private static String error(String errorCode, String message) {
        return "{\"errorCode\":\"" + errorCode + "\",\"message\":\"" + message + "\"}";
    }

    /** The request as the Dispatcher sees it: with the session's access token. */
    private static final class BearerRequest extends HttpServletRequestWrapper {

        private final String authorization;

        BearerRequest(HttpServletRequest request, String authorization) {
            super(request);
            this.authorization = authorization;
        }

        @Override
        public String getHeader(String name) {
            return HttpHeaders.AUTHORIZATION.equalsIgnoreCase(name) ? authorization : super.getHeader(name);
        }

        @Override
        public Enumeration<String> getHeaders(String name) {
            return HttpHeaders.AUTHORIZATION.equalsIgnoreCase(name)
                    ? Collections.enumeration(List.of(authorization)) : super.getHeaders(name);
        }

        @Override
        public Enumeration<String> getHeaderNames() {
            List<String> names = new ArrayList<>(Collections.list(super.getHeaderNames()));
            if (names.stream().noneMatch(HttpHeaders.AUTHORIZATION::equalsIgnoreCase)) {
                names.add(HttpHeaders.AUTHORIZATION);
            }
            return Collections.enumeration(names);
        }
    }
}
