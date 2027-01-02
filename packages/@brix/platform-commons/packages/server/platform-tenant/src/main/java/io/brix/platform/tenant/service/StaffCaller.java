/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.tenant.service;

import io.brix.platform.tenant.enums.TenantMemberType;

/**
 * The staff member who asks for a change in their own tenant, as the runtime has verified them.
 *
 * @param tenantId their tenant, the only one in which the change is made
 * @param memberId their member id there, which the tenant's audit log keeps
 * @param role the role by which the runtime has let them in
 * @param mayAppointOwners whether they hold {@code tenant:owner:transfer}, without which nobody gives the role of an
 *     owner, changes an owner or touches an invitation that makes one (multi-tenant §9.8.2)
 */
public record StaffCaller(long tenantId, long memberId, TenantMemberType role, boolean mayAppointOwners) {
}
