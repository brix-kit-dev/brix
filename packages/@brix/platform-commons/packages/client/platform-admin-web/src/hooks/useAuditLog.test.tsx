/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

/* @vitest-environment jsdom */

import { renderHook, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { useAuditLog } from './useAuditLog';

const mocks = vi.hoisted(() => ({
  query: vi.fn(),
  repositories: null as null | { audit: { query: (q: unknown) => Promise<unknown> } },
}));

vi.mock('./useRepositories', () => ({
  useRepositories: () => {
    mocks.repositories ??= { audit: { query: mocks.query } };
    return mocks.repositories;
  },
}));

describe('useAuditLog', () => {
  afterEach(() => {
    vi.clearAllMocks();
  });

  it('asks for a page and leaves the order to the server, which gives the newest first', async () => {
    const page = { content: [], page: 0, size: 50, totalElements: 0, totalPages: 0, first: true, last: true };
    mocks.query.mockResolvedValue(page);

    const { result } = renderHook(() => useAuditLog());

    await waitFor(() => expect(result.current.data).toEqual(page));
    expect(mocks.query).toHaveBeenCalledWith({ page: 0, size: 50 });
  });
});
