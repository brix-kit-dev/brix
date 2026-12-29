package io.infra.adapter.identity.provider.bff;

import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import io.infra.adapter.identity.provider.support.CallerSource;
import io.infra.adapter.identity.provider.support.SourceRateLimiter;
import io.runtime.sdk.capability.BootstrapSessionCapability;
import io.runtime.sdk.capability.BootstrapSessionCapability.BootstrapSession;
import io.runtime.sdk.error.BrixException;
import io.runtime.sdk.error.ErrorCategory;

/**
 * Opens the session in which the first platform administrator of an installation is created (identity-auth
 * {@code BRX-IA-ONBOARD-004}, super-admin {@code BRX-SA-BOOT-004}). {@code POST /bff/bootstrap/session} takes the
 * installation's setup code. The browser gets the session's cookie and its CSRF token, and never the session's token,
 * which {@link BffSessionRelayFilter} hands to the Dispatcher when the browser asks for that creation.
 *
 * <p>Whoever asks has no session yet whose CSRF token could be checked. So only this origin's own pages open one, and
 * only with a JSON request. The wrong codes of a source are counted (root {@code BRX-RS-SECURITY-011}). An answer is
 * not kept: whoever asks again gets another session.</p>
 *
 * @since 3.4.0
 */
@RestController
@RequestMapping("/bff/bootstrap")
public class BootstrapBffController {

    private static final int MAX_WRONG_CODES_PER_SOURCE = 20;
    private static final Logger audit = LoggerFactory.getLogger("brix.identity.audit");
    private static final Logger log = LoggerFactory.getLogger(BootstrapBffController.class);

    private final BootstrapSessionCapability bootstrap;
    private final BootstrapSessionStore sessions;
    private final String origin;
    private final SourceRateLimiter wrongCodes;

    /**
     * Creates the endpoint.
     *
     * @param bootstrap      the identity Owner, which checks the setup code and signs the session's token
     * @param sessions       where the sessions are kept
     * @param origin         the origin of the bootstrap page, which is the issuer's, as browsers write it
     * @param throttleWindow the time in which the wrong codes of a source are counted
     * @param clock          the clock
     */
    public BootstrapBffController(BootstrapSessionCapability bootstrap, BootstrapSessionStore sessions, String origin,
                                  Duration throttleWindow, Clock clock) {
        this.bootstrap = Objects.requireNonNull(bootstrap, "bootstrap must not be null");
        this.sessions = Objects.requireNonNull(sessions, "sessions must not be null");
        this.origin = Objects.requireNonNull(origin, "origin must not be null");
        this.wrongCodes = new SourceRateLimiter(MAX_WRONG_CODES_PER_SOURCE, throttleWindow, clock);
    }

    /** Opens a session for the setup code; the one that was opened before ends with that. */
    @PostMapping(path = "/session", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, Object>> open(@RequestBody SetupCode body, HttpServletRequest request,
                                                    HttpServletResponse response) {
        if (!origin.equals(request.getHeader(HttpHeaders.ORIGIN))) {
            audit.info("event=identity.bff.bootstrap_refused error=origin_not_allowed expected={} source={}", origin,
                    request.getRemoteAddr());
            return refuse(HttpStatus.FORBIDDEN, "origin_not_allowed");
        }
        String source = CallerSource.of(request);
        Optional<SourceRateLimiter.Place> place = wrongCodes.take(source);
        if (place.isEmpty()) {
            return refuse(HttpStatus.TOO_MANY_REQUESTS, "too_many_attempts");
        }
        String setupCode = body == null ? null : body.setupCode();
        Judged judged = place.get().judge(() -> ask(setupCode, request.getRemoteAddr()), Judged::wrongCode);
        if (judged.refusal() != null) {
            HttpStatus status = statusOf(judged.refusal());
            String error = judged.refusal().errorCode().wireCode();
            if (status == HttpStatus.SERVICE_UNAVAILABLE) {
                log.error("[IdentityProvider] a session of the bootstrap could not be opened", judged.refusal());
            } else {
                audit.info("event=identity.bff.bootstrap_refused error={} source={}", error, request.getRemoteAddr());
            }
            if (judged.wrongCode() && wrongCodes.isExhausted(source)) {
                // From now on this source is not even judged, and who sits behind it may ask why.
                audit.warn("event=identity.bff.bootstrap_attempts_exhausted source={}", request.getRemoteAddr());
            }
            return refuse(status, error);
        }
        String csrfToken = sessions.keep(judged.session(), response);
        audit.info("event=identity.bff.bootstrap_session_created source={}", request.getRemoteAddr());
        return ResponseEntity.ok(Map.of("csrfToken", csrfToken, "expiresIn", judged.session().expiresInSeconds()));
    }

    private Judged ask(String setupCode, String clientIp) {
        try {
            return new Judged(bootstrap.open(setupCode, clientIp), null);
        } catch (BrixException refusal) {
            return new Judged(null, refusal);
        }
    }

    /** As the Dispatcher answers the Owner's refusals; what is no refusal is an outage. */
    private static HttpStatus statusOf(BrixException refusal) {
        return switch (refusal.errorCode().category()) {
            case INVALID -> HttpStatus.BAD_REQUEST;
            case CONFLICT, ABORTED -> HttpStatus.CONFLICT;
            case UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE;
            default -> throw refusal;
        };
    }

    private static ResponseEntity<Map<String, Object>> refuse(HttpStatus status, String error) {
        return ResponseEntity.status(status).body(Map.of("error", error));
    }

    /** What the Owner said to a setup code: the session, or why there is none. */
    private record Judged(BootstrapSession session, BrixException refusal) {

        boolean wrongCode() {
            return refusal != null && refusal.errorCode().category() == ErrorCategory.INVALID;
        }
    }

    /** What the person typed. */
    public record SetupCode(String setupCode) {
        @Override
        public String toString() {
            return "SetupCode[<redacted>]";
        }
    }
}
