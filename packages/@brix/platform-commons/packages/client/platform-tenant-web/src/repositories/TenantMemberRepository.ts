/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

/**
 * @file TenantMemberRepository — the members of the tenant that whoever is signed in works in (multi-tenant §11.3).
 * The server decides whom it names; only the members of an answer that are named here go on to a page.
 */

import type { HttpCapability } from '@brix-sdk/runtime-sdk-api-web';
import { PLATFORM_TENANT_API } from '../constants';
import type { RoleChangeDto, StatusChangeDto, TenantMemberDto, TenantMemberPageDto } from '../types';

export interface TenantMemberRepository {
  /** One page of the members, from 1. It never comes from a cache: somebody may just have joined or left. */
  list(page: number, size: number): Promise<TenantMemberPageDto>;
  /** Gives a member another role. The server does the same change with the same key once, however often it is sent. */
  changeRole(change: RoleChangeDto, idempotencyKey: string): Promise<void>;
  /** Takes a member out of use, or puts them back into use; the key is as above. */
  changeStatus(change: StatusChangeDto, idempotencyKey: string): Promise<void>;
}

export function createTenantMemberRepository(http: HttpCapability): TenantMemberRepository {
  async function put(memberId: string, what: 'role' | 'status', data: object, idempotencyKey: string): Promise<void> {
    await http.request<void>({
      url: `${PLATFORM_TENANT_API.MEMBERS}/${encodeURIComponent(memberId)}/${what}`,
      method: 'PUT',
      data,
      headers: { 'Idempotency-Key': idempotencyKey },
    });
  }

  return {
    async list(page, size) {
      const { data } = await http.request<TenantMemberPageDto>({
        url: PLATFORM_TENANT_API.MEMBERS,
        method: 'GET',
        params: { page, size },
        headers: { 'Cache-Control': 'no-cache' },
      });
      return {
        scope: data.scope,
        items: data.items.map(member),
        page: data.page,
        size: data.size,
        total: data.total,
      };
    },
    changeRole: ({ memberId, role }, idempotencyKey) => put(memberId, 'role', { role }, idempotencyKey),
    changeStatus: ({ memberId, status }, idempotencyKey) => put(memberId, 'status', { status }, idempotencyKey),
  };
}

function member({ memberId, email, memberType, status, joinedAt, self }: TenantMemberDto): TenantMemberDto {
  return { memberId, email, memberType, status, joinedAt, self };
}
