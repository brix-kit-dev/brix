/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

import { useCallback, useEffect, useState } from 'react';
import { usePageState, type UsePageStateResult } from '@brix-sdk/runtime-sdk-react';
import type { PageDto } from '../types';

const PAGE_SIZE = 20;

/** A list that the server gives in pages. */
export interface PagedList<Page> {
  readonly loading: boolean;
  /** Shows the page, or what there is instead of it. */
  readonly render: UsePageStateResult<Page>['render'];
  /** Goes to a page, from 1. */
  readonly goTo: (page: number) => void;
  /** Asks for the same page once more. */
  readonly refresh: () => Promise<void>;
}

/**
 * ViewModel of such a list. Of two requests under way, the later one counts.
 *
 * @param list asks for one page, and is the same function from one rendering to the next; `null` asks for nothing
 */
export function usePagedList<Page extends PageDto<unknown>>(
  list: ((page: number, size: number) => Promise<Page>) | null,
): PagedList<Page> {
  const { isLoading, render, run } = usePageState<Page>();
  const [page, setPage] = useState(1);

  const load = useCallback(async (): Promise<void> => {
    if (!list) return;
    const found = await run(() => list(page, PAGE_SIZE));
    // There are fewer than before, and this page is gone: the last one that there is comes instead.
    if (found && found.items.length === 0 && found.total > 0) setPage(Math.ceil(found.total / found.size));
  }, [list, page, run]);
  useEffect(() => {
    void load();
  }, [load]);

  return { loading: isLoading, render, goTo: setPage, refresh: load };
}
