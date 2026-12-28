package io.infra.adapter.identity.provider.bff;

import java.text.ParseException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.nimbusds.jwt.SignedJWT;

import io.infra.adapter.identity.provider.authorization.PlatformLogin;
import io.infra.adapter.identity.provider.bff.BffSession.TenantContext;
import io.runtime.sdk.capability.IdentityAccountCapability;
import io.runtime.sdk.capability.IdentityAccountCapability.PlatformSessionEnd;

/**
 * BFF session endpoints of the platform console (super-admin §8.1, {@code BRX-SA-SEC-014}): the same as the
 * tenant console's, without anything of a tenant's.
 *
 * <ul>
 *   <li>{@code GET /bff/platform/login} and {@code GET /bff/platform/callback} open a session of the platform's
 *       own, next to a staff session of the same browser;</li>
 *   <li>{@code GET /bff/platform/session} describes it: identity, permissions, authentication;</li>
 *   <li>{@code POST /bff/platform/logout} ends the session, its refresh token and its login session, and leaves
 *       a staff login of the same browser alone; the platform audit records it.</li>
 * </ul>
 *
 * @since 3.4.0
 * @see BffController
 */
@RestController
@RequestMapping("/bff/platform")
public class PlatformBffController {

    private static final Logger log = LoggerFactory.getLogger(PlatformBffController.class);

    private final ConsoleBff bff;
    private final IdentityAccountCapability identities;

    /**
     * Creates the endpoints.
     *
     * @param bff        the platform console's BFF
     * @param identities the identity Owner, which records who signs out
     */
    public PlatformBffController(ConsoleBff bff, IdentityAccountCapability identities) {
        this.bff = Objects.requireNonNull(bff, "bff must not be null");
        this.identities = Objects.requireNonNull(identities, "identities must not be null");
    }

    @GetMapping("/login")
    public ResponseEntity<Void> login(@RequestParam(name = "returnTo", required = false) String returnTo,
                                      HttpServletResponse response) {
        return bff.login(returnTo, response);
    }

    @GetMapping("/callback")
    public ResponseEntity<Void> callback(@RequestParam(name = "code", required = false) String code,
                                         @RequestParam(name = "state", required = false) String state,
                                         @RequestParam(name = "error", required = false) String error,
                                         HttpServletRequest request, HttpServletResponse response) {
        return bff.callback(code, state, error, request, response,
                (idToken, login) -> Optional.of(TenantContext.NONE),
                opened -> PlatformLogin.consoleOpened(request, opened.sid()));
    }

    @ExceptionHandler(BffTokenRefresher.RenewalUnavailableException.class)
    ResponseEntity<Map<String, Object>> renewalUnavailable() {
        return ConsoleBff.renewalUnavailable();
    }

    @GetMapping(path = "/session", produces = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, Object> session(HttpServletRequest request, HttpServletResponse response) {
        return bff.current(request, response)
                .map(session -> ConsoleBff.describe(session, Map.of("kind", session.contextKind()),
                        permissions(session)))
                .orElseGet(() -> Map.of("authenticated", false));
    }

    /**
     * The permissions that the Dispatcher will find in the session's access token (super-admin §7), none when it names
     * none. A platform token carries them itself, and it was signed in this process.
     */
    private static List<String> permissions(BffSession session) {
        try {
            List<String> named = SignedJWT.parse(session.accessToken()).getJWTClaimsSet()
                    .getStringListClaim("permissions");
            return named == null ? List.of() : named.stream().sorted().toList();
        } catch (ParseException e) {
            throw new IllegalStateException("The platform's access token cannot be read", e);
        }
    }

    /** Ends the session first and has it recorded then, so that a session is over also when nothing can be recorded. */
    @PostMapping(path = "/logout", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, Object>> logout(HttpServletRequest request, HttpServletResponse response) {
        ResponseEntity<Map<String, Object>> answer;
        try {
            answer = bff.logout(request, response, ended -> identities.recordPlatformSessionEnd(
                    Long.valueOf(ended.subject()), PlatformSessionEnd.SIGNED_OUT, request.getRemoteAddr()));
        } catch (RuntimeException e) {
            log.error("[IdentityProvider] a platform logout did not finish or is not in the platform audit", e);
            answer = ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("error", "temporarily_unavailable"));
        }
        if (answer.getStatusCode() != HttpStatus.FORBIDDEN) {
            // Whoever signed in once more for the account page has a login that would open the console again.
            PlatformLogin.end(request);
        }
        return answer;
    }
}
