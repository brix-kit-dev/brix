package io.infra.adapter.identity.provider.bff;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.regex.Pattern;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.oauth2.jwt.Jwt;

import io.infra.adapter.identity.provider.authorization.ConsoleClient;
import io.infra.adapter.identity.provider.authorization.HostedLoginSessionFilter;
import io.infra.adapter.identity.provider.bff.BffSession.TenantContext;
import io.infra.adapter.identity.provider.support.LoginSessionRevocations;
import io.infra.adapter.identity.provider.support.OutageFilter;
import io.infra.adapter.identity.provider.support.Secrets;

/**
 * What the BFF does for every console (root {@code BRX-RS-SECURITY-012}, identity-auth §8): it starts
 * authorization code + PKCE, opens the session at the callback, finds it for a request and ends it at
 * the logout. Each console has one of its own, with its own client, cookies and sessions, so nothing of
 * one console's is found at the other's.
 *
 * @since 3.4.0
 */
public final class ConsoleBff {

    private static final Logger audit = LoggerFactory.getLogger("brix.identity.audit");
    private static final Duration LOGIN_BINDING_TTL = Duration.ofMinutes(10);
    private static final Pattern SAFE_PATH = Pattern.compile("/(?:[A-Za-z0-9._~!$&'()*+,;=:@/-]|%[0-9A-Fa-f]{2})*+"
            + "(?:\\?(?:[A-Za-z0-9._~!$&'()*+,;=:@/?-]|%[0-9A-Fa-f]{2})*+)?");
    /** A segment that leads elsewhere, as a browser reads it: {@code %2e} is a dot to it, too. */
    private static final Pattern DOT_SEGMENT = Pattern.compile("/(?:\\.|%2[Ee]){1,2}(?:/|$)");
    private static final Pattern ERROR_CODE = Pattern.compile("^[a-z_]{1,64}$");

    private final ConsoleClient console;
    private final String issuer;
    private final String appPath;
    private final Duration longestSession;
    private final BffSessionStore sessions;
    private final BffTokenClient tokens;
    private final BffTokenRefresher refresher;
    private final LoginSessionRevocations revocations;
    private final Predicate<BffSession> loginStands;
    private final Clock clock;

