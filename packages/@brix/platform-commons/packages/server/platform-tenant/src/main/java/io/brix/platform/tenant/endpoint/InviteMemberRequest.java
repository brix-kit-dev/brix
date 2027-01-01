/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.tenant.endpoint;

import io.brix.platform.tenant.enums.TenantMemberType;

/**
 * Whom to invite to the caller's tenant.
 *
 * @param email their plain address
 * @param role what they become
 */
public record InviteMemberRequest(String email, TenantMemberType role) {

    /** Without the address, for whoever logs a request. */
    @Override
    public String toString() {
        return "InviteMemberRequest[email=***, role=" + role + "]";
    }
}
