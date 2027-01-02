/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.tenant.internal;

import io.runtime.sdk.capability.TenantTarget;

/**
 * Command to take a tenant out of use, or to put it back into use.
 *
 * @param tenantId the tenant
 * @param inUse whether its members get in from now on
 * @param reason why, for the tenant's own audit: one line, without an address or a link
 */
public record ChangeTenantStatusCommand(Long tenantId, boolean inUse, String reason) implements TenantTarget {

    public ChangeTenantStatusCommand {
        CreatePendingTenantCommand.requirePositive(tenantId, "tenantId");
        CreatePendingTenantCommand.requireText(reason, "reason");
    }

    @Override
    public Long targetTenantId() {
        return tenantId;
    }
}
