package io.infra.adapter.identity.provider.login;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;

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

import io.infra.adapter.identity.provider.authorization.ConsoleClient;
import io.infra.adapter.identity.provider.authorization.HostedLoginAuthentication;
import io.infra.adapter.identity.provider.authorization.PlatformLogin;
import io.runtime.sdk.capability.IdentityAccountCapability;
import io.runtime.sdk.capability.IdentityAccountCapability.NewPlatformPasskey;
import io.runtime.sdk.capability.IdentityAccountCapability.PlatformAccountOutcome;
import io.runtime.sdk.capability.IdentityAccountCapability.PlatformAccountRecord;
import io.runtime.sdk.capability.IdentityAccountCapability.PlatformPasskeySummary;
import tools.jackson.databind.JsonNode;

/**
 * Where platform administrators look after their own passkeys and recovery codes (identity-auth
 * {@code BRX-IA-CRED-002}, {@code BRX-IA-CRED-004}).
 *
 * <p>All of it needs a login that is no older than five minutes (identity-auth §12); whoever comes later signs in on
 * the page once more, with the login that everybody uses. What was begun in time may be finished: a passkey that the
 * browser has already made is not left on a device without anybody knowing it here. New recovery codes count when the
 * person says that they are stored, and until then those before do.</p>
 *
 * <p>The identity Owner judges and records every change, and asks each time whether the passkey of the login is still
 * there and its person may still sign in.</p>
 *
 * @since 3.4.0
 */
@RestController
@RequestMapping(path = "/auth/api/platform/account", produces = MediaType.APPLICATION_JSON_VALUE)
public class PlatformAccountController {

    private static final Logger audit = LoggerFactory.getLogger("brix.identity.audit");
    private static final Logger log = LoggerFactory.getLogger(PlatformAccountController.class);

    private final IdentityAccountCapability identities;
    private final PasskeyRegistration registration;
    private final String consolePath;
    private final Duration timeToStore;
    private final Clock clock;

