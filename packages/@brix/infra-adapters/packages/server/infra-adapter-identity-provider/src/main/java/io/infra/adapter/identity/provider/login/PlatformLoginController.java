package io.infra.adapter.identity.provider.login;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.webauthn.api.Bytes;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.fasterxml.jackson.annotation.JsonInclude;

import io.infra.adapter.identity.provider.authorization.ConsoleClient;
import io.infra.adapter.identity.provider.authorization.HostedLoginAuthentication;
import io.infra.adapter.identity.provider.authorization.PlatformLogin;
import io.infra.adapter.identity.provider.bff.ConsoleBff;
import io.infra.adapter.identity.provider.support.CallerSource;
import io.infra.adapter.identity.provider.support.EncryptedStateStore;
import io.infra.adapter.identity.provider.support.LoginCookie;
import io.infra.adapter.identity.provider.support.Secrets;
import io.infra.adapter.identity.provider.support.SourceRateLimiter;
import io.runtime.sdk.capability.IdentityAccountCapability;
import io.runtime.sdk.capability.IdentityAccountCapability.IdentityRecord;
import io.runtime.sdk.capability.IdentityAccountCapability.PlatformLoginRefusal;
import io.runtime.sdk.capability.IdentityAccountCapability.PlatformPasskeyRecord;
import io.runtime.sdk.capability.IdentityAccountCapability.PlatformPasskeyUse;
import io.runtime.sdk.capability.JwtIssuerCapability.AuthenticationContext;

/**
 * The login of the platform's administrators: a passkey, every time, and nothing else (identity-auth
 * {@code BRX-IA-FLOW-001}, {@code BRX-IA-CRED-002}; super-admin {@code BRX-SA-AUTH-003}). Nobody says who they are
 * first. The browser lists the passkeys it has for this place, and the one that is chosen says whose it is.
 *
 * <p>The page asks for a challenge when its button is pressed, and sends what the passkey signed. A challenge works in
 * the browser that asked for it, for a few minutes and once: the first answer takes it out of the state store, whether
 * that answer is good or not. Whatever is wrong, the caller is told the same (IA-7); which of the reasons it was is in
 * the platform audit. The identity Owner has the last word, and records the login together with the use of the
 * passkey; a login that cannot be recorded does not happen.</p>
 *
 * <p>Failures are limited per source. They lock nobody out: a wrong signature says nothing about the person whose
 * passkey it claims to be.</p>
 *
 * <p>Whoever is signed in uses their passkey here again before a sensitive operation (root
 * {@code BRX-RS-SECURITY-015}). Everything is judged as at a login; the identity Owner hears whose session this browser
 * has, and records it as what it is.</p>
 *
 * @since 3.4.0
 */
@RestController
@RequestMapping(path = "/auth/api/platform/login", produces = MediaType.APPLICATION_JSON_VALUE)
public class PlatformLoginController {

    /** How long the browser waits for the person (WebAuthn Level 3 §15.1: 5 to 10 minutes). */
    static final Duration TIME_TO_SIGN = Duration.ofMinutes(5);
    /** A little longer, for the way to the browser and back. */
    private static final Duration CHALLENGE_LIFETIME = TIME_TO_SIGN.plusMinutes(1);
    private static final String CHALLENGE = "platform-login:challenge:";
    private static final int MAX_REFUSALS_PER_SOURCE = 20;
    private static final Logger audit = LoggerFactory.getLogger("brix.identity.audit");
    private static final Logger log = LoggerFactory.getLogger(PlatformLoginController.class);

    private final IdentityAccountCapability identities;
    private final ConsoleBff console;
    private final EncryptedStateStore store;
    private final String issuer;
    private final String rpId;
    private final PasskeySignature signatures;
    private final SourceRateLimiter refusals;
    private final Clock clock;

