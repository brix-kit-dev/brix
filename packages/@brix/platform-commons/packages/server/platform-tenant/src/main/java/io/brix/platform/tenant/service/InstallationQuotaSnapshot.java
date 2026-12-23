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
package io.brix.platform.tenant.service;

import java.time.OffsetDateTime;

/**
 * How many tenants the installation may hold and holds, and whether it takes one more.
 *
 * @param installationId deployment installation ID
 * @param quota maximum active/trial tenants allowed
 * @param used current active/trial tenants counted by the quota row
 * @param licenseStatus current license state summary
 * @param expiresAt license expiry timestamp, or {@code null} for non-expiring open-core mode
 * @param canCreateTenant whether a new active/trial tenant can be admitted
 * @param refusalReason stable reason code when creation is refused, otherwise {@code null}
 * @param updatedAt last quota row update timestamp
 */
public record InstallationQuotaSnapshot(
        String installationId,
        int quota,
        int used,
        String licenseStatus,
        OffsetDateTime expiresAt,
        boolean canCreateTenant,
        String refusalReason,
        OffsetDateTime updatedAt) {
}
