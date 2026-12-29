package io.infra.adapter.identity.provider.bff;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import io.infra.adapter.identity.provider.support.EncryptedStateStore;
import io.infra.adapter.identity.provider.support.Secrets;
import io.runtime.sdk.capability.BootstrapSessionCapability.BootstrapSession;

/**
 * The sessions in which the first platform administrator of an installation is created (identity-auth
 * {@code BRX-IA-ONBOARD-004}): the token is encrypted in the state store, under the SHA-256 of what the cookie holds.
 * Such a session is nobody's login. Nothing renews it, and it ends when its token does.
 *
 * @since 3.4.0
 */
public final class BootstrapSessionStore {

    /** Next to the cookies of {@link BffCookies}, so that no console takes this session for one of its own. */
    static final String COOKIE = "__Host-brix-bootstrap-session";
    private static final String KEYS = "bff:bootstrap:session:";

    private final EncryptedStateStore store;

    /**
     * Creates the store.
     *
     * @param store where the sessions are kept
     */
    public BootstrapSessionStore(EncryptedStateStore store) {
        this.store = Objects.requireNonNull(store, "store must not be null");
    }

    /**
     * Keeps a session that the identity Owner has opened and gives the browser its cookie.
     *
     * @return the CSRF token that the browser sends with the creation
     */
    String keep(BootstrapSession opened, HttpServletResponse response) {
        String id = Secrets.randomToken(32);
        Duration lasts = Duration.ofSeconds(opened.expiresInSeconds());
        Session session = new Session(Secrets.randomToken(32), opened.accessToken());
        store.put(KEYS + Secrets.sha256(id), session, lasts);
        BffCookies.write(response, COOKIE, id, lasts, "Strict");
        return session.csrfToken();
    }

    /** The session of the browser that sends this request, or empty when it has none that is not over. */
    Optional<Session> find(HttpServletRequest request) {
        return BffCookies.read(request, COOKIE).flatMap(id -> store.get(KEYS + Secrets.sha256(id), Session.class));
    }

    /** What is kept of a session. */
    record Session(String csrfToken, String accessToken) {
        @Override
        public String toString() {
            return "Session[<redacted>]";
        }
    }
}
