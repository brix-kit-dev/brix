package io.infra.adapter.identity.provider.bff;

import java.text.ParseException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.nimbusds.jwt.SignedJWT;

import io.infra.adapter.identity.provider.bff.BffSession.TenantContext;

/**
 * BFF session endpoints of the platform console (super-admin §8.1, {@code BRX-SA-SEC-014}): the same as the
 * tenant console's, without anything of a tenant's.
 *
 * <ul>
 *   <li>{@code GET /bff/platform/login} and {@code GET /bff/platform/callback} open a session of the platform's
 *       own, next to a staff session of the same browser;</li>
 *   <li>{@code GET /bff/platform/session} describes it: identity, permissions, authentication;</li>
 *   <li>{@code POST /bff/platform/logout} ends the session, its refresh token and its login session, and leaves
 *       a staff login of the same browser alone.</li>
 * </ul>
 *
 * @since 3.4.0
 * @see BffController
 */
@RestController
@RequestMapping("/bff/platform")
public class PlatformBffController {

    private final ConsoleBff bff;

    /**
     * Creates the endpoints.
     *
     * @param bff the platform console's BFF
     */
    public PlatformBffController(ConsoleBff bff) {
        this.bff = Objects.requireNonNull(bff, "bff must not be null");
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
                (idToken, login) -> Optional.of(TenantContext.NONE));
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

    @PostMapping(path = "/logout", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, Object>> logout(HttpServletRequest request, HttpServletResponse response) {
        return bff.logout(request, response);
    }
}
