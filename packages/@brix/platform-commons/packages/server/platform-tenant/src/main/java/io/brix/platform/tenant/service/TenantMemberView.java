/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.tenant.service;

import java.time.OffsetDateTime;

import io.brix.platform.tenant.enums.MemberStatus;
import io.brix.platform.tenant.enums.TenantMemberType;

/**
 * A member of a tenant as its own staff see them.
 *
 * @param memberId the member's id in this tenant
 * @param email the address of their account; {@code null} when there is no account behind the member any more
 * @param memberType their role
 * @param status whether they are in use here
 * @param joinedAt when they joined
 */
public record TenantMemberView(
        long memberId,
        String email,
        TenantMemberType memberType,
        MemberStatus status,
        OffsetDateTime joinedAt) {
}
