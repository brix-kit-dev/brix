/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

/** What the tenant owner's endpoints answer, as the pages of the staff console use it. */

/** One page of a list. */
export interface PageDto<Item> {
  readonly items: readonly Item[];
  /** From 1. */
  readonly page: number;
  readonly size: number;
  readonly total: number;
}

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

export interface TenantMemberPageDto extends PageDto<TenantMemberDto> {
  /** Whom the list covers: everybody in the tenant, or only whoever is signed in. */
  readonly scope: 'TENANT' | 'SELF';
}

/** What a member becomes: ADMIN or MEMBER. */
export interface RoleChangeDto {
  readonly memberId: string;
  readonly role: string;
}

/** A member out of use, DISABLED, or back in use, ACTIVE. */
export interface StatusChangeDto {
  readonly memberId: string;
  readonly status: 'ACTIVE' | 'DISABLED';
}

/** An invitation that nobody has accepted yet. Its link is in the mail alone. */
export interface MemberInvitationDto {
  readonly invitationId: string;
  readonly email: string;
  /** What whoever accepts it becomes: OWNER, ADMIN or MEMBER; a newer server may know another role. */
  readonly role: string;
  /** PENDING, or EXPIRED when its link works no more; a newer server may know another status. */
  readonly status: string;
  readonly createdAt: string;
  readonly expiresAt: string;
}

/** Whom to invite, and what they become. */
export interface InviteeDto {
  readonly email: string;
  readonly role: string;
}
