package io.infra.adapter.identity.provider.login;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Stream;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.webauthn.api.Bytes;
import org.springframework.security.web.webauthn.api.PublicKeyCredentialCreationOptions;
import org.springframework.security.web.webauthn.jackson.WebauthnJacksonModule;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.fasterxml.jackson.annotation.JsonInclude;

import io.infra.adapter.identity.provider.support.CallerSource;
import io.infra.adapter.identity.provider.support.Secrets;
import io.infra.adapter.identity.provider.support.SourceRateLimiter;
import io.runtime.sdk.capability.IdentityAccountCapability;
import io.runtime.sdk.capability.IdentityAccountCapability.NewPlatformPasskey;
import io.runtime.sdk.capability.IdentityAccountCapability.PlatformSetupCompletion;
import io.runtime.sdk.capability.IdentityAccountCapability.PlatformSetupOutcome;
import io.runtime.sdk.capability.IdentityAccountCapability.PlatformSetupRecord;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The setup of a platform administrator who has a setup link, for the first time or again (identity-auth
 * {@code BRX-IA-ONBOARD-001}, {@code BRX-IA-RECOVERY-001}; super-admin §15.5): one passkey or two, then recovery codes,
 * which are shown once, and then the person says that they are stored. Nothing is set up before that, and then
 * everything at once, by the identity Owner. A link that was asked for with a recovery code asks for that code first.
 *
 * <p>The page sends the token that it read from the link's fragment once ({@code BRX-IA-ONBOARD-003}). From then on
 * everything is in {@link PlatformSetupUnderWay}, in the login session on this server, for as long as a setup may
 * take. A page that is loaded again goes on there, with new codes. A page that comes with a link begins anew, and
 * whichever tab began before is told so at its next step.</p>
 *
 * <p>The identity Owner may have done what it was asked although its answer never came. So once the person has pressed
 * the last button, the answer to every further step is what came of that, and nothing is changed before it is
 * known.</p>
 *
 * @since 3.4.0
 */
@RestController
@RequestMapping(path = "/auth/api/platform/setup", produces = MediaType.APPLICATION_JSON_VALUE)
public class PlatformSetupController {

    static final String SETUP = PlatformSetupController.class.getName() + ".SETUP";
    private static final String START = "start";
    private static final String CODE = "code";
    private static final String PASSKEYS = "passkeys";
    private static final String DONE = "done";
    /** A little longer than the browser waits, for the way there and back. */
    private static final Duration ANSWER_WITHIN = PlatformLoginController.TIME_TO_SIGN.plusMinutes(1);
    private static final int MAX_STARTS = 20;
    private static final int MAX_WRONG_CODES = 20;
    private static final int MAX_TOKEN_LENGTH = 512;
    private static final int MAX_LABEL_LENGTH = 64;
    private static final JsonMapper JSON = JsonMapper.builder().addModule(new WebauthnJacksonModule()).build();
    private static final Logger audit = LoggerFactory.getLogger("brix.identity.audit");
    private static final Logger log = LoggerFactory.getLogger(PlatformSetupController.class);

    private final IdentityAccountCapability identities;
    private final PasskeyRegistration registration;
    private final Duration timeout;
    private final SourceRateLimiter starts;
    private final SourceRateLimiter wrongCodes;
    private final Clock clock;

