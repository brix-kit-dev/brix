package io.infra.adapter.identity.provider.login;

import java.time.Clock;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.fasterxml.jackson.annotation.JsonInclude;

import io.infra.adapter.identity.provider.IdentityProviderProperties;
import io.infra.adapter.identity.provider.authorization.ConsoleClient;
import io.infra.adapter.identity.provider.authorization.HostedLoginAuthentication;
import io.infra.adapter.identity.provider.bff.BffSession;
import io.infra.adapter.identity.provider.bff.ConsoleBff;
import io.infra.adapter.identity.provider.support.CallerSource;
import io.infra.adapter.identity.provider.support.EncryptedStateStore;
import io.infra.adapter.identity.provider.support.LoginCookie;
import io.infra.adapter.identity.provider.support.LoginSessionRevocations;
import io.infra.adapter.identity.provider.support.Secrets;
import io.infra.adapter.identity.provider.support.SourceRateLimiter;
import io.runtime.sdk.capability.IdentityAccountCapability;
import io.runtime.sdk.capability.TenantAccessCapability.DiscoveryContext;
import io.runtime.sdk.capability.IdentityAccountCapability.IdentityRecord;
import io.runtime.sdk.capability.JwtIssuerCapability.AuthenticationContext;
import io.runtime.sdk.capability.PasswordCapability;
import io.runtime.sdk.capability.TenantAccessCapability;
import io.runtime.sdk.capability.TenantAccessCapability.InvitationKind;
import io.runtime.sdk.capability.TenantAccessCapability.PendingInvitationRecord;
import io.runtime.sdk.capability.TenantAccessCapability.TenantMembershipRecord;

/**
 * Hosted login API for staff (identity-auth §5): identifier first, then password, then TOTP;
 * afterwards the Actor context is discovered through the tenant Owner's Layer 2A contract.
 *
 * <p>Responses never reveal whether an account exists (IA-7): an unknown identifier passes the
 * identifier step like a known one and fails the password step with the same error after the
 * same password-hash work. Failed attempts are throttled per account and source, and wrong codes
 * also per identity, wherever they come from: only who knows the password is asked for one (root
 * {@code BRX-RS-SECURITY-014}). They never lock the identity. Staff always need
 * the second factor ({@code BRX-IA-MFA-002}). One Actor context is selected automatically;
 * with several, the page chooses with one-time selection tickets (multi-tenant 5.1 §9.3); the
 * stable contextId never reaches the page before tokens exist.</p>
 *
 * <p>Cookies are the only client state; no token is returned here ({@code BRX-IA-FLOW-003}). The
 * login session begins with the right password or with an invitation link. What a login needs before
 * that, its browser keeps ({@link LoginCookie}), so that callers nobody knows take no memory. After
 * the last step the browser continues the authorization request, which returns a code to the BFF.</p>
 *
 * <p>An invitation link, a first owner's or a later member's, opens the same steps for the invited email
 * ({@code BRX-IA-ONBOARD-002}); after both factors the tenant Owner's acceptance entry accepts the
 * invitation, and the login completes in the tenant that has invited, so the invitee lands in the
 * console without signing in again.</p>
 *
 * <p>Before a sensitive operation the console has whoever is signed in confirm who they are (root
 * {@code BRX-RS-SECURITY-015}, identity-auth {@code BRX-IA-MFA-004}), in a window of its own and with the same steps,
 * tries and limits. That ends in a new login of the same person in the same tenant.</p>
 *
 * <p>A login, an invitation and a confirmation may be open in several tabs of one browser. Each has its own addresses and
 * its own place in the login session, so none of them ever takes what was typed for another. The page of an invitation
 * or of a confirmation also says which one it shows, for a second one takes the place of the first.</p>
 *
 * @since 3.2.0
 */
@RestController
@RequestMapping(path = "/auth/api", produces = MediaType.APPLICATION_JSON_VALUE)
public class HostedLoginController {

    static final String TRANSACTION = HostedLoginController.class.getName() + ".TRANSACTION";
    static final String INVITATION = HostedLoginController.class.getName() + ".INVITATION";
    static final String CONFIRMATION = HostedLoginController.class.getName() + ".CONFIRMATION";
    private static final Logger audit = LoggerFactory.getLogger("brix.identity.audit");
    private static final String AUTHORIZE_PATH = "/oauth2/authorize";
    /** Where a new login goes on: a session that the browser has may be in another tenant, or somebody else's. */
    private static final String NEW_CONSOLE_SESSION = ConsoleClient.TENANT.bffPath() + "/login";
    /** Where the window goes on in which somebody has confirmed who they are, whatever login another tab has begun. */
    private static final String CONFIRMED = NEW_CONSOLE_SESSION + "?returnTo=" + ConsoleClient.TENANT.verifiedPath();
    private static final String ACTIVE = "ACTIVE";
    private static final int MAX_IDENTIFIER_LENGTH = 254;

