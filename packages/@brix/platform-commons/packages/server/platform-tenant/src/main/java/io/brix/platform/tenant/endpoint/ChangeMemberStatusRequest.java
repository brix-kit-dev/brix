/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.tenant.endpoint;

import io.brix.platform.tenant.enums.MemberStatus;

/**
 * A member of the caller's tenant out of use, or back in use.
 *
 * @param memberId the member, whom the path names
 * @param status {@code DISABLED} or {@code ACTIVE}
 */
public record ChangeMemberStatusRequest(long memberId, MemberStatus status) {
}