    /**
     * Creates the setup.
     *
     * @param identities     the identity Owner, which knows the links and keeps what is set up
     * @param issuer         the issuer, which is the origin of the setup page
     * @param rpId           the domain that the passkeys are for
     * @param timeout        how long a setup may take
     * @param throttleWindow the time in which the links that a source opens are counted, and the wrong codes of a link
     * @param clock          the clock
     */
    public PlatformSetupController(IdentityAccountCapability identities, String issuer, String rpId, Duration timeout,
                                   Duration throttleWindow, Clock clock) {
        this.identities = Objects.requireNonNull(identities, "identities must not be null");
        this.registration = new PasskeyRegistration(rpId, issuer);
        this.timeout = Objects.requireNonNull(timeout, "timeout must not be null");
        this.starts = new SourceRateLimiter(MAX_STARTS, throttleWindow, clock);
        this.wrongCodes = new SourceRateLimiter(MAX_WRONG_CODES, throttleWindow, clock);
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    /** Where this browser's setup is, and the CSRF token that the page sends with every step. */
    @GetMapping
    public ResponseEntity<Reply> state(HttpServletRequest request) {
        String csrfToken = request.getAttribute(CsrfToken.class.getName()) instanceof CsrfToken token
                ? token.getToken() : null;
        return ResponseEntity.ok(underWay(request).map(setup -> Reply.of(setup, csrfToken))
                .orElseGet(() -> Reply.step(START, csrfToken)));
    }

    /** Begins the setup of a link, in the place of the one that this browser had. */
    @PostMapping
    public ResponseEntity<Reply> start(@RequestBody Link body, HttpServletRequest request) {
        String token = body == null || body.token() == null ? "" : body.token().trim();
        if (token.isEmpty() || token.length() > MAX_TOKEN_LENGTH) {
            return refuse(HttpStatus.BAD_REQUEST, "setup_invalid");
        }
        String source = "source|" + CallerSource.of(request);
        Optional<SourceRateLimiter.Place> place = starts.take(source);
        if (place.isEmpty()) {
            return refuse(HttpStatus.TOO_MANY_REQUESTS, "too_many_attempts");
        }
        Optional<PlatformSetupRecord> opened;
        try {
            // Every start counts, but for those that the Owner could not judge: whoever tries again after that may.
            opened = place.get().judge(() -> identities.openPlatformSetup(token, null, request.getRemoteAddr()),
                    judged -> true);
        } catch (RuntimeException e) {
            return unavailable(e);
        }
        logExhausted(source, request);
        if (opened.isEmpty()) {
            return refuse(HttpStatus.NOT_FOUND, "setup_invalid");
        }
        // Every setup is kept in memory, so nobody begins one any number of times, wherever they come from.
        String ofLink = "link|" + Secrets.sha256(token);
        if (!starts.tryAcquire(ofLink)) {
            return refuse(HttpStatus.TOO_MANY_REQUESTS, "too_many_attempts");
        }
        logExhausted(ofLink, request);
        PlatformSetupRecord person = opened.get();
        // Codes of this person's setup before this one will not be set up, whatever the page said of them then.
        boolean codesShown = underWay(request).filter(before -> !before.isDone() && before.codesShown()
                && before.person().identityId().equals(person.identityId())).isPresent();
        PlatformSetupUnderWay setup =
                new PlatformSetupUnderWay(token, person, clock.instant().plus(timeout), codesShown);
        HttpSession session = request.getSession();
        // A new session ID, as at a login, so that no one who knows the old one is in this setup too.
        request.changeSessionId();
        session.setAttribute(SETUP, setup);
        audit.info("event=identity.platform_setup.started identity={} first={} source={}",
                person.identityId(), person.firstSetup(), request.getRemoteAddr());
        return ResponseEntity.ok(Reply.of(setup, null));
    }

    /** Takes the recovery code that the link was asked for with: whoever only reads the mailbox does not have it. */
    @PostMapping("/code")
    public ResponseEntity<Reply> code(@RequestBody TypedCode body, HttpServletRequest request) {
        return anyStep(request, body == null ? null : new Step(body.setupId(), null), setup -> {
            if (!setup.codeNeeded()) {
                return ResponseEntity.ok(Reply.of(setup, null));
            }
            String code = body.code() == null ? "" : body.code().strip();
            if (code.isEmpty() || code.length() > PlatformRecoveryController.MAX_CODE_LENGTH) {
                return refuse(HttpStatus.BAD_REQUEST, "invalid_request");
            }
            String link = Secrets.sha256(setup.token());
            Optional<SourceRateLimiter.Place> place = wrongCodes.take(link);
            if (place.isEmpty()) {
                return refuse(HttpStatus.TOO_MANY_REQUESTS, "too_many_attempts");
            }
            Optional<PlatformSetupRecord> opened = place.get().judge(
                    () -> identities.openPlatformSetup(setup.token(), code, request.getRemoteAddr()),
                    judged -> judged.filter(PlatformSetupRecord::recoveryCodeNeeded).isPresent());
            if (opened.isEmpty()) {
                return isNoGood(setup, request, "setup_invalid");
            }
            if (opened.get().recoveryCodeNeeded()) {
                if (wrongCodes.isExhausted(link)) {
                    audit.warn("event=identity.platform_setup.codes_exhausted identity={} source={}",
                            setup.person().identityId(), request.getRemoteAddr());
                }
                return refuse(HttpStatus.UNAUTHORIZED, "code_refused");
            }
            setup.take(code);
            return ResponseEntity.ok(Reply.of(setup, null));
        });
    }

    /** What the page asks the browser for to make a passkey. */
    @PostMapping("/challenge")
    public ResponseEntity<Reply> challenge(@RequestBody Step body, HttpServletRequest request) {
        return step(request, body, setup -> {
            if (setup.passkeys().size() >= PlatformSetupUnderWay.MAX_PASSKEYS) {
                return refuse(HttpStatus.CONFLICT, "enough_passkeys");
            }
            PublicKeyCredentialCreationOptions asked = registration.ask(Bytes.random(), setup.person().userHandle(),
                    setup.person().email(), setup.passkeys());
            setup.ask(asked, clock.instant().plus(ANSWER_WITHIN));
            return ResponseEntity.ok(Reply.asked(JSON.valueToTree(asked)));
        });
    }

    /** Takes the passkey that the browser made, under the name that the person gives it. */
    @PostMapping("/passkey")
    public ResponseEntity<Reply> passkey(@RequestBody MadePasskey body, HttpServletRequest request) {
        return step(request, body == null ? null : new Step(body.setupId(), null), setup -> {
            String label = body.label() == null ? "" : body.label().strip();
            if (label.isEmpty() || label.codePointCount(0, label.length()) > MAX_LABEL_LENGTH
                    || label.chars().anyMatch(Character::isISOControl)) {
                return refuse(HttpStatus.BAD_REQUEST, "invalid_label");
            }
            Optional<NewPlatformPasskey> made = setup.takeAsked(clock.instant())
                    .flatMap(asked -> body.read().flatMap(answer -> registration.check(asked, answer, label)));
            if (made.isEmpty()) {
                audit.info("event=identity.platform_setup.passkey_refused identity={} source={}",
                        setup.person().identityId(), request.getRemoteAddr());
                return refuse(HttpStatus.BAD_REQUEST, "passkey_refused");
            }
            return setup.add(made.get()) ? ResponseEntity.ok(Reply.of(setup, null))
                    : refuse(HttpStatus.CONFLICT, "enough_passkeys");
        });
    }

    /** New recovery codes to store; those that were shown before will not be set up. */
    @PostMapping("/codes")
    public ResponseEntity<Reply> codes(@RequestBody Step body, HttpServletRequest request) {
        return step(request, body, setup -> {
            if (setup.passkeys().isEmpty()) {
                return refuse(HttpStatus.CONFLICT, "passkey_needed");
            }
            List<String> codes = identities.newPlatformRecoveryCodes();
            String codesId = setup.show(codes);
            return codesId == null ? null : ResponseEntity.ok(Reply.shown(codesId, codes));
        });
    }

    /** Sets everything up; the person has said that the codes are stored. */
    @PostMapping("/complete")
    public ResponseEntity<Reply> complete(@RequestBody Step body, HttpServletRequest request) {
        return step(request, body, setup -> setup.send(body.codesId(), request.getRemoteAddr()) ? null
                : refuse(HttpStatus.CONFLICT, "codes_replaced"));
    }

    /** A step that comes after the recovery code, if the link asks for one. */
    private ResponseEntity<Reply> step(HttpServletRequest request, Step of,
                                       Function<PlatformSetupUnderWay, ResponseEntity<Reply>> step) {
        return anyStep(request, of,
                setup -> setup.codeNeeded() ? refuse(HttpStatus.CONFLICT, "code_needed") : step.apply(setup));
    }

    /**
     * A step of the setup that the page is in, unless it is over, completed, or another one took its place. A step that
     * has no answer of its own leaves it to the Owner.
     */
    private ResponseEntity<Reply> anyStep(HttpServletRequest request, Step of,
                                          Function<PlatformSetupUnderWay, ResponseEntity<Reply>> step) {
        Optional<PlatformSetupUnderWay> found = underWay(request);
        if (found.isEmpty()) {
            return refuse(HttpStatus.CONFLICT, "setup_expired");
        }
        PlatformSetupUnderWay setup = found.get();
        if (of == null || !setup.id().equals(of.setupId())) {
            return refuse(HttpStatus.CONFLICT, "setup_superseded");
        }
        try {
            ResponseEntity<Reply> reply = setup.isOpen() ? step.apply(setup) : null;
            // It may have been the last button, or another request's was in the meantime.
            return reply != null && setup.isOpen() ? reply : settle(setup, of.codesId(), request);
        } catch (RuntimeException e) {
            return unavailable(e);
        }
    }

    /**
     * What came of the last button. The Owner does the same thing once, however often it is asked, so it is asked until
     * it has answered.
     */
    private ResponseEntity<Reply> settle(PlatformSetupUnderWay setup, String storedCodes, HttpServletRequest request) {
        Optional<PlatformSetupCompletion> sent = setup.sent();
        PlatformSetupOutcome outcome = sent.map(identities::completePlatformSetup).orElseGet(() ->
                // Another request has just heard it.
                setup.isDone() ? PlatformSetupOutcome.COMPLETED : PlatformSetupOutcome.PASSKEY_TAKEN);
        return switch (outcome) {
            case COMPLETED -> {
                if (setup.complete()) {
                    audit.info("event=identity.platform_setup.completed identity={} source={}",
                            setup.person().identityId(), request.getRemoteAddr());
                }
                yield ResponseEntity.ok(storedCodes == null || setup.areShown(storedCodes) ? Reply.step(DONE, null)
                        : Reply.doneWithOtherCodes());
            }
            case PASSKEY_TAKEN -> {
                sent.ifPresent(setup::startAgain);
                yield refuse(HttpStatus.CONFLICT, "passkey_taken");
            }
            case INVALID_TOKEN -> isNoGood(setup, request, "setup_void");
        };
    }

    /**
     * The link opens nothing any more, so this browser is in no setup, unless it has begun another one.
     *
     * @param error {@code setup_void} when the person holds passkeys and codes of this setup that do not work now
     */
    private static ResponseEntity<Reply> isNoGood(PlatformSetupUnderWay setup, HttpServletRequest request,
                                                  String error) {
        HttpSession session = request.getSession();
        if (session.getAttribute(SETUP) == setup) {
            session.removeAttribute(SETUP);
        }
        return refuse(HttpStatus.GONE, error);
    }

    private Optional<PlatformSetupUnderWay> underWay(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session == null || !(session.getAttribute(SETUP) instanceof PlatformSetupUnderWay setup)) {
            return Optional.empty();
        }
        if (setup.isOver(clock.instant())) {
            session.removeAttribute(SETUP);
            return Optional.empty();
        }
        return Optional.of(setup);
    }

