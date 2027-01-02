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

    /** The caller of an endpoint that the runtime has let in by the one permission it declares. */
    static StaffCaller caller(EndpointInvocation<?> invocation) {
        AccessDecision access = invocation.access();
        return new StaffCaller(
            Long.parseLong(invocation.scope().tenantId().orElseThrow()),
            Long.parseLong(access.tenantRefId().orElseThrow()),
            TenantMemberType.valueOf(access.tenantRoleType().orElseThrow()),
            holdsForTheTenant(access, "tenant:owner:transfer"));
    }

    /**
     * The caller of an endpoint about invitations. It declares two permissions, and the runtime lets in whoever holds
     * either: everybody needs the first, and the second decides about invitations of an owner (multi-tenant §9.8.2).
     */
    static StaffCaller inviter(EndpointInvocation<?> invocation) {
        if (!holdsForTheTenant(invocation.access(), "tenant:member:invite")) {
            throw new PlatformTenantEndpointException(Code.MEMBER_INVITE_PERMISSION_REQUIRED);
        }
        return caller(invocation);
    }

    private static boolean holdsForTheTenant(AccessDecision access, String permission) {
        return access.scopeOf(permission).filter(AccessScope.TENANT::equals).isPresent();
    }
}
