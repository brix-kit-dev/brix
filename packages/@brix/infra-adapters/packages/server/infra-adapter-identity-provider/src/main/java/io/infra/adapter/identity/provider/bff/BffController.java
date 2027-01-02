package io.infra.adapter.identity.provider.bff;

import java.text.ParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.nimbusds.jwt.SignedJWT;

import io.infra.adapter.identity.provider.bff.BffSession.TenantContext;
import io.infra.adapter.identity.provider.support.ContextSwitchIntents;
import io.infra.adapter.identity.provider.support.Secrets;
import io.runtime.sdk.capability.TenantAccessCapability;
import io.runtime.sdk.capability.TenantAccessCapability.DiscoveryContext;
import io.runtime.sdk.capability.TenantAccessCapability.TenantMembershipRecord;

/**
 * BFF session endpoints of the tenant console (root {@code BRX-RS-SECURITY-012}, identity-auth
 * §8). The browser only ever receives the {@code __Host-} session cookie and a CSRF token; the
 * access, refresh and ID tokens stay in the encrypted server-side session (S-20).
 *
 * <ul>
 *   <li>{@code GET /bff/login} starts authorization code + PKCE and sends the browser to the
 *       authorization endpoint;</li>
 *   <li>{@code GET /bff/callback} finishes it and opens the session;</li>
 *   <li>{@code GET /bff/session} describes the session: identity, context, the identity's other
 *       Actor contexts, effective permissions, authentication. Somebody whose role has changed gets the tokens of the
 *       new one here (multi-tenant §8.2), and the session of somebody who is in that tenant no more ends;</li>
 *   <li>{@code POST /bff/switch} re-authorizes silently ({@code prompt=none}) for another Actor
 *       context of the same identity (identity-auth {@code BRX-IA-FLOW-004}, multi-tenant T-26);</li>
 *   <li>{@code POST /bff/logout} ends the BFF session, revokes the refresh token and ends the
 *       login session of the identity protocol surface ({@code BRX-IA-SESSION-005}).</li>
 * </ul>
 *
 * @since 3.2.0
 * @see PlatformBffController
 */
@RestController
@RequestMapping("/bff")
public class BffController {

    /** Request header that carries the session's CSRF token on state-changing requests. */
    public static final String CSRF_HEADER = "X-Brix-CSRF";

    private static final Logger audit = LoggerFactory.getLogger("brix.identity.audit");

    private final ConsoleBff bff;
    private final TenantAccessCapability tenants;
    private final ContextSwitchIntents switchIntents;
    private final String contextPath;

    /**
     * Creates the endpoints.
     *
     * @param bff           the tenant console's BFF
     * @param tenants       the tenants that an identity works for
     * @param switchIntents which switches the authorization endpoint may carry out
     * @param contextPath   the tenant Owner's API that answers the effective permissions of a session
     */
    public BffController(ConsoleBff bff, TenantAccessCapability tenants, ContextSwitchIntents switchIntents,
                         String contextPath) {
        this.bff = Objects.requireNonNull(bff, "bff must not be null");
        this.tenants = Objects.requireNonNull(tenants, "tenants must not be null");
        this.switchIntents = Objects.requireNonNull(switchIntents, "switchIntents must not be null");
        this.contextPath = Objects.requireNonNull(contextPath, "contextPath must not be null");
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
        return bff.callback(code, state, error, request, response, this::contextOf, opened -> { });
    }

    /** The context that the login selected, while the identity is still a member there. */
    private Optional<TenantContext> contextOf(Jwt idToken, PendingLogin login) {
        String target = login.targetContextId();
        return tenantOf(idToken)
                .flatMap(tenantId -> tenants.findMembershipByContext(tenantId, idToken.getClaimAsString("cid")))
                .filter(membership -> String.valueOf(membership.identityId()).equals(idToken.getSubject()))
                .filter(membership -> target == null || target.equals(membership.contextId()))
                .map(TenantContext::of);
    }

