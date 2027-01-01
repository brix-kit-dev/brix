/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

import { useMemo } from 'react';
import { useHttp } from '@brix-sdk/runtime-sdk-react';
import type { HttpCapability } from '@brix-sdk/runtime-sdk-api-web';
import { createTenantMemberRepository } from '../repositories/TenantMemberRepository';
import type { TenantMemberPageDto } from '../types';
import { usePagedList, type PagedList } from './usePagedList';

/** ViewModel of the member list (multi-tenant §11.3). */
export function useTenantMembers(): PagedList<TenantMemberPageDto> {
  const http = useHttp();
  const repository = useMemo(() => createTenantMemberRepository(http as unknown as HttpCapability), [http]);
  return usePagedList(repository.list);
}
