/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 */
package io.runtime.sdk.capability;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

import io.runtime.sdk.annotation.Since;

/**
 * Tenant access context capability.
 *
 * <p>The identity protocol surface and the token validation read tenant memberships and
 * subject principalships through it; no business plugin sees it (multi-tenant §6.3). Every
 * lookup names the tenant it reads, except the two of this contract that multi-tenant §6.4
 * registers across tenants: the discovery at login, and the invitation of a link.</p>
 *
 * @since 3.2.0
 */
@Since("3.2.0")
public interface TenantAccessCapability {

    /**
     * Lists the identity's memberships at login or at a tenant switch, with where the request came
     * from (multi-tenant §6.3). The runtime records every use in the platform audit before the result
     * is returned and fails the call when it cannot (root BRX-RS-DATA-047). A call with a
     * {@code null} context reaches no tenant and fails with {@code persistence.tenant_scope_required}.
     *
     * @param identityId authenticated identity
     * @param context where the discovery comes from, never {@code null}
     * @return the identity's active memberships, in tenants that are in use
     * @since 3.3.0
     */
    List<TenantMembershipRecord> getActiveMemberships(Long identityId, DiscoveryContext context);

    /**
     * Where a login-time discovery comes from. The runtime masks the address before it stores it.
     *
     * @param sourceAddress client address as the protocol surface received it, or {@code null} when
     *     it could not be read
     * @param purpose why the memberships are listed
     * @param client the protocol surface entry, for example {@code hosted-login} or {@code bff}:
     *     at most 32 lower-case letters, digits and hyphens, a letter first
     * @throws NullPointerException without a purpose or a client
     * @throws IllegalArgumentException when the client has another form
     * @since 3.3.0
     */
    record DiscoveryContext(String sourceAddress, Purpose purpose, String client) {

        private static final Pattern CLIENT = Pattern.compile("[a-z][a-z0-9-]{0,31}");

        public DiscoveryContext {
            Objects.requireNonNull(purpose, "purpose must not be null");
            if (!CLIENT.matcher(Objects.requireNonNull(client, "client must not be null")).matches()) {
                throw new IllegalArgumentException("client is not the name of an entry");
            }
        }

        /** Why the memberships are listed. */
        public enum Purpose {
            /** Choosing the tenant after authentication. */
            LOGIN,
            /** Switching to another tenant of the same identity. */
            SWITCH
        }
    }

    /**
     * Finds the identity's membership in one tenant.
     *
     * @param identityId identity of the member
     * @param tenantId tenant to look in
     * @return the active membership, when there is one in that tenant and the tenant is in use
     */
    Optional<TenantMembershipRecord> findMembership(Long identityId, Long tenantId);

    /**
     * Puts on record, in the audit of a tenant, that one of its staff has confirmed who they are before a sensitive
     * operation (identity-auth {@code BRX-IA-MFA-004}, {@code BRX-IA-AUDIT-001}; multi-tenant §10.1). The identity
     * protocol surface calls it when the proof is complete, and a confirmation that is not on record does not count: an
     * implementation without this method has nobody confirm anything.
     *
     * @param identityId who has confirmed it
     * @param tenantId the tenant that they are signed in to
     * @return their membership; none, and nothing on record, when they do not get into that tenant any more
     * @since 3.4.0
     */
    @Since("3.4.0")
    default Optional<TenantMembershipRecord> recordReverification(Long identityId, Long tenantId) {
        throw new UnsupportedOperationException("This tenant owner keeps no record of a confirmation");
    }

    /**
     * Resolves an Actor context inside its tenant: the token's {@code tid}, or the tenant the
     * login transaction offered with the context.
     *
     * @param tenantId tenant the context belongs to
     * @param contextId stable context id
     * @return the active membership, when the context belongs to that tenant and the tenant is in use. The check of
     *     every access token of staff asks here (multi-tenant §8.1), so a member or a tenant out of use is kept out
     *     from the next call on. Look it up each time: an answer that is kept keeps them in
     * @since 3.3.0
     */
    @Since("3.3.0")
    Optional<TenantMembershipRecord> findMembershipByContext(Long tenantId, String contextId);