    /** When a start was the last one for a while, the log says so to whoever asks why. */
    private void logExhausted(String of, HttpServletRequest request) {
        if (starts.isExhausted(of)) {
            audit.warn("event=identity.platform_setup.starts_exhausted source={}", request.getRemoteAddr());
        }
    }

    private static ResponseEntity<Reply> refuse(HttpStatus status, String error) {
        return ResponseEntity.status(status).body(Reply.refused(error));
    }

    /** What was done so far is still there, so the person may press the button again. */
    private static ResponseEntity<Reply> unavailable(RuntimeException e) {
        log.error("[IdentityProvider] a step of a platform administrator's setup could not be done", e);
        return refuse(HttpStatus.SERVICE_UNAVAILABLE, "temporarily_unavailable");
    }

    /**
     * The answer to the setup page.
     *
     * @param step       {@code start}, {@code code}, {@code passkeys} or {@code done}
     * @param setupId    names the setup in the requests of this page
     * @param passkeys   the names of the passkeys that were made
     * @param codesShown whether recovery codes were shown before; new ones take their place
     * @param publicKey  what the browser is asked for
     * @param codesId    names the recovery codes that are shown now
     * @param otherCodes whether the setup is complete with other codes than those that this page has shown
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Reply(String step, String csrfToken, String setupId, String email, Boolean firstSetup,
                        List<String> passkeys, Boolean codesShown, JsonNode publicKey, String codesId,
                        List<String> codes, Boolean otherCodes, String error) {

        static Reply step(String step, String csrfToken) {
            return new Reply(step, csrfToken, null, null, null, null, null, null, null, null, null, null);
        }

        static Reply doneWithOtherCodes() {
            return new Reply(DONE, null, null, null, null, null, null, null, null, null, true, null);
        }

        static Reply of(PlatformSetupUnderWay setup, String csrfToken) {
            return setup.isDone()
                    ? new Reply(DONE, csrfToken, setup.id(), null, null, null, null, null, null, null, null, null)
                    : new Reply(setup.codeNeeded() ? CODE : PASSKEYS, csrfToken, setup.id(), setup.person().email(),
                            setup.person().firstSetup(),
                            setup.passkeys().stream().map(NewPlatformPasskey::label).toList(), setup.codesShown(),
                            null, null, null, null, null);
        }

        static Reply asked(JsonNode publicKey) {
            return new Reply(null, null, null, null, null, null, null, publicKey, null, null, null, null);
        }

        static Reply shown(String codesId, List<String> codes) {
            return new Reply(null, null, null, null, null, null, null, null, codesId, codes, null, null);
        }

        static Reply refused(String error) {
            return new Reply(null, null, null, null, null, null, null, null, null, null, null, error);
        }

        @Override
        public String toString() {
            return "Reply[step=" + step + ", error=" + error + ", codes=" + (codes == null ? null : "<redacted>") + "]";
        }
    }

    /** The token that the page read from the link's fragment. */
    public record Link(String token) {
        @Override
        public String toString() {
            return "Link[token=<redacted>]";
        }
    }

