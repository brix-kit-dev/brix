/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.tenant.endpoint;

import io.brix.platform.tenant.endpoint.PlatformTenantEndpointException.Code;
import io.brix.platform.tenant.enums.TenantMemberType;
import io.brix.platform.tenant.service.StaffCaller;
import io.runtime.sdk.plugin.AccessDecision;
import io.runtime.sdk.plugin.AccessScope;
import io.runtime.sdk.plugin.EndpointInvocation;

/** Who calls an endpoint of the staff console that changes something, from the runtime's decision. */
final class StaffCalls {

    private StaffCalls() {
    }

    /** The caller of an endpoint about invitations. */
    static StaffCaller inviter(EndpointInvocation<?> invocation) {
        return caller(invocation, "tenant:member:invite", Code.MEMBER_INVITE_PERMISSION_REQUIRED);
    }

    /** The caller of an endpoint that changes a member, for which everybody needs this permission. */
    static StaffCaller changer(EndpointInvocation<?> invocation, String needed) {
        return caller(invocation, needed, Code.MEMBER_CHANGE_PERMISSION_REQUIRED);
    }

    /**
     * These endpoints declare two permissions, and the runtime lets in whoever holds either: everybody needs the first,
     * and the second decides about owners and invitations of one (multi-tenant §9.8.2).
     */
    private static StaffCaller caller(EndpointInvocation<?> invocation, String needed, Code refusal) {
        AccessDecision access = invocation.access();
        if (!holdsForTheTenant(access, needed)) {
            throw new PlatformTenantEndpointException(refusal);
        }
        return new StaffCaller(
            Long.parseLong(invocation.scope().tenantId().orElseThrow()),
            Long.parseLong(access.tenantRefId().orElseThrow()),
            TenantMemberType.valueOf(access.tenantRoleType().orElseThrow()),
            holdsForTheTenant(access, "tenant:owner:transfer"));
    }

    private static boolean holdsForTheTenant(AccessDecision access, String permission) {
        return access.scopeOf(permission).filter(AccessScope.TENANT::equals).isPresent();
    }
}
