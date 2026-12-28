package io.infra.adapter.identity.provider.authorization;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;

/**
 * The last login of a platform administrator in this browser.
 *
 * <p>The authorization request that follows takes it, so it gives one code, and whoever signs in the next time is
 * asked for the passkey again (identity-auth {@code BRX-IA-MFA-002}: every time). A console session that has run out
 * therefore never opens again by itself. The account page goes by the same login while it is fresh, whether it has
 * given its code or not. It lies next to the staff login of the same browser and changes nothing about it.</p>
 *
 * @since 3.4.0
 */
public final class PlatformLogin {

    /** No older than an authentication may be for a sensitive operation (identity-auth §12). */
    private static final Duration FRESH = Duration.ofMinutes(5);

    private static final String ATTRIBUTE = PlatformLogin.class.getName();

    private final HostedLoginAuthentication login;
    private final AtomicBoolean taken = new AtomicBoolean();
    private volatile boolean consoleOpened;

    private PlatformLogin(HostedLoginAuthentication login) {
        this.login = login;
    }

    /** Keeps the login for the authorization request that this browser sends next, and for the account page. */
    public static void open(HttpServletRequest request, HostedLoginAuthentication login) {
        HttpSession session = request.getSession();
        // A new session ID for the authenticated session prevents session fixation.
        request.changeSessionId();
        session.setAttribute(ATTRIBUTE, new PlatformLogin(login));
    }

    /**
     * Takes the login for a code, or finds none when there is none, or it is too old, or it was taken. Of two
     * requests at the same time, one gets it.
     */
    static Optional<HostedLoginAuthentication> take(HttpServletRequest request, Instant now) {
        return last(request).filter(last -> last.taken.compareAndSet(false, true)).map(last -> last.login)
                .filter(login -> isFresh(login, now));
    }

    /** The login, however long ago it was and whether a code was given for it or not, unless it has ended. */
    public static Optional<HostedLoginAuthentication> current(HttpServletRequest request) {
        return last(request).map(last -> last.login);
    }

    /** Notes that the console has a session of the login with this {@code sid}, unless that is not the last one here. */
    public static void consoleOpened(HttpServletRequest request, String sid) {
        last(request).filter(last -> last.login.getSid().equals(sid)).ifPresent(last -> last.consoleOpened = true);
    }

    /**
     * Whether the console has got a session of the login. That a code was given for it is not enough: the code may have
     * come to nothing, and then the console may still have the session of whoever was here before.
     */
    public static boolean hasOpenedConsole(HttpServletRequest request) {
        return last(request).filter(last -> last.consoleOpened).isPresent();
    }

    /** Whether the login is recent enough for a sensitive operation. */
    public static boolean isFresh(HostedLoginAuthentication login, Instant now) {
        return login.getAuthTime().plus(FRESH).isAfter(now);
    }

    /** From now on it is as if nobody had signed in here. */
    public static void end(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session != null) {
            session.removeAttribute(ATTRIBUTE);
        }
    }

    private static Optional<PlatformLogin> last(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        return session != null && session.getAttribute(ATTRIBUTE) instanceof PlatformLogin last ? Optional.of(last)
                : Optional.empty();
    }
}
