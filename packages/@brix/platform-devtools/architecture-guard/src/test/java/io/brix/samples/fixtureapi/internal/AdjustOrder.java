/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.samples.fixtureapi.internal;

import io.runtime.sdk.capability.TenantTarget;

/**
 * An internal contract's command that names its target tenant.
 *
 * @param tenantId the tenant
 * @param orderId the order
 * @param delta the change in quantity
 */
public record AdjustOrder(Long tenantId, long orderId, int delta) implements TenantTarget {

    @Override
    public Long targetTenantId() {
        return tenantId;
    }
}
