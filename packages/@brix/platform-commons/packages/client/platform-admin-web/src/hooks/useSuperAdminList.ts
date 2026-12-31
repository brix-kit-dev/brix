/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

import { useCallback, useEffect } from 'react';
import { usePageState } from '@brix-sdk/runtime-sdk-react';
import { useRepositories } from './useRepositories';
import type { Page, PlatformAdminDto } from '../types';

/** As many as the server gives at once, with those who are administrators now before those who were. */
const EVERYBODY = { page: 0, size: 200, sort: 'status,asc' } as const;

export interface UseSuperAdminListResult {
  /** The last answer; it stays while the list is read again. */
  data: Page<PlatformAdminDto> | null;
  loading: boolean;
  error: Error | null;
  refresh: () => Promise<void>;
}

/** Who administers the platform, and who did. */
export function useSuperAdminList(): UseSuperAdminListResult {
  const { admin } = useRepositories();
  const { data, isLoading, error, run } = usePageState<Page<PlatformAdminDto>>();

  const refresh = useCallback(async (): Promise<void> => {
    await run(() => admin.list(EVERYBODY));
  }, [admin, run]);

  useEffect(() => {
    void refresh();
  }, [refresh]);

  return { data, loading: isLoading, error, refresh };
}