    /**
     * Creates the login.
     *
     * @param identities     the identity Owner, which keeps the passkeys and records the logins
     * @param console        the platform console, whose session says who is signed in already
     * @param store          keeps the challenges that have no answer yet
     * @param issuer         the issuer, which is the origin of the login page
     * @param rpId           the domain that the passkeys are for
     * @param throttleWindow the time in which the refusals of a source are counted
     * @param clock          the clock
     */
    public PlatformLoginController(IdentityAccountCapability identities, ConsoleBff console,
                                   EncryptedStateStore store, String issuer, String rpId, Duration throttleWindow,
                                   Clock clock) {
        this.identities = Objects.requireNonNull(identities, "identities must not be null");
        this.console = Objects.requireNonNull(console, "console must not be null");
        this.store = Objects.requireNonNull(store, "store must not be null");
        this.issuer = Objects.requireNonNull(issuer, "issuer must not be null");
        this.rpId = Objects.requireNonNull(rpId, "rpId must not be null");
        this.signatures = new PasskeySignature(rpId, issuer);
        this.refusals = new SourceRateLimiter(MAX_REFUSALS_PER_SOURCE, throttleWindow, clock);
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    /** A new challenge for this browser, which takes the place of the one it had. */
    @GetMapping
    public ResponseEntity<Reply> challenge(HttpServletRequest request, HttpServletResponse response) {
        String challenge = Bytes.random().toBase64UrlString();
        try {
            store.put(CHALLENGE + Secrets.sha256(challenge), clock.instant().getEpochSecond(), CHALLENGE_LIFETIME);
        } catch (RuntimeException e) {
            return unavailable(e);
        }
        LoginCookie.PLATFORM_CHALLENGE.write(response, challenge, CHALLENGE_LIFETIME);
        String csrfToken = request.getAttribute(CsrfToken.class.getName()) instanceof CsrfToken token
                ? token.getToken() : null;
        return ResponseEntity.ok(new Reply(csrfToken,
                new PasskeyRequest(challenge, rpId, TIME_TO_SIGN.toMillis(), "required"), null, null, null));
    }

    /** Signs in with what the passkey signed. */
    @PostMapping
    public ResponseEntity<Reply> signIn(@RequestBody Assertion body, HttpServletRequest request,
                                        HttpServletResponse response) {
        Optional<PasskeySignature.Answer> answer = Optional.ofNullable(body).flatMap(Assertion::read);
        if (answer.isEmpty()) {
            audit.info("event=identity.platform_login.malformed source={}", request.getRemoteAddr());
            return refuse(HttpStatus.BAD_REQUEST, "invalid_request");
        }
        String source = CallerSource.of(request);
        Optional<SourceRateLimiter.Place> place = refusals.take(source);
        if (place.isEmpty()) {
            return refuse(HttpStatus.TOO_MANY_REQUESTS, "too_many_attempts");
        }
        Optional<SignedIn> signedIn;
        try {
            signedIn = place.get().judge(() -> judge(answer.get(), request), Optional::isEmpty);
        } catch (RuntimeException e) {
            return unavailable(e);
        }
        LoginCookie.PLATFORM_CHALLENGE.clear(response);
        if (signedIn.isEmpty()) {
            if (refusals.isExhausted(source)) {
                // Said once: from now on this source is not even judged, and who sits behind it may ask why.
                audit.warn("event=identity.platform_login.refusals_exhausted source={}", request.getRemoteAddr());
            }
            return refuse(HttpStatus.UNAUTHORIZED, "login_refused");
        }
        HostedLoginAuthentication login = signedIn.get().login();
        PlatformLogin.open(request, login);
        audit.info("event=identity.platform_login.succeeded identity={} acr={} amr={} source={}",
                login.getIdentityId(), login.getAcr(), login.getAmr(), request.getRemoteAddr());
        return ResponseEntity.ok(new Reply(null, null, continueUrl(request, response),
                signedIn.get().onlyPasskey() ? true : null, null));
    }

    /** A login, and whether its passkey is the only one that the person has. */
    private record SignedIn(HostedLoginAuthentication login, boolean onlyPasskey) {
    }

    /** The login that the answer opens, or none; the identity Owner has recorded either. */
    private Optional<SignedIn> judge(PasskeySignature.Answer answer, HttpServletRequest request) {
        String caller = request.getRemoteAddr();
        Optional<Bytes> challenge = LoginCookie.PLATFORM_CHALLENGE.read(request)
                .filter(asked -> store.take(CHALLENGE + Secrets.sha256(asked), Long.class).isPresent())
                .map(Bytes::fromBase64);
        if (challenge.isEmpty()) {
            return refused(answer, PlatformLoginRefusal.CHALLENGE_SPENT, caller);
        }
        Optional<PlatformPasskeyRecord> passkey = identities.findPlatformPasskey(answer.credentialId());
        if (passkey.isEmpty()) {
            return refused(answer, PlatformLoginRefusal.PASSKEY_UNKNOWN, caller);
        }
        Optional<PasskeySignature.Good> signed = signatures.check(challenge.get(), passkey.get(), answer);
        if (signed.isEmpty()) {
            return refused(answer, PlatformLoginRefusal.SIGNATURE_INVALID, caller);
        }
        IdentityRecord identity = identities.findIdentityById(passkey.get().identityId())
                .orElseThrow(() -> new IllegalStateException("A platform administrator's passkey without an identity"));
        boolean onlyPasskey = identities.findPlatformAccount(answer.credentialId())
                .filter(account -> account.passkeys().size() == 1).isPresent();
        Instant now = clock.instant();
        if (!identities.completePlatformPasskeyLogin(new PlatformPasskeyUse(answer.credentialId(),
                signed.get().counter(), signed.get().backedUp(), caller, console.signedInAs(request).orElse(null)))) {
            return Optional.empty();
        }
        return Optional.of(new SignedIn(HostedLoginAuthentication.platform(identity.id(), identity.username(),
                identity.email(), AuthenticationContext.PHISHING_RESISTANT,
                // RFC 8176: a key that never leaves its device, or one that software keeps; and the person was there.
                List.of(passkey.get().backupEligible() ? "swk" : "hwk", "user"), now, Secrets.randomToken(16),
                answer.credentialId()), onlyPasskey));
    }

    private Optional<SignedIn> refused(PasskeySignature.Answer answer, PlatformLoginRefusal reason, String caller) {
        identities.recordPlatformLoginRefusal(answer.credentialId(), reason, caller);
        return Optional.empty();
    }

    /** The authorization request that brought the browser here, or a new one of the console's. */
    private String continueUrl(HttpServletRequest request, HttpServletResponse response) {
        Optional<String> query = LoginCookie.PLATFORM_REQUEST.read(request);
        LoginCookie.PLATFORM_REQUEST.clear(response);
        return issuer + query.map(asked -> "/oauth2/authorize?" + asked)
                .orElse(ConsoleClient.PLATFORM.bffPath() + "/login");
    }

    private static ResponseEntity<Reply> refuse(HttpStatus status, String error) {
        return ResponseEntity.status(status).body(new Reply(null, null, null, null, error));
    }

    /** Nobody signs in while a store cannot be asked or the login cannot be recorded. */
    private static ResponseEntity<Reply> unavailable(RuntimeException e) {
        log.error("[IdentityProvider] a platform login could not be judged", e);
        return refuse(HttpStatus.SERVICE_UNAVAILABLE, "temporarily_unavailable");
    }

    /**
     * The answer to the login page.
     *
     * @param onlyPasskey that the person has no other passkey, so the page reminds them to register another one
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Reply(String csrfToken, PasskeyRequest publicKey, String continueUrl, Boolean onlyPasskey,
                        String error) {
    }

    /** What the page asks the browser for; it names no passkeys, so the browser lists those it has. */
    public record PasskeyRequest(String challenge, String rpId, long timeout, String userVerification) {
    }

    /** What the passkey signed, as the browser gives it to the page, in base64url. */
    public record Assertion(String id, Response response) {

        /** The browser's {@code AuthenticatorAssertionResponse}. */
        public record Response(String clientDataJSON, String authenticatorData, String signature, String userHandle) {
        }

        /** The answer in the one spelling that is compared, or nothing when a part is missing or is no base64url. */
        Optional<PasskeySignature.Answer> read() {
            if (response == null) {
                return Optional.empty();
            }
            try {
                List<String> parts = Stream.of(id, response.clientDataJSON(), response.authenticatorData(),
                                response.signature(), response.userHandle())
                        .map(part -> Bytes.fromBase64(part).toBase64UrlString()).toList();
                return parts.stream().anyMatch(String::isEmpty) ? Optional.empty()
                        : Optional.of(new PasskeySignature.Answer(parts.get(0), parts.get(1), parts.get(2),
                                parts.get(3), parts.get(4)));
            } catch (IllegalArgumentException | NullPointerException e) {
                return Optional.empty();
            }
        }
    }
}
