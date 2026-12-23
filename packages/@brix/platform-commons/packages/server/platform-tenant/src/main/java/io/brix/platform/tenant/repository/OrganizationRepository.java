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
package io.brix.platform.tenant.repository;

import io.brix.platform.tenant.entity.Organization;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * Repository for Organization entity operations.
 *
 * <p>The sys_organization table, which has a tenant_id: a query added here names its tenant.
 *
 * @author Brix Platform Team
 * @since 3.1.0
 * @see Organization
 */
public interface OrganizationRepository extends JpaRepository<Organization, Long> {
}
