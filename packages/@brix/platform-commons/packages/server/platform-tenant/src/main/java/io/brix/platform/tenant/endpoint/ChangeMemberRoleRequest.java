/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.tenant.endpoint;

import io.brix.platform.tenant.enums.TenantMemberType;

/**
 * Another role for a member of the caller's tenant.
 *
 * @param memberId the member, whom the path names
 * @param role what they become
 */
public record ChangeMemberRoleRequest(long memberId, TenantMemberType role) {
}
