/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

/* @vitest-environment jsdom */

import { StrictMode } from 'react';
import { act, renderHook, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { usePlatformMessage, usePlatformMessages } from './usePlatformMessages';

const mocks = vi.hoisted(() => {
  const message = { overview: vi.fn(), way: vi.fn(), payload: vi.fn() };
  return { message, repositories: { message } };
});

vi.mock('./useRepositories', () => ({ useRepositories: () => mocks.repositories }));

const page = (older?: string) => ({ messages: [], older });

describe('usePlatformMessages', () => {
  afterEach(() => {
    vi.resetAllMocks();
  });

  it('looks once when the page opens, also in strict mode: each look is a record in the audit log', async () => {
    mocks.message.overview.mockResolvedValue(page());

    const { result } = renderHook(() => usePlatformMessages(), { wrapper: StrictMode });

    await waitFor(() => expect(result.current.data).toEqual(page()));
    expect(mocks.message.overview).toHaveBeenCalledTimes(1);
    expect(mocks.message.overview).toHaveBeenCalledWith({});
  });

  it('looks again when somebody asks, with the same query', async () => {
    mocks.message.overview.mockResolvedValue(page());
    const { result } = renderHook(() => usePlatformMessages());
    await waitFor(() => expect(result.current.loading).toBe(false));

    await act(() => result.current.refresh());

    expect(mocks.message.overview.mock.calls).toEqual([[{}], [{}]]);
  });

  it('goes back through older messages with the filters, and to the latest again', async () => {
    mocks.message.overview.mockResolvedValue(page('platform-identity:41'));
    const { result } = renderHook(() => usePlatformMessages());
    await waitFor(() => expect(result.current.loading).toBe(false));

    act(() => result.current.search({ status: 'PARKED' }));
    await waitFor(() => expect(result.current.loading).toBe(false));
    act(() => result.current.older());
    await waitFor(() => expect(mocks.message.overview).toHaveBeenCalledTimes(3));
    await waitFor(() => expect(result.current.loading).toBe(false));
    act(() => result.current.search({ ...result.current.query, olderThan: undefined }));
    await waitFor(() => expect(mocks.message.overview).toHaveBeenCalledTimes(4));

    expect(mocks.message.overview.mock.calls.slice(1)).toEqual([
      [{ status: 'PARKED' }],
      [{ status: 'PARKED', olderThan: 'platform-identity:41' }],
      [{ status: 'PARKED' }],
    ]);
  });
});

describe('usePlatformMessage', () => {
  afterEach(() => {
    vi.resetAllMocks();
  });

  it('follows the message once, and asks for what it says only when somebody wants to see it', async () => {
    const way = { message: { messageId: 'one' }, subscribers: [] };
    const payload = { messageId: 'one', parts: [{ text: '{}' }] };
    mocks.message.way.mockResolvedValue(way);
    mocks.message.payload.mockResolvedValue(payload);

    const { result } = renderHook(() => usePlatformMessage('one'), { wrapper: StrictMode });

    await waitFor(() => expect(result.current.way).toEqual(way));
    expect(mocks.message.way).toHaveBeenCalledTimes(1);
    expect(mocks.message.payload).not.toHaveBeenCalled();

    await act(() => result.current.showPayload());

    expect(result.current.payload).toEqual(payload);
    expect(mocks.message.payload.mock.calls).toEqual([['one']]);
  });
});
