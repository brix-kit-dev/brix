package io.infra.adapter.identity.provider.login;

import java.time.Clock;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Semaphore;

import jakarta.servlet.http.HttpServletRequest;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.fasterxml.jackson.annotation.JsonInclude;

import io.infra.adapter.identity.provider.support.CallerSource;
import io.infra.adapter.identity.provider.support.SourceRateLimiter;
import io.runtime.sdk.capability.IdentityAccountCapability;

/**
 * Where a platform administrator begins who has none of their passkeys (identity-auth {@code BRX-IA-RECOVERY-001}):
 * for the registered mail address and one recovery code they are mailed a link to a new setup, which
 * {@link PlatformSetupController} opens and which asks for the same code again. A recovery code signs nobody in
 * ({@code BRX-IA-CRED-004}), so there is no session here.
 *
 * <p>Whether the address or the code was wrong, the caller is told the same (IA-7). What is refused is counted per
 * source, and apart from the login with a passkey: whoever guesses here keeps nobody from signing in.</p>
 *
 * @since 3.4.0
 */
@RestController
@RequestMapping(path = "/auth/api/platform/recovery", produces = MediaType.APPLICATION_JSON_VALUE)
public class PlatformRecoveryController {

    /** A code has 25 characters; people type spaces and dashes with it. */
    static final int MAX_CODE_LENGTH = 128;
    private static final int MAX_EMAIL_LENGTH = 254;
    private static final int MAX_REFUSALS_PER_SOURCE = 20;
    /** On each host. A link may hold a connection to the database until the mail server has answered. */
    private static final int AT_A_TIME = 2;
    private static final Logger audit = LoggerFactory.getLogger("brix.identity.audit");
    private static final Logger log = LoggerFactory.getLogger(PlatformRecoveryController.class);

    private final IdentityAccountCapability identities;
    private final SourceRateLimiter refusals;
    private final Semaphore places = new Semaphore(AT_A_TIME);

    /**
     * Creates the recovery.
     *
     * @param identities     the identity Owner, which knows the codes and sends the links
     * @param throttleWindow the time in which the refusals of a source are counted
     * @param clock          the clock
     */
    public PlatformRecoveryController(IdentityAccountCapability identities, Duration throttleWindow, Clock clock) {
        this.identities = Objects.requireNonNull(identities, "identities must not be null");
        this.refusals = new SourceRateLimiter(MAX_REFUSALS_PER_SOURCE, throttleWindow, clock);
    }

    /** The CSRF token that the page sends with the code. */
    @GetMapping
    public ResponseEntity<Reply> state(HttpServletRequest request) {
        return ResponseEntity.ok(new Reply(
                request.getAttribute(CsrfToken.class.getName()) instanceof CsrfToken token ? token.getToken() : null,
                null, null));
    }

    /** Sends the link; the identity Owner has recorded that, or why there is none. */
    @PostMapping
    public ResponseEntity<Reply> send(@RequestBody Request body, HttpServletRequest request) {
        String email = body == null || body.email() == null ? "" : body.email().trim();
        String code = body == null || body.code() == null ? "" : body.code().trim();
        if (email.isEmpty() || email.length() > MAX_EMAIL_LENGTH || email.chars().anyMatch(Character::isISOControl)
                || code.isEmpty() || code.length() > MAX_CODE_LENGTH) {
            return refuse(HttpStatus.BAD_REQUEST, "invalid_request");
        }
        String source = CallerSource.of(request);
        Optional<SourceRateLimiter.Place> place = refusals.take(source);
        if (place.isEmpty()) {
            return refuse(HttpStatus.TOO_MANY_REQUESTS, "too_many_attempts");
        }
        if (!places.tryAcquire()) {
            place.get().giveBack();
            audit.warn("event=identity.platform_recovery.busy source={}", request.getRemoteAddr());
            return refuse(HttpStatus.SERVICE_UNAVAILABLE, "temporarily_unavailable");
        }
        boolean sent;
        try {
            sent = place.get().judge(() -> identities.sendPlatformSetupLink(email, code, request.getRemoteAddr()),
                    done -> !done);
        } catch (RuntimeException e) {
            // No code is used up for a link that was not sent. But the answer alone may be lost, so the page tells the
            // person to look for the link before they press the button again.
            log.error("[IdentityProvider] a platform administrator's setup link could not be sent: source={}",
                    request.getRemoteAddr(), e);
            return refuse(HttpStatus.SERVICE_UNAVAILABLE, "temporarily_unavailable");
        } finally {
            places.release();
        }
        if (!sent) {
            if (refusals.isExhausted(source)) {
                // Said once: from now on this source is not even judged, and who sits behind it may ask why.
                audit.warn("event=identity.platform_recovery.refusals_exhausted source={}", request.getRemoteAddr());
            }
            return refuse(HttpStatus.UNAUTHORIZED, "recovery_refused");
        }
        audit.info("event=identity.platform_recovery.link_sent source={}", request.getRemoteAddr());
        return ResponseEntity.ok(new Reply(null, true, null));
    }

    private static ResponseEntity<Reply> refuse(HttpStatus status, String error) {
        return ResponseEntity.status(status).body(new Reply(null, null, error));
    }

    /** The answer to the recovery page. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Reply(String csrfToken, Boolean sent, String error) {
    }

    /** What the person typed. */
    public record Request(String email, String code) {
        @Override
        public String toString() {
            return "Request[email=<redacted>, code=<redacted>]";
        }
    }
}
