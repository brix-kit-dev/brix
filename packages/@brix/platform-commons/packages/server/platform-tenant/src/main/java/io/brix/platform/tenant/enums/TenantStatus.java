/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.brix.platform.tenant.enums;

/**
 * The statuses of a tenant, by the names of the multi-tenant blueprint (§1.2). The database allows the same names
 * ({@code chk_tenant_status}): a row with another one could not be read.
 *
 * @author Brix Platform Team
 * @since 3.1.0
 */
public enum TenantStatus {

    /** Created, and waiting for its first owner. Nobody gets in, and it takes no place in the installation's quota. */
    PENDING_ACTIVATION,

    /** In use on trial. Nothing sets it yet. */
    TRIAL,

    /** In use. */
    ACTIVE,

    /** Out of use. Its data stays, and it can be put back into use. */
    DISABLED,

    /** Out of use and put away. Its data stays, and it can be put back into use. Nothing sets it yet. */
    ARCHIVED,

    /** Deleted, with its data still there. Nothing sets it yet; migration V007 made {@code TERMINATED} this. */
    DELETED;

    /**
     * Whether the tenant is in use: its members get in, and it takes a place in the installation's quota.
     *
     * @return {@code true} for a tenant in use, also for one on trial
     */
    public boolean isInUse() {
        return this == ACTIVE || this == TRIAL;
    }

    /**
     * Whether the tenant can be put into use. The database still refuses one that has no active owner.
     *
     * @return {@code true} for a tenant that waits for its first owner, whose acceptance puts it into use, and for one
     *     out of use that is not deleted
     */
    public boolean canBeActivated() {
        return this == PENDING_ACTIVATION || this == DISABLED || this == ARCHIVED;
    }
}
