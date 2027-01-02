/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.tenant.service;

import io.brix.platform.tenant.enums.MemberStatus;
import io.brix.platform.tenant.enums.TenantMemberType;
import io.runtime.sdk.page.Page;
import io.runtime.sdk.page.PageRequest;
import io.runtime.sdk.plugin.AccessScope;

/**
 * The members of a tenant, for its own staff (multi-tenant §9.8.2). The handlers of the staff console's endpoints call
 * it with the tenant, the scope and the member that the runtime has verified, in the unit of work it has opened.
 * What it refuses is a {@link TenantMemberException}.
 *
 * <p>It is a service of this plugin's own and no platform capability. It is in the host's registry because a handler
 * gets nothing but what its plugin's context gives it. It works in platform-tenant's unit of work alone, so it answers
 * no other plugin. The addresses come from the identity owner, whose contract is not in the registry.</p>
 */
public interface TenantMemberService {

    /**
     * Returns one page of the members that the caller may see, the first who joined on top: everybody in the tenant
     * when the scope covers it, else the caller alone.
     *
     * @param tenantId the caller's tenant
     * @param scope how far {@code tenant:member:read} reaches for the caller
     * @param caller the caller's own member id
     * @param page the page; its sort order is not looked at
     */
    Page<TenantMemberView> list(long tenantId, AccessScope scope, long caller, PageRequest page);

    /**
     * Gives a member another role. What they are signed in with holds the former one and is refused from then on
     * (multi-tenant §8.2). Somebody who has the role already keeps everything as it is. The last owner in use stays one
     * (§5.6).
     *
     * @param caller who does it; only somebody who may appoint owners makes one, or gives an owner another role
     * @param memberId a member of the caller's tenant, the caller included
     * @param role what they become
     */
    void changeRole(StaffCaller caller, long memberId, TenantMemberType role);

    /**
     * Takes a member out of use, which keeps them out of the tenant from their next call on, or puts one back into use
     * with the role that they had. Somebody whose status it is already keeps everything as it is. The last owner in use
     * stays so (§5.6).
     *
     * @param caller who does it; only somebody who may appoint owners does it to one
     * @param memberId a member of the caller's tenant who is in use or out of use
     * @param status {@code DISABLED} or {@code ACTIVE}
     */
    void changeStatus(StaffCaller caller, long memberId, MemberStatus status);
}
