package io.infra.adapter.identity.provider.login;

import java.io.Serial;
import java.io.Serializable;
import java.time.Instant;

import io.infra.adapter.identity.provider.support.Secrets;
import io.runtime.sdk.capability.TenantAccessCapability.InvitationKind;

/**
 * Progress of one hosted login. The login session holds it once the password was right or an
 * invitation link was opened. Before that there is only the identifier that the browser keeps
 * ({@link io.infra.adapter.identity.provider.support.LoginCookie}), and no identity: an unknown
 * account goes through the same steps and fails at the password step (identity-auth
 * {@code BRX-IA-FLOW-001}, IA-7).
 *
 * <p>After the second factor it keeps when and how the identity authenticated, so choosing
 * one of several tenants does not change the authentication event.</p>
 *
 * <p>A login opened from an invitation link also keeps the invitation: its identifier
 * is the invited email, and after both factors the invitation is accepted before the login
 * completes in the tenant of the invitation (identity-auth {@code BRX-IA-ONBOARD-002}). The invitation
 * token stays on the server for the rest of the login; the page only held it until it sent it.</p>
 *
 * <p>Somebody who is signed in and confirms who they are goes through the same steps. Theirs keeps the tenant that they
 * are in, where the login completes again (root {@code BRX-RS-SECURITY-015}).</p>
 *
 * @since 3.2.0
 */
final class LoginTransaction implements Serializable {

    @Serial
    private static final long serialVersionUID = 3L;

    private final String id = Secrets.randomToken(16);
    private final String identifier;
    private final Long identityId;
    private final Instant startedAt;
    private final Invitation invitation;
    private final Confirmation confirmation;
    private String step;
    private Instant authTime;
    private String sid;
    private int ticketGeneration;

    LoginTransaction(String identifier, Long identityId, Instant startedAt, String step) {
        this(identifier, identityId, startedAt, step, null, null);
    }

    private LoginTransaction(String identifier, Long identityId, Instant startedAt, String step, Invitation invitation,
                             Confirmation confirmation) {
        this.identifier = identifier;
        this.identityId = identityId;
        this.startedAt = startedAt;
        this.step = step;
        this.invitation = invitation;
        this.confirmation = confirmation;
    }

    /** The login that accepts an invitation, before its first factor. */
    static LoginTransaction accepting(Invitation invitation, String identifier, Long identityId, Instant startedAt) {
        return new LoginTransaction(identifier, identityId, startedAt, HostedLoginController.STEP_PASSWORD, invitation,
                null);
    }

    /** The one in which somebody who is signed in to a tenant confirms who they are, before its first factor. */
    static LoginTransaction confirming(Confirmation confirmation, String identifier, Long identityId, Instant startedAt) {
        return new LoginTransaction(identifier, identityId, startedAt, HostedLoginController.STEP_PASSWORD, null,
                confirmation);
    }

    /** This login after the right password. */
    LoginTransaction knownAs(Long identity, String next) {
        return new LoginTransaction(identifier, identity, startedAt, next, invitation, confirmation);
    }

    /** Whether somebody who is signed in confirms who they are. */
    boolean confirms() {
        return confirmation != null;
    }

    /** What it is for, in the log. */
    String purpose() {
        return confirms() ? "confirmation" : invitation == null ? "login" : "invitation";
    }

    /** Where somebody confirms who they are, or {@code null} for a login. */
    Confirmation confirmation() {
        return confirmation;
    }

    /** The invitation this login accepts, or {@code null} for a plain login. */
    Invitation invitation() {
        return invitation;
    }

    String id() {
        return id;
    }

    String identifier() {
        return identifier;
    }

    Long identityId() {
        return identityId;
    }

    Instant startedAt() {
        return startedAt;
    }

    String step() {
        return step;
    }

    void step(String step) {
        this.step = step;
    }

    /** Records the completed second factor; the selected context comes later. */
    void authenticated(Instant authTime, String sid) {
        this.authTime = authTime;
        this.sid = sid;
    }

    Instant authTime() {
        return authTime;
    }

    String sid() {
        return sid;
    }

    int ticketGeneration() {
        return ticketGeneration;
    }

    /** Starts a new set of selection tickets; earlier ones stop working. */
    int nextTicketGeneration() {
        return ++ticketGeneration;
    }

    /**
     * Where somebody who is signed in confirms who they are.
     *
     * @param tenantId tenant that they are in
     * @param contextId their membership there, which nobody else has
     */
    record Confirmation(Long tenantId, String contextId) implements Serializable {
    }

    /**
     * An invitation being accepted; the token never leaves the server again.
     *
     * @param token raw token of the invitation link
     * @param tenantId tenant that has invited
     * @param tenantName its name, shown on the page
     * @param kind what accepting it does
     */
    record Invitation(String token, Long tenantId, String tenantName, InvitationKind kind) implements Serializable {

        /** Which invitation it is, for the page that shows it; nobody gets the token back from it. */
        String id() {
            return Secrets.sha256(token);
        }

        @Override
        public String toString() {
            return "Invitation[tenantId=" + tenantId + ", token=<redacted>]";
        }
    }
}