    static final String STEP_IDENTIFY = "identify";
    static final String STEP_PASSWORD = "password";
    static final String STEP_TOTP = "totp";
    static final String STEP_DONE = "done";
    static final String STEP_NO_TENANT = "no-tenant";
    static final String STEP_SELECT_TENANT = "select-tenant";
    static final String STEP_PASSWORD_CHANGE_REQUIRED = "password-change-required";
    static final String STEP_MFA_SETUP_REQUIRED = "mfa-setup-required";
    static final String STEP_INVITATION_INVALID = "invitation-invalid";
    static final String STEP_INVITATION_SETUP_REQUIRED = "invitation-setup-required";
    static final String INVITATION_NOT_ELIGIBLE = "invitation_not_eligible";
    /** The page has no invitation any more, and the link opens it anew. */
    private static final String REOPEN_LINK = "reopen_link";
    /** Nobody confirms anything here: whoever wants to has to go back to the console. */
    static final String STEP_NOT_CONFIRMED = "not-confirmed";
    private static final String PENDING_SETUP = "PENDING_SETUP";
    private static final int MAX_TOKEN_LENGTH = 512;
    private static final Predicate<Boolean> WRONG = right -> !right;

    private final IdentityAccountCapability identities;
    private final PasswordCapability passwords;
    private final TenantAccessCapability tenants;
    private final InvitationAcceptance invitations;
    private final IdentityProviderProperties properties;
    private final String issuer;
    private final SourceRateLimiter failures;
    private final SourceRateLimiter codeFailures;
    private final SourceRateLimiter logins;
    private final SourceRateLimiter selections;
    private final SourceRateLimiter invitationLookups;
    private final SelectionTickets tickets;
    private final LoginSessionRevocations revocations;
    private final ConsoleBff console;
    private final Clock clock;
    private final SecurityContextRepository contexts = new HttpSessionSecurityContextRepository();
    private final SecurityContextHolderStrategy contextHolder = SecurityContextHolder.getContextHolderStrategy();
    private volatile String timingHash;

