/*
 * Copyright 2026 Runtime SDK Authors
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
package io.runtime.sdk.capability;

import java.security.Principal;

import io.runtime.sdk.annotation.Since;

/**
 * The caller of the current request, as the host verified it.
 *
 * <p>The runtime authorizes a call before the handler runs, from the permissions its endpoint declares, and hands the
 * handler the result with the invocation: {@code EndpointInvocation.access()} says which of the declared permissions
 * the caller holds and, for a tenant caller, the data scope of each. A plugin works no permission out itself (root
 * BRX-RS-MANIFEST-022, multi-tenant BRX-TENANT-CONTRACT-007), and nobody authorizes on a role name (super-admin
 * BRX-SA-AUTH-006, multi-tenant T-29).</p>
 *
 * @author Runtime SDK Team
 * @since 3.2.0
 * @see AuthenticatedPrincipal
 */
@Since("3.2.0")
public interface AuthCapability {

    /**
     * Returns the caller.
     *
     * @return the caller, an {@link AuthenticatedPrincipal} on the platform's hosts, or {@code null} when the request
     *         is not authenticated
     */
    Principal getCurrentPrincipal();

    /**
     * Returns whether the caller's token names a permission.
     *
     * <p>A platform administrator's token does. A tenant caller's names none: the runtime takes them from its grant
     * table, and the invocation's {@code access()} has those the endpoint declares (multi-tenant T-30).</p>
     *
     * @param permission permission ID, neither {@code null} nor empty
     * @return whether the token names it
     * @throws IllegalArgumentException when the permission is {@code null} or empty
     */
    boolean hasPermission(String permission);

    /**
     * Returns whether the caller's token names every one of the permissions.
     *
     * @param permissions permission IDs
     * @return whether {@link #hasPermission(String)} holds for all of them
     */
    default boolean hasAllPermissions(String... permissions) {
        for (String permission : permissions) {
            if (!hasPermission(permission)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Returns whether the caller's token names one of the permissions.
     *
     * @param permissions permission IDs
     * @return whether {@link #hasPermission(String)} holds for any of them
     */
    default boolean hasAnyPermission(String... permissions) {
        for (String permission : permissions) {
            if (hasPermission(permission)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Returns whether the request is authenticated.
     *
     * @return whether there is a caller
     */
    default boolean isAuthenticated() {
        return getCurrentPrincipal() != null;
    }

    /**
     * Returns the caller's tenant.
     *
     * @return the tenant, or {@code null} without a caller or for one outside a tenant
     */
    default String getTenantId() {
        return getCurrentPrincipal() instanceof AuthenticatedPrincipal caller ? caller.getTenantId() : null;
    }
}