    /**
     * Starts a silent re-authorization for another Actor context of the session's identity.
     * The browser follows the returned URI; the callback replaces the session and its tokens,
     * and the console reloads with clean state. The authorization endpoint switches the login
     * session only for the intent recorded here, never for a link alone.
     */
    @PostMapping(path = "/switch", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, Object>> switchContext(@RequestBody(required = false) SwitchRequest body,
                                                             HttpServletRequest request,
                                                             HttpServletResponse response) {
        Optional<BffSession> found = bff.stored(request);
        if (found.isEmpty()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", "session_required"));
        }
        BffSession session = found.get();
        if (!Secrets.matches(session.csrfToken(), request.getHeader(CSRF_HEADER))) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "csrf_invalid"));
        }
        String target = body == null ? null : body.contextId();
        Optional<TenantMembershipRecord> targetMembership = target == null || target.equals(session.contextId())
                ? Optional.empty()
                : activeMemberships(session.subject(), request).stream().filter(m -> target.equals(m.contextId())).findFirst();
        if (targetMembership.isEmpty()) {
            audit.warn("event=identity.bff.switch_denied identity={}", session.subject());
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "context_not_available"));
        }
        String redirect = bff.start(body.returnTo(), target, response);
        switchIntents.expect(session.sid(), target, targetMembership.get().tenantId());
        return ResponseEntity.ok(Map.of("redirect", redirect));
    }

    @ExceptionHandler(BffTokenRefresher.RenewalUnavailableException.class)
    ResponseEntity<Map<String, Object>> renewalUnavailable() {
        return ConsoleBff.renewalUnavailable();
    }

    @GetMapping(path = "/session", produces = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, Object> session(HttpServletRequest request) {
        Optional<BffSession> found = bff.current(request);
        if (found.isEmpty()) {
            return Map.of("authenticated", false);
        }
        String contextId = found.get().contextId();
        List<TenantMembershipRecord> memberships = activeMemberships(found.get().subject(), request);
        Optional<TenantMembershipRecord> here =
                memberships.stream().filter(membership -> membership.contextId().equals(contextId)).findFirst();
        if (here.isEmpty()) {
            // They or their tenant are out of use. At the next login they choose among the tenants that are left.
            bff.end(found.get(), request);
            audit.info("event=identity.bff.context_over identity={} tenant={}", found.get().subject(),
                    found.get().tenantId());
            return Map.of("authenticated", false);
        }
        // Whoever has another role since is refused with the token that they have; a new one has the new role.
        found = bff.renewedUnless(held -> versionIn(held.accessToken()) >= here.get().authzVersion(), found.get(),
                request);
        if (found.isEmpty()) {
            return Map.of("authenticated", false);
        }
        BffSession session = found.get();
        Map<String, Object> context = new LinkedHashMap<>();
        context.put("kind", session.contextKind());
        context.put("tenantId", session.tenantId());
        context.put("tenantName", here.get().tenantName());
        context.put("contextId", session.contextId());
        context.put("memberType", here.get().memberType());
        Map<String, Object> body = ConsoleBff.describe(session, context, effectivePermissions(session));
        body.put("contexts", memberships.stream().map(membership -> {
            Map<String, Object> option = new LinkedHashMap<>();
            option.put("contextId", membership.contextId());
            option.put("memberId", String.valueOf(membership.memberId()));
            option.put("tenantId", String.valueOf(membership.tenantId()));
            option.put("tenantCode", membership.tenantCode());
            option.put("tenantName", membership.tenantName());
            option.put("memberType", membership.memberType());
            option.put("current", membership.contextId().equals(session.contextId()));
            return option;
        }).toList());
        return body;
    }

    /** The authorization version of the membership that an access token was issued for; none of a member's is 0. */
    private static long versionIn(String accessToken) {
        try {
            Long version = SignedJWT.parse(accessToken).getJWTClaimsSet().getLongClaim("mver");
            return version == null ? 0 : version;
        } catch (ParseException e) {
            return 0;
        }
    }

    /**
     * The effective permissions of the session's context as the Dispatcher computes them from
     * the Runtime grant table (multi-tenant 5.1 BRX-TENANT-AUTHZ-009). When they cannot be
     * read, the console is told nothing of them: a page that is open keeps those that it has, and
     * one that is loaded offers nothing. Hiding entries is never authorization.
     *
     * @return {@code null} when they cannot be read now
     */
    private List<String> effectivePermissions(BffSession session) {
        try {
            Object permissions = bff.tokens().callApi(contextPath, session.accessToken()).get("permissions");
            if (permissions instanceof List<?> values) {
                return values.stream().filter(String.class::isInstance).map(String.class::cast).sorted().toList();
            }
        } catch (RuntimeException e) {
            audit.warn("event=identity.bff.permissions_unavailable identity={} error={}",
                    session.subject(), e.getClass().getSimpleName());
        }
        return null;
    }

    @PostMapping(path = "/logout", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, Object>> logout(HttpServletRequest request, HttpServletResponse response) {
        ResponseEntity<Map<String, Object>> answer = bff.logout(request, response, ended -> { });
        HttpSession loginSession = request.getSession(false);
        if (answer.getStatusCode().is2xxSuccessful() && loginSession != null) {
            loginSession.invalidate();
        }
        return answer;
    }

    /** The tenant the ID token's context belongs to ({@code tid}). */
    private static Optional<Long> tenantOf(Jwt idToken) {
        try {
            return Optional.ofNullable(idToken.getClaimAsString("tid")).map(Long::valueOf);
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    /** The identity's active Actor contexts, the only ones a switch may target (multi-tenant T-26). */
    private List<TenantMembershipRecord> activeMemberships(String subject, HttpServletRequest request) {
        try {
            DiscoveryContext from = new DiscoveryContext(request.getRemoteAddr(), DiscoveryContext.Purpose.SWITCH, "bff");
            return tenants.getActiveMemberships(Long.valueOf(subject), from).stream()
                    .filter(membership -> "ACTIVE".equals(membership.status()) && membership.contextId() != null)
                    .toList();
        } catch (NumberFormatException e) {
            return List.of();
        }
    }

    /** Target of a context switch and the console page to return to. */
    public record SwitchRequest(String contextId, String returnTo) {
    }
}
