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
 * The statuses of a member of a tenant, by the names of the multi-tenant blueprint (§5.2). The database allows the
 * same names ({@code chk_member_status}): a row with another one could not be read, and the query that meets it fails.
 * Only an active member gets into the tenant.
 *
 * @author Brix Platform Team
 * @since 3.1.0
 */
public enum MemberStatus {

    /** The member gets into the tenant. */
    ACTIVE,

    /** Invited and not in the tenant yet. Nothing sets it: an invitation is a row of its own (§5.5). */
    INVITED,

    /** Out of use in this tenant; can be put back into use. */
    DISABLED,

    /** Out of the tenant for good: nobody puts them back into use. Nothing sets it yet. */
    REVOKED
}
