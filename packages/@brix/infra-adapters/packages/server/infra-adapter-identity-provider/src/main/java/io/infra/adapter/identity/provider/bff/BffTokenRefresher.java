package io.infra.adapter.identity.provider.bff;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Predicate;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.jwt.JwtException;

/**
 * Renews a session's access token with its refresh token before it expires, or when it is of no
 * use any more, as after a change of role. Concurrent requests of one session refresh once: the
 * second request waits and uses the result, so a rotated refresh token is never presented twice.
 *
 * <p>Only the authorization server's word ends a session: it takes the refresh token no more
 * ({@code invalid_grant}), or its answer is not for this login. When it cannot be asked for
 * now, the session goes on with its access token while that is of use, and cannot be used after
 * that until the token endpoint answers again; it is asked again after a pause, so that the
 * requests that waited for the answer do not wait again one after the other (standard-link
 * plan point 45c-5, D290).</p>
 *
 * @since 3.2.0
 */
public final class BffTokenRefresher {

    /** How long nobody asks again after the token endpoint could not answer. */
    static final Duration PAUSE = Duration.ofSeconds(5);

    private static final Logger audit = LoggerFactory.getLogger("brix.identity.audit");
    /**
     * So many sessions are renewed at a time. When everybody comes back at once, more than the host can finish before
     * the BFF gives up would all be too late, be asked for again and be too late again, and nobody would get back in.
     * A container without a limit sees all processors of its machine, however few are free for it: 32 at most, then.
     */
    private static final int STRIPES = Math.min(32, 8 * Runtime.getRuntime().availableProcessors());

    private final BffSessionStore sessions;
    private final BffTokenClient tokens;
    private final Clock clock;
    private final Object[] locks = new Object[STRIPES];
    /** Until when the sessions of a lock do not ask again, guarded by that lock. */
    private final Instant[] pauses = new Instant[STRIPES];

    public BffTokenRefresher(BffSessionStore sessions, BffTokenClient tokens, Clock clock) {
        this.sessions = Objects.requireNonNull(sessions, "sessions must not be null");
        this.tokens = Objects.requireNonNull(tokens, "tokens must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        for (int i = 0; i < STRIPES; i++) {
            locks[i] = new Object();
        }
    }

    /**
     * Returns the session with a usable access token, or empty when the session has ended; the
     * caller then treats the request as unauthenticated.
     *
     * @throws RenewalUnavailableException when the access token is of no use any more and cannot be renewed for now
     */
    public Optional<BffSession> currentTokens(String sessionId, BffSession session) {
        return currentTokens(sessionId, session, held -> true);
    }

    /**
     * The same for a caller who knows when a token is of no use although it has not run out.
     *
     * @param useful whether the access token that a session holds is of use
     */
    Optional<BffSession> currentTokens(String sessionId, BffSession session, Predicate<BffSession> useful) {
        if (!session.accessTokenStaleAt(clock.instant()) && useful.test(session)) {
            return Optional.of(session);
        }
        try {
            return tokens.asking(() -> renewed(sessionId, useful));
        } catch (BffTokenClient.ProcessBusyException e) {
            return whileItLasts(session, useful);
        }
    }

    private Optional<BffSession> renewed(String sessionId, Predicate<BffSession> useful) {
        int stripe = Math.floorMod(sessionId.hashCode(), STRIPES);
        synchronized (locks[stripe]) {
            Optional<BffSession> latest = sessions.find(sessionId);
            if (latest.isEmpty() || !latest.get().accessTokenStaleAt(clock.instant()) && useful.test(latest.get())) {
                return latest;
            }
            BffSession stale = latest.get();
            if (stale.refreshToken() == null) {
                sessions.end(sessionId);
                return Optional.empty();
            }
            if (pauses[stripe] != null && clock.instant().isBefore(pauses[stripe])) {
                return whileItLasts(stale, useful);
            }
            try {
                BffTokenClient.TokenSet refreshed = tokens.refresh(stale);
                return sessions.keep(sessionId, stale.withTokens(refreshed.accessToken(),
                        refreshed.accessTokenExpiresAt(), refreshed.refreshToken(),
                        refreshed.idToken().getTokenValue()));
            } catch (RuntimeException e) {
                if (endsTheSession(e)) {
                    audit.info("event=identity.bff.refresh_failed client={} identity={} error={}",
                            tokens.clientId(), stale.subject(), e.getClass().getSimpleName());
                    sessions.end(sessionId);
                    return Optional.empty();
                }
                pauses[stripe] = clock.instant().plus(PAUSE);
                audit.warn("event=identity.bff.refresh_unavailable client={} error={}", tokens.clientId(),
                        e.toString());
                return whileItLasts(stale, useful);
            }
        }
    }

    private static boolean endsTheSession(RuntimeException e) {
        return e instanceof JwtException || e instanceof OAuth2AuthorizationException refused
                && OAuth2ErrorCodes.INVALID_GRANT.equals(refused.getError().getErrorCode());
    }

    private Optional<BffSession> whileItLasts(BffSession stale, Predicate<BffSession> useful) {
        if (clock.instant().getEpochSecond() >= stale.accessTokenExpiresAt() || !useful.test(stale)) {
            throw new RenewalUnavailableException();
        }
        return Optional.of(stale);
    }

    /** The session lives, but its access token is of no use any more and the token endpoint cannot answer for now. */
    public static final class RenewalUnavailableException extends RuntimeException {

        private static final long serialVersionUID = 1L;

        RenewalUnavailableException() {
            super("The session cannot be renewed for now", null, false, false);
        }
    }
}
