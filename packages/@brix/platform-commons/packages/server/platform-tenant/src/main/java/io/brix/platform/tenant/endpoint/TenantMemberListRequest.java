/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.tenant.endpoint;

/**
 * The query of the member list, which the runtime has checked against
 * {@code brix://schemas/platform-tenant/tenant-member-list-request/1.0.0} before the handler runs.
 *
 * @param page the page, from 1; 1 when left out
 * @param size members a page; 20 when left out
 */
public record TenantMemberListRequest(Integer page, Integer size) {
}
