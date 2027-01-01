/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.tenant.service;

import io.brix.platform.tenant.enums.TenantStatus;

/**
 * What the acceptance of an invitation has made: a member with their profile.
 *
 * @param tenantStatus the tenant's status afterwards: a first owner's acceptance activates it
 */
public record AcceptedInvitation(long tenantId, long memberId, long profileId, TenantStatus tenantStatus) {
}
