/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.admin.handler;

/**
 * Request to take a tenant out of use, or to put it back into use.
 *
 * @param tenantId the tenant, from the path
 * @param status {@code DISABLED} or {@code ACTIVE}
 * @param reason why
 * @since 3.4.0
 */
public record ChangeTenantStatusRequest(Long tenantId, String status, String reason) {
}
