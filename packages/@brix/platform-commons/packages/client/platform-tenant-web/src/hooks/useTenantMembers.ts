/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

import { useCallback, useEffect, useMemo, useState } from 'react';
import { useHttp, usePageState, type UsePageStateResult } from '@brix-sdk/runtime-sdk-react';
import type { HttpCapability } from '@brix-sdk/runtime-sdk-api-web';
import { createTenantMemberRepository } from '../repositories/TenantMemberRepository';
import type { TenantMemberPageDto } from '../types';

const PAGE_SIZE = 20;

export interface UseTenantMembersResult {
  readonly loading: boolean;
  /** Shows the list, or what there is instead of it. */
  readonly render: UsePageStateResult<TenantMemberPageDto>['render'];
  /** Goes to a page, from 1. */
  readonly goTo: (page: number) => void;
  /** Asks for the same page once more. */
  readonly refresh: () => Promise<void>;
}

/** ViewModel of the member list (multi-tenant §11.3). Of two requests under way, the later one counts. */
export function useTenantMembers(): UseTenantMembersResult {
  const http = useHttp();
  const repository = useMemo(() => createTenantMemberRepository(http as unknown as HttpCapability), [http]);
  const { isLoading, render, run } = usePageState<TenantMemberPageDto>();
  const [page, setPage] = useState(1);

  const load = useCallback(async (): Promise<void> => {
    const found = await run(() => repository.list(page, PAGE_SIZE));
    // There are fewer members than before, and this page is gone: the last one that there is comes instead.
    if (found && found.items.length === 0 && found.total > 0) setPage(Math.ceil(found.total / found.size));
  }, [page, repository, run]);
  useEffect(() => {
    void load();
  }, [load]);

  return { loading: isLoading, render, goTo: setPage, refresh: load };
}
