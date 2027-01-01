/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.tenant.service;

import io.brix.platform.tenant.enums.TenantMemberType;
import io.runtime.sdk.page.Page;
import io.runtime.sdk.page.PageRequest;
import io.runtime.sdk.plugin.AccessScope;

/**
 * The invitations that a tenant's own staff sends (multi-tenant §5.5, §5.7, §9.8.2). The handlers of the staff
 * console's endpoints call it with what the runtime has verified, in the unit of work it has opened; like
 * {@link TenantMemberService} it is a service of this plugin's own.
 *
 * <p>Each call touches the caller's tenant alone. An invitation of another tenant, or the one of a tenant's first
 * owner, is answered as one that does not exist.</p>
 */
public interface MemberInvitationService {

    /**
     * Returns one page of the invitations that nobody has accepted or revoked, the newest on top, those whose link has
     * expired included. Whoever sees only themselves has none to see.
     *
     * @param tenantId the caller's tenant
     * @param scope how far {@code tenant:member:read} reaches for the caller
     * @param page the page; its sort order is not looked at
     */
    Page<MemberInvitationView> open(long tenantId, AccessScope scope, PageRequest page);

    /**
     * Invites an address and sends it the link, which works for seven days. Whether anybody has an account with that
     * address, or administers the platform, the answer does not tell.
     *
     * @throws TenantMemberException with {@link TenantMemberException.Code#OWNER_ONLY},
     *     {@link TenantMemberException.Code#MEMBER_INVITATION_EXISTS} or
     *     {@link TenantMemberException.Code#ALREADY_MEMBER}
     */
    MemberInvitationView invite(StaffCaller caller, String email, TenantMemberType role);

    /**
     * Sends a new link, which works for seven days from now; the earlier one works no more.
     *
     * @throws TenantMemberException with {@link TenantMemberException.Code#MEMBER_INVITATION_NOT_FOUND},
     *     {@link TenantMemberException.Code#OWNER_ONLY} or
     *     {@link TenantMemberException.Code#MEMBER_INVITATION_NOT_PENDING}
     */
    MemberInvitationView resend(StaffCaller caller, long invitationId);

    /**
     * Ends an invitation, whose link works no more.
     *
     * @throws TenantMemberException as {@link #resend}
     */
    void revoke(StaffCaller caller, long invitationId);
}
