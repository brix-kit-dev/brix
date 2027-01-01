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
import type { TenantMemberDto, TenantMemberPageDto } from '../types';

export interface TenantMemberRepository {
  /** One page of the members, from 1. It never comes from a cache: somebody may just have joined or left. */
  list(page: number, size: number): Promise<TenantMemberPageDto>;
}

export function createTenantMemberRepository(http: HttpCapability): TenantMemberRepository {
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
  };
}

function member({ memberId, email, memberType, status, joinedAt, self }: TenantMemberDto): TenantMemberDto {
  return { memberId, email, memberType, status, joinedAt, self };
}