    /**
     * Creates the page's API.
     *
     * @param identities  the identity Owner, which keeps the passkeys and the recovery codes
     * @param issuer      the issuer, which is the origin of the page
     * @param rpId        the domain that the passkeys are for
     * @param consolePath where the platform console is
     * @param timeToStore how long a person has to store new recovery codes
     * @param clock       the clock
     */
    public PlatformAccountController(IdentityAccountCapability identities, String issuer, String rpId,
                                     String consolePath, Duration timeToStore, Clock clock) {
        this.identities = Objects.requireNonNull(identities, "identities must not be null");
        this.registration = new PasskeyRegistration(rpId, issuer);
        this.consolePath = Objects.requireNonNull(consolePath, "consolePath must not be null");
        this.timeToStore = Objects.requireNonNull(timeToStore, "timeToStore must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    /** What the person who has just signed in has registered, and the CSRF token that the page sends with a change. */
    @GetMapping
    public ResponseEntity<Reply> account(HttpServletRequest request) {
        String csrfToken = request.getAttribute(CsrfToken.class.getName()) instanceof CsrfToken token
                ? token.getToken() : null;
        try {
            return PlatformLogin.current(request).filter(login -> PlatformLogin.isFresh(login, clock.instant()))
                    .flatMap(login -> identities.findPlatformAccount(login.getPasskeyId())
                            .map(account -> ResponseEntity.ok(Reply.of(account, PlatformAccountVisit.of(request, login),
                                    csrfToken, continueUrl(request)))))
                    .orElseGet(() -> verify(csrfToken));
        } catch (RuntimeException e) {
            return unavailable(e);
        }
    }

    /**
     * The way on to the console. A login opens it once: from then on the console has its session, and another login
     * would ask for the passkey again. Before that it leads through the login, so that whoever has signed in here does
     * not get into the session that somebody else has left open.
     */
    private String continueUrl(HttpServletRequest request) {
        return PlatformLogin.hasOpenedConsole(request) ? consolePath : ConsoleClient.PLATFORM.bffPath() + "/login";
    }

    /** What the page asks the browser for to make another passkey. */
    @PostMapping("/challenge")
    public ResponseEntity<Reply> challenge(@RequestBody Step body, HttpServletRequest request) {
        return begin(request, body == null ? null : body.visitId(),
                visit -> identities.findPlatformAccount(visit.login().getPasskeyId())
                        .map(account -> account.passkeys().size() >= IdentityAccountCapability.MAX_PLATFORM_PASSKEYS
                                // The identity Owner refuses it too, but then the browser has made it already.
                                ? refuse(HttpStatus.CONFLICT, "too_many_passkeys") : ask(visit, account))
                        .orElseGet(() -> verify(null)));
    }

    private ResponseEntity<Reply> ask(PlatformAccountVisit visit, PlatformAccountRecord account) {
        return ResponseEntity.ok(Reply.asked(registration.ask(visit.question(), account.userHandle(), account.email(),
                account.passkeys().stream().map(passkey -> PasskeyRegistration.known(passkey.credentialId(),
                        passkey.transports())).toList(), clock.instant())));
    }

    /** Registers the passkey that the browser made, under the name that the person gives it. */
    @PostMapping("/passkey")
    public ResponseEntity<Reply> passkey(@RequestBody MadePasskey body, HttpServletRequest request) {
        return finish(request, body == null ? null : body.visitId(), visit -> {
            Optional<String> label = PasskeyRegistration.label(body.label());
            if (label.isEmpty()) {
                return refuse(HttpStatus.BAD_REQUEST, "invalid_label");
            }
            Optional<NewPlatformPasskey> made = registration.take(visit.question(), body.id(), body.response(),
                    label.get(), clock.instant());
            if (made.isEmpty()) {
                audit.info("event=identity.platform_account.passkey_refused identity={} source={}",
                        visit.login().getIdentityId(), request.getRemoteAddr());
                return refuse(HttpStatus.BAD_REQUEST, "passkey_refused");
            }
            return answer("passkey_added", visit, request, identities.addPlatformPasskey(
                    visit.login().getPasskeyId(), made.get(), request.getRemoteAddr()));
        });
    }

    /** Removes a passkey, but never the last one. */
    @PostMapping("/passkey/removal")
    public ResponseEntity<Reply> remove(@RequestBody Step body, HttpServletRequest request) {
        return begin(request, body == null ? null : body.visitId(), visit -> body.passkeyId() == null
                ? refuse(HttpStatus.BAD_REQUEST, "invalid_request")
                : answer("passkey_removed", visit, request, identities.removePlatformPasskey(
                        visit.login().getPasskeyId(), body.passkeyId(), request.getRemoteAddr())));
    }

    /** New recovery codes to store. Those before count until they are. */
    @PostMapping("/codes")
    public ResponseEntity<Reply> codes(@RequestBody Step body, HttpServletRequest request) {
        return begin(request, body == null ? null : body.visitId(), visit -> {
            List<String> codes = identities.newPlatformRecoveryCodes();
            return ResponseEntity.ok(Reply.shown(visit.show(codes, clock.instant().plus(timeToStore)), codes));
        });
    }

    /** The person has stored the codes that were shown last, so they take the place of those before. */
    @PostMapping("/codes/stored")
    public ResponseEntity<Reply> stored(@RequestBody Step body, HttpServletRequest request) {
        return finish(request, body == null ? null : body.visitId(), visit -> {
            if (visit.isStored(body.codesId())) {
                return ResponseEntity.ok(Reply.done());
            }
            Optional<List<String>> codes = visit.shown(body.codesId(), clock.instant());
            if (codes.isEmpty()) {
                return refuse(HttpStatus.CONFLICT, "codes_replaced");
            }
            PlatformAccountOutcome outcome = identities.replacePlatformRecoveryCodes(visit.login().getPasskeyId(),
                    codes.get(), request.getRemoteAddr());
            if (outcome == PlatformAccountOutcome.DONE) {
                visit.stored();
            }
            return answer("recovery_codes_replaced", visit, request, outcome);
        });
    }

    /** A step that needs a login of the last five minutes. */
    private ResponseEntity<Reply> begin(HttpServletRequest request, String visitId,
                                        Function<PlatformAccountVisit, ResponseEntity<Reply>> step) {
        return finish(request, visitId, visit -> PlatformLogin.isFresh(visit.login(), clock.instant())
                ? step.apply(visit) : verify(null));
    }

    /** A step that ends what was begun in time; of one browser's steps, one after the other. */
    private ResponseEntity<Reply> finish(HttpServletRequest request, String visitId,
                                         Function<PlatformAccountVisit, ResponseEntity<Reply>> step) {
        Optional<HostedLoginAuthentication> login = PlatformLogin.current(request);
        if (login.isEmpty()) {
            return verify(null);
        }
        PlatformAccountVisit visit = PlatformAccountVisit.of(request, login.get());
        if (!visit.id().equals(visitId)) {
            return refuse(HttpStatus.CONFLICT, "visit_superseded");
        }
        try {
            synchronized (visit) {
                return step.apply(visit);
            }
        } catch (RuntimeException e) {
            return unavailable(e);
        }
    }

    private static ResponseEntity<Reply> answer(String what, PlatformAccountVisit visit, HttpServletRequest request,
                                                PlatformAccountOutcome outcome) {
        return switch (outcome) {
            case DONE -> {
                audit.info("event=identity.platform_account.{} identity={} source={}", what,
                        visit.login().getIdentityId(), request.getRemoteAddr());
                yield ResponseEntity.ok(Reply.done());
            }
            case NOT_VERIFIED -> {
                // The passkey of this login is gone, or its person may not sign in any more.
                PlatformLogin.end(request);
                yield verify(null);
            }
            case PASSKEY_TAKEN -> refuse(HttpStatus.CONFLICT, "passkey_taken");
            case LAST_PASSKEY -> refuse(HttpStatus.CONFLICT, "last_passkey");
            case TOO_MANY_PASSKEYS -> refuse(HttpStatus.CONFLICT, "too_many_passkeys");
        };
    }

    /** The person has to sign in with a passkey, now or again. */
    private static ResponseEntity<Reply> verify(String csrfToken) {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(new Reply(csrfToken, null, null, null, null, null, null, null, null, null,
                        "verification_needed"));
    }

    private static ResponseEntity<Reply> refuse(HttpStatus status, String error) {
        return ResponseEntity.status(status)
                .body(new Reply(null, null, null, null, null, null, null, null, null, null, error));
    }

    /** What was begun is still there, so the person may press the button again. */
    private static ResponseEntity<Reply> unavailable(RuntimeException e) {
        log.error("[IdentityProvider] a step on a platform administrator's account page could not be done", e);
        return refuse(HttpStatus.SERVICE_UNAVAILABLE, "temporarily_unavailable");
    }

    /**
     * The answer to the account page.
     *
     * @param visitId             names the login that the page is about, in the requests of this page
     * @param continueUrl         where the page goes on to the console
     * @param recoveryCodesMadeAt by which the person knows which codes work
     * @param publicKey           what the browser is asked for
     * @param codesId             names the recovery codes that are shown now
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Reply(String csrfToken, String visitId, String continueUrl, String email, List<Passkey> passkeys,
                        Integer recoveryCodesLeft, String recoveryCodesMadeAt, JsonNode publicKey, String codesId,
                        List<String> codes, String error) {

        static Reply of(PlatformAccountRecord account, PlatformAccountVisit visit, String csrfToken,
                        String continueUrl) {
            return new Reply(csrfToken, visit.id(), continueUrl, account.email(), account.passkeys().stream()
                    .map(passkey -> Passkey.of(passkey, visit.login().getPasskeyId())).toList(),
                    account.recoveryCodesLeft(), textOf(account.recoveryCodesMadeAt()), null, null, null, null);
        }

        static Reply asked(JsonNode publicKey) {
            return new Reply(null, null, null, null, null, null, null, publicKey, null, null, null);
        }

        static Reply shown(String codesId, List<String> codes) {
            return new Reply(null, null, null, null, null, null, null, null, codesId, codes, null);
        }

        static Reply done() {
            return new Reply(null, null, null, null, null, null, null, null, null, null, null);
        }

        @Override
        public String toString() {
            return "Reply[passkeys=" + passkeys + ", error=" + error + ", codes="
                    + (codes == null ? null : "<redacted>") + "]";
        }
    }

    /**
     * A registered passkey.
     *
     * @param synced  whether it can be on more than one device
     * @param current whether the person has signed in with this one now
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Passkey(String id, String label, boolean synced, boolean current, String registeredAt,
                          String lastUsedAt) {

        static Passkey of(PlatformPasskeySummary passkey, String current) {
            return new Passkey(passkey.credentialId(), passkey.label(), passkey.backupEligible(),
                    passkey.credentialId().equals(current), passkey.registeredAt().toString(),
                    textOf(passkey.lastUsedAt()));
        }
    }

    private static String textOf(Instant time) {
        return time == null ? null : time.toString();
    }

    /** The login that the page is about, and the passkey to remove or the recovery codes that the person has stored. */
    public record Step(String visitId, String passkeyId, String codesId) {
    }

    /** A new passkey, as the browser gives it to the page. */
    public record MadePasskey(String visitId, String label, String id, PasskeyRegistration.Response response) {
    }
}
