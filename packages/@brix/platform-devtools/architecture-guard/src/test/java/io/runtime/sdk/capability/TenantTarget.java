/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.runtime.sdk.capability;

/** Stand-in for the SDK's mark of a command that names its target tenant, under its real name. */
public interface TenantTarget {

    /**
     * The tenant the command is for.
     *
     * @return the tenant id
     */
    Long targetTenantId();
}