    public HostedLoginController(IdentityAccountCapability identities, PasswordCapability passwords,
                                 TenantAccessCapability tenants, InvitationAcceptance invitations,
                                 IdentityProviderProperties properties, EncryptedStateStore store,
                                 LoginSessionRevocations revocations, ConsoleBff console, Clock clock) {
        this.identities = Objects.requireNonNull(identities, "identities must not be null");
        this.passwords = Objects.requireNonNull(passwords, "passwords must not be null");
        this.tenants = Objects.requireNonNull(tenants, "tenants must not be null");
        this.invitations = Objects.requireNonNull(invitations, "invitations must not be null");
        this.properties = Objects.requireNonNull(properties, "properties must not be null");
        this.issuer = properties.requireIssuerOrigin();
        this.failures = new SourceRateLimiter(properties.getLogin().getMaxFailuresPerAccountAndSource(),
                properties.getLogin().requireThrottleWindow(), clock);
        this.codeFailures = new SourceRateLimiter(properties.getLogin().getMaxCodeFailuresPerIdentity(),
                properties.getLogin().requireThrottleWindow(), clock);
        // Every right password begins a session, also without a code, and any request that has its cookie keeps it.
        this.logins = new SourceRateLimiter(20, properties.getLogin().requireThrottleWindow(), clock);
        // §9.3 (3): selection is throttled per identity against probing other contexts.
        this.selections = new SourceRateLimiter(10, properties.getLogin().requireThrottleWindow(), clock);
        this.invitationLookups = new SourceRateLimiter(20, properties.getLogin().requireThrottleWindow(), clock);
        this.tickets = new SelectionTickets(store, clock);
        this.revocations = Objects.requireNonNull(revocations, "revocations must not be null");
        this.console = Objects.requireNonNull(console, "console must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    /** Current step and the CSRF token the page sends with every step. */
    @GetMapping("/state")
    public LoginStep state(HttpServletRequest request, HttpServletResponse response) {
        Authentication current = contextHolder.getContext().getAuthentication();
        if (current instanceof HostedLoginAuthentication login && !revocations.isRevoked(login.getSid())) {
            return new LoginStep(STEP_DONE, csrf(request),
                    continueUrl(request, response, properties.getTenantConsole().getAppPath()), null, null);
        }
        Optional<LoginTransaction> tx = transaction(request);
        if (tx.isPresent() && Set.of(STEP_SELECT_TENANT, STEP_NO_TENANT).contains(tx.get().step())) {
            // A reload gets fresh tickets, and the earlier ones stop working. Somebody may have been put out of a tenant
            // or back into one since.
            List<ContextOption> options = options(tx.get(), activeMemberships(tx.get().identityId(), request), request);
            return options.isEmpty() ? new LoginStep(STEP_NO_TENANT, csrf(request), null, null, null)
                    : new LoginStep(STEP_SELECT_TENANT, csrf(request), null, null, options);
        }
        return new LoginStep(tx.map(LoginTransaction::step).orElse(STEP_IDENTIFY), csrf(request), null, null, null);
    }

    /**
     * Opens the login of an invitation link (identity-auth {@code BRX-IA-ONBOARD-002}).
     * The page sends the token it read from the link's fragment once; the identifier is the invited
     * email. An invitation that can no longer be accepted ends here, before any credential is
     * asked for. Acceptance itself happens after both factors, in the tenant Owner. A login that another tab has begun,
     * and the one that the browser has, stay as they are.
     */
    @PostMapping("/invitation")
    public ResponseEntity<LoginStep> invitation(@RequestBody InvitationRequest body, HttpServletRequest request,
                                                HttpServletResponse response) {
        String token = body == null || body.token() == null ? null : body.token().trim();
        if (token == null || token.isEmpty() || token.length() > MAX_TOKEN_LENGTH) {
            return reply(HttpStatus.BAD_REQUEST, STEP_INVITATION_INVALID, "invitation_invalid");
        }
        // Only a link that opens nothing counts: the people of an office share one address.
        Optional<SourceRateLimiter.Place> place = invitationLookups.take("invitation|" + CallerSource.of(request));
        if (place.isEmpty()) {
            return reply(HttpStatus.TOO_MANY_REQUESTS, STEP_INVITATION_INVALID, "too_many_attempts");
        }
        Optional<PendingInvitationRecord> pending =
                place.get().judge(() -> tenants.findPendingInvitation(token), Optional::isEmpty);
        String identifier = pending.map(record -> normalize(record.inviteeEmail())).orElse(null);
        if (identifier == null) {
            audit.info("event=identity.invitation.invalid source={}", request.getRemoteAddr());
            return reply(HttpStatus.NOT_FOUND, STEP_INVITATION_INVALID, "invitation_invalid");
        }
        // Opening a link begins a session, so nobody opens one any number of times, wherever they come from.
        if (!invitationLookups.tryAcquire("link|" + Secrets.sha256(token))) {
            return reply(HttpStatus.TOO_MANY_REQUESTS, STEP_INVITATION_INVALID, "too_many_attempts");
        }
        PendingInvitationRecord opened = pending.get();
        LoginTransaction.Invitation invitation = new LoginTransaction.Invitation(token, opened.tenantId(),
                opened.tenantName(), opened.kind());
        Optional<IdentityRecord> identity = identities.findIdentityByEmail(identifier);
        if (identity.isPresent() && identities.findActivePlatformAdmin(identity.get().id()).isPresent()) {
            // Nobody sent them a setup, and the tenant Owner would refuse them (super-admin BRX-SA-TENANT-002).
            end(request, INVITATION);
            return reply(HttpStatus.CONFLICT, STEP_INVITATION_INVALID, INVITATION_NOT_ELIGIBLE);
        }
        if (identity.isEmpty() || setsUpFirst(identity.get())) {
            // The invitee sets the account up first; completing that setup sends the link anew.
            end(request, INVITATION);
            return ResponseEntity.ok(new LoginStep(STEP_INVITATION_SETUP_REQUIRED, null, null, null, null,
                    summary(invitation, identifier)));
        }
        request.getSession().setAttribute(INVITATION,
                LoginTransaction.accepting(invitation, identifier, identity.get().id(), clock.instant()));
        audit.info("event=identity.invitation.opened identity={} tenant={}", identity.get().id(), invitation.tenantId());
        return ResponseEntity.ok(new LoginStep(STEP_PASSWORD, null, null, null, null, summary(invitation, identifier)));
    }

    /** What the page of an invitation goes on with after a reload, when it has no token any more. */
    @GetMapping("/invitation")
    public ResponseEntity<LoginStep> invitation(HttpServletRequest request) {
        return kept(request, INVITATION)
                .map(tx -> ResponseEntity.ok(new LoginStep(tx.step(), csrf(request), null, null, null,
                        summary(tx.invitation(), tx.identifier()))))
                .orElseGet(() -> reply(HttpStatus.NOT_FOUND, STEP_INVITATION_INVALID, REOPEN_LINK));
    }

    /** The first factor of whoever accepts an invitation. */
    @PostMapping("/invitation/password")
    public ResponseEntity<LoginStep> invitationPassword(@RequestBody InvitationPasswordRequest body,
                                                        HttpServletRequest request, HttpServletResponse response) {
        return ofInvitation(body == null ? null : body.invitationId(), STEP_PASSWORD, request,
                tx -> password(tx, body.password(), request, response));
    }

    /** The second factor of whoever accepts an invitation, which accepts it. */
    @PostMapping("/invitation/totp")
    public ResponseEntity<LoginStep> invitationTotp(@RequestBody InvitationTotpRequest body, HttpServletRequest request,
                                                    HttpServletResponse response) {
        return ofInvitation(body == null ? null : body.invitationId(), STEP_TOTP, request,
                tx -> totp(tx, body.code(), request, response));
    }

    /** The next step of the invitation that the page shows. Another link may have been opened since. */
    private ResponseEntity<LoginStep> ofInvitation(String invitationId, String step, HttpServletRequest request,
                                                   Function<LoginTransaction, ResponseEntity<LoginStep>> then) {
        return kept(request, INVITATION)
                .filter(tx -> step.equals(tx.step()) && tx.invitation().id().equals(invitationId))
                .map(then)
                .orElseGet(() -> reply(HttpStatus.CONFLICT, STEP_INVITATION_INVALID, REOPEN_LINK));
    }

    /**
     * Whether the identity Owner sent a setup with the invitation: to an account that is open and lacks a staff
     * credential. With a closed one the login goes on and fails at the password, like a wrong one.
     */
    private boolean setsUpFirst(IdentityRecord identity) {
        return PENDING_SETUP.equals(identity.status())
                || ACTIVE.equals(identity.status()) && (identity.passwordHash() == null
                        || identity.passwordHash().isBlank() || !identities.isTotpEnabled(identity.id()));
    }

    /**
     * Whose confirmation it is: that of whoever is signed in to the staff console in this browser. Nobody says who that
     * is, so nobody confirms it for somebody else. Nothing is kept yet; like a login it begins with the right password.
     */
    @PostMapping("/verify")
    public ResponseEntity<LoginStep> verify(HttpServletRequest request) {
        return confirming(request)
                .map(tx -> ResponseEntity.ok(new LoginStep(STEP_PASSWORD, null, null, null, null, null,
                        new ConfirmationSummary(tx.identifier(), tx.confirmation().contextId()))))
                .orElseGet(() -> reply(HttpStatus.UNAUTHORIZED, STEP_NOT_CONFIRMED, "not_signed_in"));
    }

    /** The first factor of whoever confirms who they are, on a page that has asked whose confirmation it is. */
    @PostMapping("/verify/password")
    public ResponseEntity<LoginStep> verifyPassword(@RequestBody ConfirmationRequest body, HttpServletRequest request,
                                                    HttpServletResponse response) {
        Optional<LoginTransaction> tx = confirming(request);
        if (tx.isEmpty()) {
            return reply(HttpStatus.UNAUTHORIZED, STEP_NOT_CONFIRMED, "not_signed_in");
        }
        if (body == null || !tx.get().confirmation().contextId().equals(body.contextId())) {
            return reply(HttpStatus.CONFLICT, STEP_NOT_CONFIRMED, "session_changed");
        }
        return password(tx.get(), body.password(), request, response);
    }

    /**
     * The second factor of whoever confirms who they are, which ends the confirmation. It counts for the person and the
     * tenant that it began with.
     */
    @PostMapping("/verify/totp")
    public ResponseEntity<LoginStep> verifyTotp(@RequestBody TotpRequest body, HttpServletRequest request,
                                                HttpServletResponse response) {
        Optional<LoginTransaction> now = confirming(request);
        if (now.isEmpty()) {
            return reply(HttpStatus.UNAUTHORIZED, STEP_NOT_CONFIRMED, "not_signed_in");
        }
        Optional<LoginTransaction> found = kept(request, CONFIRMATION).filter(tx -> STEP_TOTP.equals(tx.step()));
        if (found.isEmpty()) {
            return reply(HttpStatus.CONFLICT, STEP_NOT_CONFIRMED, "step_expired");
        }
        LoginTransaction tx = found.get();
        if (!tx.confirmation().equals(now.get().confirmation())) {
            request.getSession().removeAttribute(CONFIRMATION);
            return reply(HttpStatus.CONFLICT, STEP_NOT_CONFIRMED, "session_changed");
        }
        return totp(tx, codeOf(body), request, response);
    }

    /** The confirmation of whoever is signed in to the staff console in this browser, before its first factor. */
    private Optional<LoginTransaction> confirming(HttpServletRequest request) {
        BffSession session = console.standing(request).orElse(null);
        if (session == null) {
            return Optional.empty();
        }
        return identities.findIdentityById(Long.valueOf(session.subject()))
                .filter(identity -> ACTIVE.equals(identity.status()) && normalize(identity.email()) != null)
                .map(identity -> LoginTransaction.confirming(
                        new LoginTransaction.Confirmation(Long.valueOf(session.tenantId()), session.contextId()),
                        normalize(identity.email()), identity.id(), clock.instant()));
    }

    /** Takes any identifier for now: whether there is such an account only shows with the password. */
    @PostMapping("/identify")
    public ResponseEntity<LoginStep> identify(@RequestBody IdentifyRequest body, HttpServletRequest request,
                                              HttpServletResponse response) {
        String identifier = normalize(body == null ? null : body.identifier());
        if (identifier == null) {
            return reply(HttpStatus.BAD_REQUEST, STEP_IDENTIFY, "invalid_identifier");
        }
        end(request, TRANSACTION);
        LoginCookie.IDENTIFIER.write(response, identifier, properties.getLogin().getTransactionTimeout());
        return reply(HttpStatus.OK, STEP_PASSWORD, null);
    }

    @PostMapping("/password")
    public ResponseEntity<LoginStep> password(@RequestBody PasswordRequest body, HttpServletRequest request,
                                              HttpServletResponse response) {
        Optional<LoginTransaction> found = transaction(request).filter(tx -> STEP_PASSWORD.equals(tx.step()));
        if (found.isEmpty()) {
            return reply(HttpStatus.CONFLICT, currentStep(request), "step_expired");
        }
        return password(found.get(), body == null ? null : body.password(), request, response);
    }

    private ResponseEntity<LoginStep> password(LoginTransaction tx, String password, HttpServletRequest request,
                                               HttpServletResponse response) {
        Optional<SourceRateLimiter.Place> place = failures.take(throttleKey(tx, request));
        if (place.isEmpty()) {
            return reply(HttpStatus.TOO_MANY_REQUESTS, STEP_PASSWORD, "too_many_attempts");
        }
        Attempt attempt = place.get().judge(() -> attempt(tx, password), tried -> !tried.right());
        IdentityRecord identity = attempt.identity();
        if (!attempt.right()) {
            audit.info("event=identity.login.failed step=password identity={} source={} purpose={}",
                    identity == null ? null : identity.id(), request.getRemoteAddr(), tx.purpose());
            return reply(HttpStatus.UNAUTHORIZED, STEP_PASSWORD, "invalid_credentials");
        }
        String identityKey = String.valueOf(identity.id());
        if (!logins.tryAcquire(identityKey)) {
            return reply(HttpStatus.TOO_MANY_REQUESTS, STEP_PASSWORD, "too_many_attempts");
        }
        if (logins.isExhausted(identityKey)) {
            // Nobody signs in that often: a program does, or somebody who has the password and no code.
            audit.warn("event=identity.login.logins_exhausted identity={} source={}", identity.id(), request.getRemoteAddr());
        }
        String step;
        if (identity.passwordMustChange()) {
            step = STEP_PASSWORD_CHANGE_REQUIRED;
        } else if (!identities.isTotpEnabled(identity.id())) {
            step = STEP_MFA_SETUP_REQUIRED;
        } else {
            step = STEP_TOTP;
        }
        if (TRANSACTION.equals(placeOf(tx))) {
            LoginCookie.IDENTIFIER.clear(response);
        }
        request.getSession().setAttribute(placeOf(tx), tx.knownAs(identity.id(), step));
        return reply(HttpStatus.OK, step, null);
    }

    @PostMapping("/totp")
    public ResponseEntity<LoginStep> totp(@RequestBody TotpRequest body, HttpServletRequest request,
                                          HttpServletResponse response) {
        Optional<LoginTransaction> found = transaction(request).filter(tx -> STEP_TOTP.equals(tx.step()));
        if (found.isEmpty()) {
            return reply(HttpStatus.CONFLICT, currentStep(request), "step_expired");
        }
        return totp(found.get(), codeOf(body), request, response);
    }

    private static String codeOf(TotpRequest body) {
        return body == null ? null : body.code();
    }

    private ResponseEntity<LoginStep> totp(LoginTransaction tx, String typed, HttpServletRequest request,
                                           HttpServletResponse response) {
        String throttleKey = throttleKey(tx, request);
        String identityKey = String.valueOf(tx.identityId());
        Optional<SourceRateLimiter.Place> place = failures.take(throttleKey);
        Optional<SourceRateLimiter.Place> ofIdentity = place.flatMap(taken -> codeFailures.take(identityKey));
        if (ofIdentity.isEmpty()) {
            place.ifPresent(SourceRateLimiter.Place::giveBack);
            return reply(HttpStatus.TOO_MANY_REQUESTS, STEP_TOTP, "too_many_attempts");
        }
        String code = typed == null ? null : typed.trim();
        boolean right = place.get().judge(() -> ofIdentity.get().judge(
                () -> code != null && identities.verifyTotp(tx.identityId(), code), WRONG), WRONG);
        if (!right) {
            audit.info("event=identity.login.failed step=totp identity={} source={} purpose={}",
                    tx.identityId(), request.getRemoteAddr(), tx.purpose());
            if (codeFailures.isExhausted(identityKey)) {
                // Somebody who knows the password guesses codes; until M2 tells the person, the operator sees it here.
                audit.warn("event=identity.login.codes_exhausted identity={} source={}",
                        tx.identityId(), request.getRemoteAddr());
            }
            return reply(HttpStatus.UNAUTHORIZED, STEP_TOTP, "invalid_code");
        }
        failures.reset(throttleKey);
        IdentityRecord identity = identities.findIdentityById(tx.identityId())
                .filter(record -> ACTIVE.equals(record.status())).orElse(null);
        if (identity == null) {
            end(request, placeOf(tx));
            if (tx.confirms()) {
                return reply(HttpStatus.UNAUTHORIZED, STEP_NOT_CONFIRMED, "not_signed_in");
            }
            return tx.invitation() != null ? reply(HttpStatus.UNAUTHORIZED, STEP_INVITATION_INVALID, REOPEN_LINK)
                    : reply(HttpStatus.UNAUTHORIZED, STEP_IDENTIFY, "invalid_credentials");
        }
        tx.authenticated(clock.instant(), Secrets.randomToken(16));
        if (tx.invitation() != null) {
            return acceptInvitation(tx, identity, request, response);
        }
        if (tx.confirms()) {
            return confirmed(tx, identity, request, response);
        }
        List<TenantMembershipRecord> memberships = activeMemberships(identity.id(), request);
        if (memberships.size() == 1) {
            return ResponseEntity.ok(complete(tx, identity, memberships.get(0), request, response));
        }
        List<ContextOption> options = options(tx, memberships, request);
        if (options.isEmpty()) {
            audit.info("event=identity.login.no_context identity={}", identity.id());
            return reply(HttpStatus.OK, STEP_NO_TENANT, null);
        }
        return ResponseEntity.ok(new LoginStep(STEP_SELECT_TENANT, null, null, null, options));
    }

    /**
     * Chooses one of the identity's Actor contexts with a selection ticket of this login
     * (multi-tenant 5.1 §9.3 Phase 2).
     */
    @PostMapping("/select")
    public ResponseEntity<LoginStep> select(@RequestBody SelectRequest body, HttpServletRequest request,
                                            HttpServletResponse response) {
        Optional<LoginTransaction> found = transaction(request).filter(tx -> STEP_SELECT_TENANT.equals(tx.step()));
        if (found.isEmpty()) {
            return reply(HttpStatus.CONFLICT, currentStep(request), "step_expired");
        }
        LoginTransaction tx = found.get();
        if (!selections.tryAcquire("select|" + tx.identityId())) {
            return reply(HttpStatus.TOO_MANY_REQUESTS, STEP_SELECT_TENANT, "too_many_attempts");
        }
        SelectionTickets.Redemption redemption = tickets.redeem(body == null ? null : body.ticket(), tx);
        if (redemption.replayed()) {
            audit.warn("event=identity.login.ticket_replayed identity={} source={}", tx.identityId(),
                    request.getRemoteAddr());
            return reply(HttpStatus.CONFLICT, STEP_SELECT_TENANT, "ticket_used");
        }
        Optional<TenantMembershipRecord> membership = redemption.valid()
                ? tenants.findMembershipByContext(redemption.tenantId(), redemption.contextId())
                        .filter(record -> ACTIVE.equals(record.status()))
                        .filter(record -> tx.identityId().equals(record.identityId()))
                : Optional.empty();
        IdentityRecord identity = identities.findIdentityById(tx.identityId())
                .filter(record -> ACTIVE.equals(record.status())).orElse(null);
        if (membership.isEmpty() || identity == null) {
            return reply(HttpStatus.UNAUTHORIZED, STEP_SELECT_TENANT, "ticket_invalid");
        }
        return ResponseEntity.ok(complete(tx, identity, membership.get(), request, response));
    }

    private LoginStep complete(LoginTransaction tx, IdentityRecord identity, TenantMembershipRecord membership,
                               HttpServletRequest request, HttpServletResponse response) {
        HostedLoginAuthentication authentication = new HostedLoginAuthentication(identity.id(),
                identity.username(), identity.email(), AuthenticationContext.TWO_FACTORS, List.of("pwd", "otp"),
                tx.authTime(), tx.sid(), HostedLoginAuthentication.CONTEXT_ACTOR, membership.contextId(), membership.tenantId());
        request.getSession().removeAttribute(placeOf(tx));
        // A new session ID for the authenticated session prevents session fixation.
        request.changeSessionId();
        SecurityContext context = contextHolder.createEmptyContext();
        context.setAuthentication(authentication);
        contextHolder.setContext(context);
        contexts.saveContext(context, request, response);
        audit.info("event=identity.login.succeeded identity={} tenant={} acr={} source={} purpose={}",
                identity.id(), membership.tenantId(), authentication.getAcr(), request.getRemoteAddr(), tx.purpose());
        if (TRANSACTION.equals(placeOf(tx))) {
            return new LoginStep(STEP_DONE, null, continueUrl(request, response, NEW_CONSOLE_SESSION), null, null);
        }
        // The console begins a login of its own there, which takes the place of one that another tab has come from.
        LoginCookie.REQUEST.clear(response);
        return new LoginStep(STEP_DONE, null, issuer + (tx.confirms() ? CONFIRMED : NEW_CONSOLE_SESSION), null, null);
    }

    /**
     * Completes the login of somebody who has confirmed who they are in the tenant that they are signed in to, once it
     * is on record there (identity-auth {@code BRX-IA-AUDIT-001}).
     */
    private ResponseEntity<LoginStep> confirmed(LoginTransaction tx, IdentityRecord identity, HttpServletRequest request,
                                                HttpServletResponse response) {
        Optional<TenantMembershipRecord> membership =
                tenants.recordReverification(identity.id(), tx.confirmation().tenantId());
        if (membership.isEmpty()) {
            request.getSession().removeAttribute(CONFIRMATION);
            return reply(HttpStatus.UNAUTHORIZED, STEP_NOT_CONFIRMED, "not_signed_in");
        }
        return ResponseEntity.ok(complete(tx, identity, membership.get(), request, response));
    }

    /**
     * Accepts the invitation of this login through the tenant Owner and completes the login in the
     * tenant that has invited. A refused one is over: the page asks for the link anew.
     */
    private ResponseEntity<LoginStep> acceptInvitation(LoginTransaction tx, IdentityRecord identity,
                                                       HttpServletRequest request, HttpServletResponse response) {
        LoginTransaction.Invitation invitation = tx.invitation();
        InvitationAcceptance.Outcome outcome = invitations.accept(identity, invitation.token());
        if (!outcome.isAccepted()) {
            end(request, INVITATION);
            audit.warn("event=identity.invitation.refused identity={} tenant={} reason={}",
                    identity.id(), invitation.tenantId(), outcome.error());
            return reply(HttpStatus.CONFLICT, STEP_INVITATION_INVALID, outcome.error());
        }
        audit.info("event=identity.invitation.accepted identity={} tenant={}", identity.id(), outcome.tenantId());
        Optional<TenantMembershipRecord> membership = tenants.findMembership(identity.id(), outcome.tenantId())
                .filter(record -> ACTIVE.equals(record.status()) && record.contextId() != null);
        if (membership.isEmpty()) {
            // Accepted, but the new context cannot be read yet; a regular login finds it.
            end(request, INVITATION);
            return ResponseEntity.ok(new LoginStep(STEP_DONE, null, issuer + NEW_CONSOLE_SESSION, null, null));
        }
        return ResponseEntity.ok(complete(tx, identity, membership.get(), request, response));
    }

    /** Login-time discovery (multi-tenant §6.3); the runtime records it in the platform audit before it returns. */
    private List<TenantMembershipRecord> activeMemberships(Long identityId, HttpServletRequest request) {
        DiscoveryContext from = new DiscoveryContext(request.getRemoteAddr(), DiscoveryContext.Purpose.LOGIN, "hosted-login");
        return tenants.getActiveMemberships(identityId, from).stream()
                .filter(membership -> ACTIVE.equals(membership.status()) && membership.contextId() != null)
                .sorted(Comparator.comparing(TenantMembershipRecord::tenantName,
                        Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER)))
                .toList();
    }

    /**
     * Fresh one-time tickets for every active Actor context; no stable contextId leaves the server. The login waits at
     * the choice, or at the step that says that there is none.
     */
    private List<ContextOption> options(LoginTransaction tx, List<TenantMembershipRecord> memberships,
                                        HttpServletRequest request) {
        tx.nextTicketGeneration();
        tx.step(memberships.isEmpty() ? STEP_NO_TENANT : STEP_SELECT_TENANT);
        request.getSession().setAttribute(TRANSACTION, tx);
        return memberships.stream()
                .map(membership -> new ContextOption(tickets.issue(tx, membership.contextId(), membership.tenantId()),
                        membership.tenantName(), membership.tenantCode(), membership.memberType()))
                .toList();
    }

    /** Starts over with another identifier. */
    @PostMapping("/restart")
    public LoginStep restart(HttpServletRequest request, HttpServletResponse response) {
        end(request, TRANSACTION);
        LoginCookie.IDENTIFIER.clear(response);
        return new LoginStep(STEP_IDENTIFY, null, null, null, null);
    }

    /** Ends the login session of the identity protocol surface. */
    @PostMapping("/sign-out")
    public LoginStep signOut(HttpServletRequest request, HttpServletResponse response) {
        HttpSession session = request.getSession(false);
        if (session != null) {
            session.invalidate();
        }
        LoginCookie.IDENTIFIER.clear(response);
        LoginCookie.REQUEST.clear(response);
        contextHolder.clearContext();
        return new LoginStep(STEP_IDENTIFY, null, null, null, null);
    }

    /**
     * The identity that the login is for, if there is one, and whether that is its password and it may sign in. Who
     * confirms who they are is known already, also when their email has gone to somebody else meanwhile.
     */
    private Attempt attempt(LoginTransaction tx, String password) {
        IdentityRecord identity = (tx.confirms() ? identities.findIdentityById(tx.identityId())
                : identities.findIdentityByEmail(tx.identifier())).orElse(null);
        return new Attempt(identity, passwordMatches(identity, password) && ACTIVE.equals(identity.status()));
    }

    private boolean passwordMatches(IdentityRecord identity, String password) {
        if (password == null || password.isEmpty() || password.length() > 1024) {
            return false;
        }
        if (identity == null || identity.passwordHash() == null) {
            // Same hashing work as for a known account, so timing does not reveal existence.
            passwords.verify(password, timingHash());
            return false;
        }
        return passwords.verify(password, identity.passwordHash());
    }

    private String timingHash() {
        String hash = timingHash;
        if (hash == null) {
            hash = passwords.hash(Secrets.randomToken(24));
            timingHash = hash;
        }
        return hash;
    }

    /** The login that this request belongs to: the session's or, before the password, the one its browser keeps. */
    private Optional<LoginTransaction> transaction(HttpServletRequest request) {
        return kept(request, TRANSACTION).or(() -> LoginCookie.IDENTIFIER.read(request)
                .map(HostedLoginController::normalize)
                .map(identifier -> new LoginTransaction(identifier, null, clock.instant(), STEP_PASSWORD)));
    }

    /**
     * What the login session keeps at that place, as long as its time is not over. An older version kept an invitation
     * where the logins are: it is no login, and its link opens it anew.
     */
    private Optional<LoginTransaction> kept(HttpServletRequest request, String place) {
        HttpSession session = request.getSession(false);
        if (session != null && session.getAttribute(place) instanceof LoginTransaction tx && place.equals(placeOf(tx))) {
            if (!tx.startedAt().plus(properties.getLogin().getTransactionTimeout()).isBefore(clock.instant())) {
                return Optional.of(tx);
            }
            session.removeAttribute(place);
        }
        return Optional.empty();
    }

    /** Where the login session keeps it. */
    private static String placeOf(LoginTransaction tx) {
        if (tx.confirms()) {
            return CONFIRMATION;
        }
        return tx.invitation() == null ? TRANSACTION : INVITATION;
    }

    private static void end(HttpServletRequest request, String place) {
        HttpSession session = request.getSession(false);
        if (session != null) {
            session.removeAttribute(place);
        }
    }

    private String currentStep(HttpServletRequest request) {
        return transaction(request).map(LoginTransaction::step).orElse(STEP_IDENTIFY);
    }

    private static String throttleKey(LoginTransaction tx, HttpServletRequest request) {
        return Secrets.sha256(tx.identifier()) + "|" + CallerSource.of(request);
    }

    /** The authorization request to continue, or that path of this origin when there is none. */
    private String continueUrl(HttpServletRequest request, HttpServletResponse response, String otherwise) {
        Optional<String> query = LoginCookie.REQUEST.read(request);
        if (query.isEmpty()) {
            return issuer + otherwise;
        }
        LoginCookie.REQUEST.clear(response);
        return issuer + AUTHORIZE_PATH + "?" + query.get();
    }

    private static String csrf(HttpServletRequest request) {
        return request.getAttribute(CsrfToken.class.getName()) instanceof CsrfToken token ? token.getToken() : null;
    }

    static String normalize(String identifier) {
        if (identifier == null) {
            return null;
        }
        String value = identifier.trim().toLowerCase(Locale.ROOT);
        int at = value.indexOf('@');
        if (value.length() < 3 || value.length() > MAX_IDENTIFIER_LENGTH || at < 1 || at != value.lastIndexOf('@')
                || at == value.length() - 1
                || value.chars().anyMatch(c -> Character.isWhitespace(c) || Character.isISOControl(c))) {
            return null;
        }
        return value;
    }

    private static ResponseEntity<LoginStep> reply(HttpStatus status, String step, String error) {
        return ResponseEntity.status(status).body(new LoginStep(step, null, null, error, null));
    }

    private static InvitationSummary summary(LoginTransaction.Invitation invitation, String inviteeEmail) {
        return new InvitationSummary(invitation.id(), invitation.tenantName(), inviteeEmail, invitation.kind());
    }

    private record Attempt(IdentityRecord identity, boolean right) {
    }

    /** One step of the hosted login as seen by the page. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record LoginStep(String step, String csrfToken, String continueUrl, String error,
                            List<ContextOption> options, InvitationSummary invitation,
                            ConfirmationSummary confirmation) {

        public LoginStep(String step, String csrfToken, String continueUrl, String error, List<ContextOption> options) {
            this(step, csrfToken, continueUrl, error, options, null);
        }

        public LoginStep(String step, String csrfToken, String continueUrl, String error, List<ContextOption> options,
                         InvitationSummary invitation) {
            this(step, csrfToken, continueUrl, error, options, invitation, null);
        }
    }

    /**
     * The invitation a login accepts, as the page shows it: no token, no tenant ID.
     *
     * @param id which invitation it is; the page sends it with every step, for by then another link may be open
     */
    public record InvitationSummary(String id, String tenantName, String inviteeEmail, InvitationKind kind) {
    }

    /**
     * Whose confirmation it is, as the page shows it.
     *
     * @param contextId their membership in the tenant that they are in, which the console's session has as well; the page
     *     sends it with the password, and by then somebody else may be signed in, or the same person to another tenant
     */
    public record ConfirmationSummary(String account, String contextId) {
    }

    public record InvitationRequest(String token) {
        @Override
        public String toString() {
            return "InvitationRequest[token=<redacted>]";
        }
    }

    public record InvitationPasswordRequest(String invitationId, String password) {
        @Override
        public String toString() {
            return "InvitationPasswordRequest[password=<redacted>]";
        }
    }

    public record InvitationTotpRequest(String invitationId, String code) {
        @Override
        public String toString() {
            return "InvitationTotpRequest[code=<redacted>]";
        }
    }

    /** A tenant the identity may enter, offered with a one-time selection ticket. */
    public record ContextOption(String ticket, String tenantName, String tenantCode, String memberType) {
        @Override
        public String toString() {
            return "ContextOption[tenantCode=" + tenantCode + ", memberType=" + memberType + "]";
        }
    }

    public record SelectRequest(String ticket) {
        @Override
        public String toString() {
            return "SelectRequest[ticket=<redacted>]";
        }
    }

    public record IdentifyRequest(String identifier) {
    }

    public record PasswordRequest(String password) {
        @Override
        public String toString() {
            return "PasswordRequest[password=<redacted>]";
        }
    }

    public record ConfirmationRequest(String contextId, String password) {
        @Override
        public String toString() {
            return "ConfirmationRequest[password=<redacted>]";
        }
    }

    public record TotpRequest(String code) {
        @Override
        public String toString() {
            return "TotpRequest[code=<redacted>]";
        }
    }
}
