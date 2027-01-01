/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

export const PLATFORM_TENANT_ROUTES = Object.freeze({
  /** Staff console behind the BFF (identity-auth §4 `tenant-console`). */
  CONSOLE_HOME: '/tenant',
  /** Who belongs to the tenant (multi-tenant §11.3). */
  MEMBERS: '/tenant/members',
} as const);

/** The tenant owner's endpoints that the staff console calls, below the address of the API. */
export const PLATFORM_TENANT_API = Object.freeze({
  MEMBERS: '/tenant/members',
  MEMBER_INVITATIONS: '/tenant/member-invitations',
} as const);