    /**
     * Creates a console's BFF.
     *
     * @param console        the console
     * @param issuer         the issuer, which is the console's origin
     * @param appPath        the console's path; the login lands there or below it, or at
     *                       {@link ConsoleClient#verifiedPath()}
     * @param longestSession after which time the user signs in again, however busy the session was
     * @param sessions       the console's sessions
     * @param tokens         the console's client of the authorization server
     * @param revocations    the login sessions that have ended
     * @param loginStands    whether the login that a session was made of still counts; asked each time that the session
     *                       is used
     * @param clock          the clock
     */
    public ConsoleBff(ConsoleClient console, String issuer, String appPath, Duration longestSession,
                      BffSessionStore sessions, BffTokenClient tokens, LoginSessionRevocations revocations,
                      Predicate<BffSession> loginStands, Clock clock) {
        this.console = Objects.requireNonNull(console, "console must not be null");
        this.issuer = Objects.requireNonNull(issuer, "issuer must not be null");
        this.appPath = Objects.requireNonNull(appPath, "appPath must not be null");
        this.longestSession = Objects.requireNonNull(longestSession, "longestSession must not be null");
        this.sessions = Objects.requireNonNull(sessions, "sessions must not be null");
        this.tokens = Objects.requireNonNull(tokens, "tokens must not be null");
        this.refresher = new BffTokenRefresher(sessions, tokens, clock);
        this.revocations = Objects.requireNonNull(revocations, "revocations must not be null");
        this.loginStands = Objects.requireNonNull(loginStands, "loginStands must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    public BffSessionStore sessions() {
        return sessions;
    }

    BffTokenClient tokens() {
        return tokens;
    }

    /** Sends the browser to the authorization endpoint, and back to {@code returnTo} in the end. */
    ResponseEntity<Void> login(String returnTo, HttpServletResponse response) {
        return redirect(start(returnTo, null, response));
    }

    /**
     * Starts a login in this browser.
     *
     * @param returnTo        where the login lands, in the console or at {@link ConsoleClient#verifiedPath()}
     * @param targetContextId the tenant context to switch to without a new login, or {@code null}
     * @param response        takes the cookie that binds the login to the browser
     * @return where the browser goes next
     */
    String start(String returnTo, String targetContextId, HttpServletResponse response) {
        String state = Secrets.randomToken(32);
        String nonce = Secrets.randomToken(32);
        String codeVerifier = Secrets.randomToken(48);
        String binding = Secrets.randomToken(32);
        sessions.savePending(state, new PendingLogin(codeVerifier, nonce, safeReturnTo(returnTo),
                Secrets.sha256(binding), clock.instant().getEpochSecond(), targetContextId));
        BffCookies.write(response, BffCookies.loginBinding(console), binding, LOGIN_BINDING_TTL, "Lax");
        Map<String, String> parameters = targetContextId == null ? Map.of()
                : Map.of("prompt", "none", HostedLoginSessionFilter.CONTEXT_PARAMETER, targetContextId);
        return tokens.authorizationRequest(state, nonce, codeVerifier, parameters).getAuthorizationRequestUri();
    }

    /**
     * Finishes a login and opens its session.
     *
     * @param contextOf finds the tenant context of the login, or none when the login cannot use the console after all
     * @param opened    is told of the new session
     */
    ResponseEntity<Void> callback(String code, String state, String error, HttpServletRequest request,
                                  HttpServletResponse response,
                                  BiFunction<Jwt, PendingLogin, Optional<TenantContext>> contextOf,
                                  Consumer<BffSession> opened) {
        Optional<PendingLogin> pending = sessions.takePending(state);
        Optional<String> binding = BffCookies.read(request, BffCookies.loginBinding(console));
        BffCookies.clear(response, BffCookies.loginBinding(console), "Lax");
        if (error != null) {
            audit.info("event=identity.bff.login_failed client={} reason=authorization_error error={}",
                    console.clientId(), errorCode(error));
            if ("login_required".equals(error) && pending.isPresent()) {
                // A silent switch found no login session: log in again and return to the same page.
                return redirect(issuer + console.bffPath() + "/login?returnTo="
                        + URLEncoder.encode(pending.get().returnTo(), StandardCharsets.UTF_8));
            }
            return failure(errorCode(error));
        }
        if (pending.isEmpty() || code == null) {
            return failure("login_expired");
        }
        if (binding.isEmpty() || !Secrets.matches(pending.get().browserBinding(), Secrets.sha256(binding.get()))) {
            audit.warn("event=identity.bff.login_failed client={} reason=browser_binding_mismatch source={}",
                    console.clientId(), request.getRemoteAddr());
            return failure("login_expired");
        }
        BffTokenClient.TokenSet tokenSet;
        try {
            tokenSet = tokens.exchange(pending.get(), state, code);
        } catch (RuntimeException e) {
            audit.warn("event=identity.bff.login_failed client={} reason=token_exchange error={}",
                    console.clientId(), e.getClass().getSimpleName());
            return failure("token_exchange_failed");
        }
        Optional<TenantContext> context = contextOf.apply(tokenSet.idToken(), pending.get());
        if (context.isEmpty()) {
            revokeQuietly(tokenSet.refreshToken());
            return failure("context_unavailable");
        }
        BffSession session = BffSession.of(tokenSet, context.get(), clock.instant(), longestSession);
        Optional<String> id = sessions.create(session);
        endPrevious(request);
        if (id.isEmpty()) {
            // Signed out in another tab meanwhile, which ended the login for this one too.
            return failure("login_expired");
        }
        BffCookies.write(response, sessionCookie(), id.get(), Duration.ofSeconds(-1), "Strict");
        opened.accept(session);
        audit.info("event=identity.bff.session_created client={} identity={} tenant={} acr={} switch={}",
                console.clientId(), session.subject(), session.tenantId(), session.acr(),
                pending.get().targetContextId() != null);
        return redirect(issuer + pending.get().returnTo());
    }

    /**
     * Ends the browser's previous session, which the new one replaces, and its token family. The session itself comes
     * last: a page that is open in another window goes on with it until the browser has the new cookie.
     */
    private void endPrevious(HttpServletRequest request) {
        BffCookies.read(request, sessionCookie()).ifPresent(id -> {
            sessions.find(id).ifPresent(replaced -> revokeQuietly(replaced.refreshToken()));
            sessions.end(id);
        });
    }

    /** Whose session of the console the browser has, as an identity ID; nobody's when it or its login is over. */
    public Optional<Long> signedInAs(HttpServletRequest request) {
        return standing(request).map(session -> Long.valueOf(session.subject()));
    }

    /** The session of the console that the browser has; none when it or its login is over. */
    public Optional<BffSession> standing(HttpServletRequest request) {
        return stored(request).filter(session -> !revocations.isRevoked(session.sid()) && loginStands.test(session));
    }

    /** The browser's session as it is stored. */
    Optional<BffSession> stored(HttpServletRequest request) {
        return BffCookies.read(request, sessionCookie()).flatMap(sessions::find);
    }

    /**
     * The browser's session with a usable access token; none when the login behind it counts no more. One that has ended
     * leaves its cookie, which opens nothing: an answer that is late would take the cookie of the session that the
     * browser has got meanwhile.
     *
     * @throws BffTokenRefresher.RenewalUnavailableException when the session lives, but cannot be renewed for now
     */
    Optional<BffSession> current(HttpServletRequest request) {
        return stored(request).flatMap(stored -> usable(stored, request));
    }

    /**
     * What {@link #current} found, with a new access token when {@code useful} does not take the one that it holds.
     *
     * @throws BffTokenRefresher.RenewalUnavailableException when the session lives, but cannot be renewed for now
     */
    Optional<BffSession> renewedUnless(Predicate<BffSession> useful, BffSession session, HttpServletRequest request) {
        return BffCookies.read(request, sessionCookie()).flatMap(id -> refresher.currentTokens(id, session, useful));
    }

    /** What {@link #stored} found, with a usable access token, as {@link #current} gives it. */
    Optional<BffSession> usable(BffSession stored, HttpServletRequest request) {
        Optional<String> id = BffCookies.read(request, sessionCookie());
        if (id.isPresent() && !loginStands.test(stored)) {
            end(id.get(), stored);
            audit.info("event=identity.bff.login_over client={} identity={}", console.clientId(), stored.subject());
            return Optional.empty();
        }
        return id.flatMap(value -> refresher.currentTokens(value, stored));
    }

    /** Ends the browser's session, its refresh token and the login session behind it. */
    void end(BffSession session, HttpServletRequest request) {
        BffCookies.read(request, sessionCookie()).ifPresent(id -> end(id, session));
    }

    /** Ends a session, its refresh token and the login session behind it. */
    private void end(String id, BffSession session) {
        // The login first: no refresh token of it works then, whatever fails after this.
        revocations.revoke(session.sid());
        sessions.end(id);
        revokeQuietly(session.refreshToken());
    }

    /**
     * What a console may know of its session: nothing of the tokens.
     *
     * @param permissions {@code null} when nobody can say now which ones the session has; the answer has none then
     */
    static Map<String, Object> describe(BffSession session, Map<String, Object> context, List<String> permissions) {
        Map<String, Object> identity = new LinkedHashMap<>();
        identity.put("id", session.subject());
        identity.put("email", session.email());
        identity.put("username", session.username());
        Map<String, Object> authentication = new LinkedHashMap<>();
        authentication.put("acr", session.acr());
        authentication.put("amr", session.amr() == null ? List.of() : session.amr());
        authentication.put("authTime", Instant.ofEpochSecond(session.authTime()).toString());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("authenticated", true);
        body.put("csrfToken", session.csrfToken());
        body.put("identity", identity);
        body.put("context", context);
        if (permissions != null) {
            body.put("permissions", permissions);
        }
        body.put("authentication", authentication);
        body.put("expiresAt", Instant.ofEpochSecond(session.absoluteExpiresAt()).toString());
        return body;
    }

    /**
     * Ends the session, its refresh token and the login session behind it ({@code BRX-IA-SESSION-005}).
     *
     * @param ended is told of the session when it is over; when that fails, the session stays over
     */
    ResponseEntity<Map<String, Object>> logout(HttpServletRequest request, HttpServletResponse response,
                                               Consumer<BffSession> ended) {
        Optional<String> id = BffCookies.read(request, sessionCookie());
        Optional<BffSession> found = id.flatMap(sessions::find);
        if (found.isPresent()) {
            if (!Secrets.matches(found.get().csrfToken(), request.getHeader(BffController.CSRF_HEADER))) {
                return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "csrf_invalid"));
            }
            end(id.get(), found.get());
            audit.info("event=identity.bff.logout client={} identity={}", console.clientId(), found.get().subject());
        }
        id.ifPresent(value -> BffCookies.clear(response, sessionCookie(), "Strict"));
        found.ifPresent(ended);
        return ResponseEntity.ok(Map.of("loggedOut", true));
    }

    /** The session is alive, but its access token is taken no more and cannot be renewed for now. */
    static ResponseEntity<Map<String, Object>> renewalUnavailable() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("error", OutageFilter.ERROR));
    }

    /** Revocation is best effort: the server-side session is deleted either way. */
    private void revokeQuietly(String refreshToken) {
        if (refreshToken == null) {
            return;
        }
        try {
            tokens.revoke(refreshToken);
        } catch (RuntimeException e) {
            audit.warn("event=identity.bff.revoke_failed client={} error={}", console.clientId(),
                    e.getClass().getSimpleName());
        }
    }

    /** Return paths stay on this origin, under the console path (no open redirect), but for the one page by name. */
    private String safeReturnTo(String returnTo) {
        if (returnTo != null && returnTo.equals(console.verifiedPath())) {
            return returnTo;
        }
        if (returnTo == null || returnTo.isBlank() || returnTo.length() > 512 || returnTo.startsWith("//")
                || returnTo.contains("\\") || !SAFE_PATH.matcher(returnTo).matches()) {
            return appPath;
        }
        String path = returnTo.contains("?") ? returnTo.substring(0, returnTo.indexOf('?')) : returnTo;
        if (DOT_SEGMENT.matcher(path).find() || !(path.equals(appPath) || path.startsWith(appPath + "/"))) {
            return appPath;
        }
        return returnTo;
    }

    private String sessionCookie() {
        return BffCookies.session(console);
    }

    private ResponseEntity<Void> failure(String reason) {
        return redirect(issuer + console.errorPath() + "?reason=" + reason);
    }

    private static String errorCode(String error) {
        return ERROR_CODE.matcher(error).matches() ? error : "authorization_failed";
    }

    private static ResponseEntity<Void> redirect(String location) {
        return ResponseEntity.status(HttpStatus.FOUND).location(URI.create(location)).build();
    }
}