    /** The setup that the page is in, and the recovery code as the person typed it. */
    public record TypedCode(String setupId, String code) {
        @Override
        public String toString() {
            return "TypedCode[setupId=" + setupId + ", code=<redacted>]";
        }
    }

    /** The setup that the page is in, and the recovery codes that the person has stored. */
    public record Step(String setupId, String codesId) {
    }

    /** A new passkey, as the browser gives it to the page, in base64url. */
    public record MadePasskey(String setupId, String label, String id, Response response) {

        /** The browser's {@code AuthenticatorAttestationResponse}. */
        public record Response(String clientDataJSON, String attestationObject, List<String> transports) {
        }

        /** The answer in the one spelling that is compared, or nothing when a part is missing or is no base64url. */
        Optional<PasskeyRegistration.Answer> read() {
            if (response == null) {
                return Optional.empty();
            }
            try {
                List<String> parts = Stream.of(id, response.clientDataJSON(), response.attestationObject())
                        .map(part -> Bytes.fromBase64(part).toBase64UrlString()).toList();
                return parts.stream().anyMatch(String::isEmpty) ? Optional.empty()
                        : Optional.of(new PasskeyRegistration.Answer(parts.get(0), parts.get(1), parts.get(2),
                                response.transports()));
            } catch (IllegalArgumentException | NullPointerException e) {
                return Optional.empty();
            }
        }
    }
}