    /**
     * Resolves a Subject context inside its tenant, the token's {@code tid}.
     *
     * @param tenantId tenant the context belongs to
     * @param contextId stable context id
     * @return the active principalship, when the context belongs to that tenant and the tenant is in use
     * @since 3.3.0
     */
    @Since("3.3.0")
    Optional<TenantPrincipalRecord> findPrincipalshipByContext(Long tenantId, String contextId);

    /**
     * Finds the FIRST_OWNER invitation of an invitation link for the hosted invitation page of
     * the identity protocol surface (identity-auth {@code BRX-IA-ONBOARD-002}). Only an invitation
     * that can still be accepted is found. Accepting it remains the tenant Owner's acceptance
     * entry (multi-tenant 5.1 §5.7, {@code BRX-TENANT-ENTRY-005}).
     *
     * <p>Owners that do not manage invitations keep this default.</p>
     *
     * @param invitationToken raw token of the invitation link
     * @return the invitation, while it is pending and its tenant awaits activation
     * @since 3.2.0
     * @deprecated since 3.4.0, removed in 4.0.0 (root BRX-RS-CAP-022, CAP-023): Brix does not call it. Use
     *     {@link #findPendingInvitation}, which finds those of later members, too.
     */
    @Deprecated(since = "3.4.0", forRemoval = true)
    default Optional<FirstOwnerInvitationRecord> findPendingFirstOwnerInvitation(String invitationToken) {
        return Optional.empty();
    }

    /**
     * Finds the invitation of a link for the hosted invitation page of the identity protocol surface, a tenant's first
     * owner's or a later member's (multi-tenant §6.4; identity-auth {@code BRX-IA-ONBOARD-002}). It is accepted in the
     * tenant Owner's acceptance entry and nowhere else ({@code BRX-TENANT-ENTRY-005}). An implementation without this
     * method has those of first owners found.
     *
     * @param invitationToken raw token of the invitation link
     * @return the invitation, while it can be accepted: it is open, its time is not up, and its tenant takes somebody in
     * @since 3.4.0
     */
    @Since("3.4.0")
    @SuppressWarnings("removal")
    default Optional<PendingInvitationRecord> findPendingInvitation(String invitationToken) {
        return findPendingFirstOwnerInvitation(invitationToken).map(invitation -> new PendingInvitationRecord(
            invitation.tenantId(), invitation.tenantName(), invitation.inviteeEmail(), InvitationKind.FIRST_OWNER));
    }

    /**
     * An invitation as the hosted invitation page shows it; it carries no token material.
     *
     * @param tenantId the tenant that has invited
     * @param tenantName its name
     * @param inviteeEmail invited email, which the accepting identity must have
     * @param kind what accepting it does
     * @since 3.4.0
     */
    record PendingInvitationRecord(Long tenantId, String tenantName, String inviteeEmail, InvitationKind kind) {
    }

    /**
     * What accepting an invitation does.
     *
     * @since 3.4.0
     */
    enum InvitationKind {
        /** The invitee takes the tenant over, which activates it. */
        FIRST_OWNER,
        /** The invitee joins a tenant that is in use. */
        MEMBER
    }

    /**
     * A FIRST_OWNER invitation as the hosted invitation page shows it; it carries no token
     * material.
     *
     * @param tenantId tenant to be taken over
     * @param tenantName its name
     * @param inviteeEmail invited email, which the accepting identity must have
     * @param expiresAt when the invitation expires
     * @since 3.2.0
     * @deprecated since 3.4.0, removed in 4.0.0 with {@link #findPendingFirstOwnerInvitation}: use
     *     {@link PendingInvitationRecord}
     */
    @Deprecated(since = "3.4.0", forRemoval = true)
    record FirstOwnerInvitationRecord(
            Long tenantId,
            String tenantName,
            String inviteeEmail,
            java.time.Instant expiresAt
    ) {
    }

    record TenantMembershipRecord(
            Long memberId,
            Long tenantId,
            String tenantCode,
            String tenantName,
            Long identityId,
            String memberType,
            String status,
            java.time.Instant joinedAt,
            String contextId,
            long authzVersion
    ) {
    }

    record TenantPrincipalRecord(
            Long principalId,
            Long tenantId,
            String tenantCode,
            String tenantName,
            Long identityId,
            String principalType,
            String displayName,
            String status,
            java.time.Instant lastAccessAt,
            String contextId,
            long authzVersion
    ) {
    }
}
