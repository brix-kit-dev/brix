package io.infra.adapter.identity.provider.authorization;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;

/**
 * A platform administrator's login on its way from the passkey to the authorization code.
 *
 * <p>The authorization request that follows takes it out, so it gives one code, and whoever signs in
 * the next time is asked for the passkey again (identity-auth {@code BRX-IA-MFA-002}: every time). A
 * console session that has run out therefore never opens again by itself. It lies next to the staff
 * login of the same browser and changes nothing about it.</p>
 *
 * @since 3.4.0
 */
public final class PlatformLogin {

    /** No older than an authentication may be for a sensitive operation (identity-auth §12). */
    static final Duration FRESH = Duration.ofMinutes(5);

    private static final String ATTRIBUTE = PlatformLogin.class.getName();

    private PlatformLogin() {
    }

    /** Keeps the login for the authorization request that this browser sends next. */
    public static void open(HttpServletRequest request, HostedLoginAuthentication login) {
        HttpSession session = request.getSession();
        // A new session ID for the authenticated session prevents session fixation.
        request.changeSessionId();
        session.setAttribute(ATTRIBUTE, new AtomicReference<>(login));
    }

    /**
     * Takes the login out, or finds none when there is none or it is too old. Of two requests at the
     * same time, one gets it.
     */
    static Optional<HostedLoginAuthentication> take(HttpServletRequest request, Instant now) {
        HttpSession session = request.getSession(false);
        return session != null && session.getAttribute(ATTRIBUTE) instanceof AtomicReference<?> opened
                && opened.getAndSet(null) instanceof HostedLoginAuthentication login
                && login.getAuthTime().plus(FRESH).isAfter(now) ? Optional.of(login) : Optional.empty();
    }
}
