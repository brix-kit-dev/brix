/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

import { useMemo } from 'react';
import { useHttp } from '@brix-sdk/runtime-sdk-react';
import type { HttpCapability } from '@brix-sdk/runtime-sdk-api-web';
import { createTenantMemberRepository } from '../repositories/TenantMemberRepository';
import type { RoleChangeDto, StatusChangeDto, TenantMemberPageDto } from '../types';
import { useKeyedWrite, type KeyedWrite } from './useKeyedWrite';
import { usePagedList, type PagedList } from './usePagedList';

/** ViewModels of the member list (multi-tenant §11.3). */

function useMemberRepository() {
  const http = useHttp();
  return useMemo(() => createTenantMemberRepository(http as unknown as HttpCapability), [http]);
}

export function useTenantMembers(): PagedList<TenantMemberPageDto> {
  return usePagedList(useMemberRepository().list);
}

export function useRoleChange(): KeyedWrite<RoleChangeDto, void> {
  return useKeyedWrite(useMemberRepository().changeRole);
}

export function useStatusChange(): KeyedWrite<StatusChangeDto, void> {
  return useKeyedWrite(useMemberRepository().changeStatus);
}
