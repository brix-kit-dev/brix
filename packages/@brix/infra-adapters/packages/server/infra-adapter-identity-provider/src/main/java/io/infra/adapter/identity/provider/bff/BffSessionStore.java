package io.infra.adapter.identity.provider.bff;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

import io.infra.adapter.identity.provider.support.EncryptedStateStore;
import io.infra.adapter.identity.provider.support.LoginSessionRevocations;
import io.infra.adapter.identity.provider.support.Secrets;

/**
 * Encrypted BFF sessions of one console in the state store, addressed by the SHA-256 of the
 * session ID so the store never holds a usable cookie value. A session ends at its absolute
 * lifetime or after the idle timeout without use.
 *
 * @since 3.2.0
 */
public final class BffSessionStore {

    private static final Duration PENDING_TTL = Duration.ofMinutes(10);
    /** Longer than any request takes that has read a session before its end. */
    private static final Duration END_NOTE_TTL = Duration.ofMinutes(10);
    /** Writes for "last seen" are skipped when the previous one is this recent. */
    private static final long TOUCH_INTERVAL_SECONDS = 60;

    private final EncryptedStateStore store;
    private final String sessionKeys;
    private final String endKeys;
    private final String pendingKeys;
    private final Duration idleTimeout;
    private final LoginSessionRevocations revocations;
    private final Clock clock;

    /**
     * Creates the store.
     *
     * @param store       where the sessions are kept
     * @param keys        what this console's keys begin with: no other console's session is found under them
     * @param idleTimeout after which time without use a session ends
     * @param revocations the login sessions that have ended
     * @param clock       the clock
     */
    public BffSessionStore(EncryptedStateStore store, String keys, Duration idleTimeout,
                           LoginSessionRevocations revocations, Clock clock) {
        this.store = Objects.requireNonNull(store, "store must not be null");
        this.sessionKeys = Objects.requireNonNull(keys, "keys must not be null") + "session:";
        this.endKeys = keys + "ended:";
        this.pendingKeys = keys + "pending:";
        this.idleTimeout = Objects.requireNonNull(idleTimeout, "idleTimeout must not be null");
        this.revocations = Objects.requireNonNull(revocations, "revocations must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    /**
     * Stores a new session.
     *
     * @return its ID, the value of the session cookie, or empty when its user has signed out since the login
     */
    public Optional<String> create(BffSession session) {
        String id = Secrets.randomToken(32);
        return keep(id, session).map(kept -> id);
    }

    /** Finds a live session and records its use. */
    public Optional<BffSession> find(String id) {
        if (id == null || id.isBlank()) {
            return Optional.empty();
        }
        Instant now = clock.instant();
        Optional<BffSession> found = store.get(sessionKeys + Secrets.sha256(id), BffSession.class);
        if (found.isEmpty()) {
            return found;
        }
        BffSession session = found.get();
        if (session.expiredAt(now)) {
            remove(id);
            return Optional.empty();
        }
        if (now.getEpochSecond() - session.lastSeenAt() >= TOUCH_INTERVAL_SECONDS) {
            return keep(id, session.seenAt(now));
        }
        return Optional.of(session);
    }

    /**
     * Writes back a session that was read before, unless it has ended since. This writes first and looks for the end
     * then; {@link #end} notes the end first and removes the session then: whichever comes first, the session is gone.
     * Only a host that is killed between the two steps here leaves it, until its next use that is recorded.
     *
     * @return the session, or empty when it or its login has ended
     */
    Optional<BffSession> keep(String id, BffSession session) {
        save(id, session);
        if (revocations.isRevoked(session.sid())
                || store.get(endKeys + Secrets.sha256(id), Boolean.class).isPresent()) {
            remove(id);
            return Optional.empty();
        }
        return Optional.of(session);
    }

    public void save(String id, BffSession session) {
        Instant now = clock.instant();
        Duration remaining = Duration.ofSeconds(session.absoluteExpiresAt() - now.getEpochSecond());
        store.put(sessionKeys + Secrets.sha256(id), session,
                remaining.compareTo(idleTimeout) < 0 ? remaining : idleTimeout);
    }

    /** Ends a session for good: a request that has read it before does not bring it back. */
    public void end(String id) {
        store.put(endKeys + Secrets.sha256(id), Boolean.TRUE, END_NOTE_TTL);
        remove(id);
    }

    private void remove(String id) {
        store.remove(sessionKeys + Secrets.sha256(id));
    }

    void savePending(String state, PendingLogin pending) {
        store.put(pendingKeys + Secrets.sha256(state), pending, PENDING_TTL);
    }

    /** Returns the pending login of {@code state} and removes it, so a state is used once. */
    Optional<PendingLogin> takePending(String state) {
        if (state == null || state.isBlank()) {
            return Optional.empty();
        }
        return store.take(pendingKeys + Secrets.sha256(state), PendingLogin.class)
                .filter(pending -> clock.instant().getEpochSecond() - pending.createdAt() < PENDING_TTL.toSeconds());
    }
}
