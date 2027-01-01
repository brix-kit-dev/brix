/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.tenant.service;

/**
 * What the steps of somebody who is invited set off, a tenant's first owner or a later member. What an invitation is
 * for is read from its record and from nothing else (multi-tenant §5.7 rule 5). Like {@link MemberInvitationService}
 * it is a service of this plugin's own, which its handlers call in the unit of work that the runtime has opened.
 */
public interface InviteeService {

    /**
     * Sends the invitations of somebody who has just set up how they sign in, each with a link of its own: until then
     * only the mail for the setup had gone out. The runtime delivers the identity owner's fact with the scope
     * {@code first-owner-invitee-setup-fanout}, keyed by the address of that identity (multi-tenant §6.4).
     *
     * <p>An invitation that nobody can accept is passed over: one whose time is up, and one to a tenant that is out of
     * use or has its first owner already.</p>
     *
     * @param identityId who has completed the setup
     */
    void sendPendingAfterSetup(long identityId);

    /**
     * Accepts the invitation of a link for whoever has just signed in ({@code BRX-TENANT-ENTRY-005}): a first owner
     * takes the tenant over, a later member joins it in the role that the invitation gives. The codes of a refusal that
     * speak of a first owner are from when nobody else was invited; both kinds have them.
     *
     * @param token the raw token of the link
     * @param identityId who accepts
     */
    AcceptedInvitation accept(String token, long identityId);
}
