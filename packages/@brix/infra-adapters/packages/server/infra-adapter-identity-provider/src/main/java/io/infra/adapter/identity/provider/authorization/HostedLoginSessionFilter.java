package io.infra.adapter.identity.provider.authorization;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpMethod;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

import io.infra.adapter.identity.provider.support.ContextSwitchIntents;
import io.infra.adapter.identity.provider.support.LoginSessionRevocations;
import io.runtime.sdk.capability.TenantAccessCapability;
import io.runtime.sdk.capability.TenantAccessCapability.TenantMembershipRecord;

/**
 * Keeps the login session of the identity protocol surface honest before any endpoint uses it.
 *
 * <ul>
 *   <li>A login session that was revoked (logout, refresh token replay) or outlived the absolute
 *       session lifetime ends here, so the next authorization asks for credentials again
 *       (identity-auth {@code BRX-IA-SESSION-005}, multi-tenant §9.3 Phase 5).</li>
 *   <li>An authorization request naming a target context ({@value #CONTEXT_PARAMETER}) switches
 *       the login to that context when the BFF asked for exactly that switch for this login
 *       session ({@link ContextSwitchIntents}) and it is an active Actor context of the same
 *       identity (multi-tenant T-26, identity-auth {@code BRX-IA-FLOW-004}). Otherwise the login
 *       keeps its context and {@link ClientPolicyValidator} refuses the request.</li>
 *   <li>A login ends at an authorization request when the context it is in, or keeps, is no active one
 *       any more: its member or its tenant is out of use (multi-tenant §8.1).</li>
 *   <li>An authorization request of the platform console only knows the {@link PlatformLogin}, which
 *       it uses up. The staff login of the same browser neither helps nor changes.</li>
 * </ul>
 *
 * @since 3.2.0
 */
public final class HostedLoginSessionFilter extends OncePerRequestFilter {

    /** Authorization request parameter naming the Actor context to switch to. */
    public static final String CONTEXT_PARAMETER = "brix_context";

    private static final Logger audit = LoggerFactory.getLogger("brix.identity.audit");
    /** Matched as the authorization endpoint does it, so both take the same requests for one. */
    private static final RequestMatcher AUTHORIZATION_REQUEST = new OrRequestMatcher(
            PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/oauth2/authorize"),
            PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/oauth2/authorize"));
    private static final String ACTIVE = "ACTIVE";

    private final LoginSessionRevocations revocations;
    private final ContextSwitchIntents intents;
    private final TenantAccessCapability tenants;
    private final Duration absoluteLifetime;
    private final Clock clock;
    private final SecurityContextRepository repository = new HttpSessionSecurityContextRepository();
    private final SecurityContextHolderStrategy holder = SecurityContextHolder.getContextHolderStrategy();

    public HostedLoginSessionFilter(LoginSessionRevocations revocations, ContextSwitchIntents intents,
                                    TenantAccessCapability tenants, Duration absoluteLifetime, Clock clock) {
        this.revocations = Objects.requireNonNull(revocations, "revocations must not be null");
        this.intents = Objects.requireNonNull(intents, "intents must not be null");
        this.tenants = Objects.requireNonNull(tenants, "tenants must not be null");
        this.absoluteLifetime = Objects.requireNonNull(absoluteLifetime, "absoluteLifetime must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    /** The pages are the same for everybody, also while the store cannot say whether a login still counts. */
    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getServletPath();
        return path.equals("/auth") || path.startsWith("/auth/") && !path.startsWith("/auth/api/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Authentication current = holder.getContext().getAuthentication();
        if (isPlatformAuthorizationRequest(request)) {
            SecurityContext onlyHere = holder.createEmptyContext();
            PlatformLogin.take(request, clock.instant()).ifPresent(onlyHere::setAuthentication);
            holder.setContext(onlyHere);
        } else if (current instanceof HostedLoginAuthentication login) {
            if (ended(login)) {
                endLoginSession(request, login);
            } else if (isAuthorizationRequest(request)) {
                enterTenant(request, response, login);
            }
        }
        chain.doFilter(request, response);
    }

    private boolean ended(HostedLoginAuthentication login) {
        return revocations.isRevoked(login.getSid())
                || !login.getAuthTime().plus(absoluteLifetime).isAfter(clock.instant());
    }

    private void endLoginSession(HttpServletRequest request, HostedLoginAuthentication login) {
        holder.clearContext();
        HttpSession session = request.getSession(false);
        if (session != null) {
            session.invalidate();
        }
        audit.info("event=identity.login_session.ended identity={}", login.getIdentityId());
    }

    /**
     * Lets the login into the tenant that the console asks for, or that it is in. When that one does not take it any
     * more, the login is over: no token would be issued for it, and its person chooses among their tenants at the next.
     */
    private void enterTenant(HttpServletRequest request, HttpServletResponse response,
                             HostedLoginAuthentication login) {
        String target = request.getParameter(CONTEXT_PARAMETER);
        if (target != null && !target.equals(login.getContextId()) && switched(target, request, response, login)) {
            return;
        }
        if (membership(login.getTenantId(), login.getContextId(), login).isEmpty()) {
            endLoginSession(request, login);
        }
    }

    private Optional<TenantMembershipRecord> membership(Long tenantId, String contextId,
                                                        HostedLoginAuthentication login) {
        return tenants.findMembershipByContext(tenantId, contextId)
                .filter(record -> ACTIVE.equals(record.status()))
                .filter(record -> login.getIdentityId().equals(record.identityId()));
    }

    private boolean switched(String target, HttpServletRequest request, HttpServletResponse response,
                             HostedLoginAuthentication login) {
        Optional<Long> requestedTenant = intents.consume(login.getSid(), target);
        boolean requestedByBff = requestedTenant.isPresent();
        Optional<TenantMembershipRecord> membership =
                requestedTenant.flatMap(tenantId -> membership(tenantId, target, login));
        if (membership.isEmpty()) {
            audit.warn("event=identity.context.switch_denied identity={} requested_by_bff={}",
                    login.getIdentityId(), requestedByBff);
            return false;
        }
        HostedLoginAuthentication switched = login.withContext(membership.get().contextId(), membership.get().tenantId());
        SecurityContext context = holder.createEmptyContext();
        context.setAuthentication(switched);
        holder.setContext(context);
        repository.saveContext(context, request, response);
        audit.info("event=identity.context.switched identity={} tenant={}", login.getIdentityId(),
                membership.get().tenantId());
        return true;
    }

    static boolean isPlatformAuthorizationRequest(HttpServletRequest request) {
        return isAuthorizationRequest(request)
                && ConsoleClient.PLATFORM.clientId().equals(request.getParameter(OAuth2ParameterNames.CLIENT_ID));
    }

    static boolean isAuthorizationRequest(HttpServletRequest request) {
        return AUTHORIZATION_REQUEST.matches(request);
    }
}
