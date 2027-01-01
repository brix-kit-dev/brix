/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

/** What the tenant owner's endpoints answer, as the pages of the staff console use it. */

export interface TenantMemberDto {
  readonly memberId: string;
  /** Left out when there is no account behind the member any more. */
  readonly email?: string;
  /** OWNER, ADMIN or MEMBER; a newer server may know another role. */
  readonly memberType: string;
  /** ACTIVE, INVITED, DISABLED or REVOKED; a newer server may know another status. */
  readonly status: string;
  readonly joinedAt: string;
  /** Whether this is whoever is signed in. */
  readonly self: boolean;
}

export interface TenantMemberPageDto {
  /** Whom the list covers: everybody in the tenant, or only whoever is signed in. */
  readonly scope: 'TENANT' | 'SELF';
  readonly items: readonly TenantMemberDto[];
  /** From 1. */
  readonly page: number;
  readonly size: number;
  readonly total: number;
}
