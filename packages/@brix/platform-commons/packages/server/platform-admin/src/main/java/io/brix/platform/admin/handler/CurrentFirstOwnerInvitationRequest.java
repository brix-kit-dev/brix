/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.admin.handler;

/**
 * Request to read a tenant's current FIRST_OWNER invitation. The path names the tenant, and its schema lets nothing
 * else come with it (standard-link queue item 39, 39h, D270).
 *
 * @param tenantId the tenant
 * @author Brix Platform Team
 * @since 3.3.0
 */
public record CurrentFirstOwnerInvitationRequest(Long tenantId) {
}
