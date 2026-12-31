/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

/* @vitest-environment jsdom */

import { act, renderHook } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { useCreateSuperAdmin } from './useCreateSuperAdmin';
import { useResetPassword } from './useResetPassword';
import { useRevokeSuperAdmin } from './useRevokeSuperAdmin';

const repository = vi.hoisted(() => ({ create: vi.fn(), resetPassword: vi.fn(), revoke: vi.fn() }));

vi.mock('./useRepositories', () => ({ useRepositories: () => ({ admin: repository }) }));

const WANG = { username: '王医生', email: 'wang@example.test' };
const LOST = { reason: 'lost the phone', confirmation: 'met in person' };
const LEFT = { reason: 'has left' };

/** The key that a call was sent with, its last argument. */
const keyOf = (call: unknown[]): unknown => call[call.length - 1];

describe('what one administrator does to another', () => {
  beforeEach(() => vi.resetAllMocks());

  it('keeps its key when the same is tried again, and takes another one for something else or once it went through', async () => {
    repository.create.mockRejectedValueOnce(new Error('no answer')).mockResolvedValue({ id: '1' });
    const { result } = renderHook(() => useCreateSuperAdmin());
    for (const request of [WANG, WANG, WANG, { ...WANG, email: 'other@example.test' }]) {
      await act(async () => {
        await result.current.create(request).catch(() => undefined);
      });
    }

    const keys = repository.create.mock.calls.map(keyOf);
    expect(keys[0]).toMatch(/^[0-9a-f]{32}$/);
    expect(keys[1]).toBe(keys[0]);
    expect(new Set(keys).size).toBe(3);
  });

  it('tells one administrator from another who is reset or revoked for the same reason', async () => {
    repository.resetPassword.mockRejectedValue(new Error('no answer'));
    repository.revoke.mockRejectedValue(new Error('no answer'));
    const reset = renderHook(() => useResetPassword()).result;
    const revoke = renderHook(() => useRevokeSuperAdmin()).result;
    for (const id of ['41', '42']) {
      await act(async () => {
        await reset.current.reset(id, LOST).catch(() => undefined);
        await revoke.current.revoke(id, LEFT).catch(() => undefined);
      });
    }

    for (const [calls, request] of [[repository.resetPassword.mock.calls, LOST], [repository.revoke.mock.calls, LEFT]]) {
      const [first, second] = calls as unknown[][];
      expect([first.slice(0, 2), second.slice(0, 2)]).toEqual([['41', request], ['42', request]]);
      expect(keyOf(second)).not.toBe(keyOf(first));
    }
  });

  it('says that it is on its way, and how it failed until it is tried again', async () => {
    let answer: (failure: Error) => void = () => undefined;
    repository.revoke.mockReturnValueOnce(new Promise((_resolve, reject) => { answer = reject; }));
    const { result } = renderHook(() => useRevokeSuperAdmin());
    const failed = new Error('HTTP 409: ');
    let sent: Promise<unknown> = Promise.resolve();

    act(() => { sent = result.current.revoke('42', LEFT).catch((failure: unknown) => failure); });
    expect(result.current.loading).toBe(true);
    await act(async () => {
      answer(failed);
      expect(await sent).toBe(failed);
    });
    expect([result.current.loading, result.current.error]).toEqual([false, failed]);

    repository.revoke.mockResolvedValueOnce(undefined);
    await act(async () => { await result.current.revoke('42', LEFT); });
    expect([result.current.loading, result.current.error]).toEqual([false, null]);
  });
});
