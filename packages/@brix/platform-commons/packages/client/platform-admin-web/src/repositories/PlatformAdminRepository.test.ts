/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

import { beforeEach, describe, expect, it, vi } from 'vitest';
import type { HttpCapability } from '@brix-sdk/runtime-sdk-api-web';
import { createPlatformAdminRepository } from './PlatformAdminRepository';

const http = {
  request: vi.fn(), get: vi.fn(), post: vi.fn(), put: vi.fn(), delete: vi.fn(), patch: vi.fn(),
};
const repository = createPlatformAdminRepository(http as unknown as HttpCapability);

describe('createPlatformAdminRepository', () => {
  beforeEach(() => vi.resetAllMocks());

  it('reads the administrators with their whole numbers, never from a cache, and hands on nothing else', async () => {
    const admin = {
      adminId: '976369206184382464',
      identityId: '974180454301175808',
      username: '王医生',
      email: 'wang@example.test',
      status: 'ACTIVE',
      identityStatus: 'ACTIVE',
      mfaEnabled: true,
      notes: 'ticket 4711',
      createdAt: '2026-12-31T09:00:00Z',
      lastLoginAt: '2026-12-31T10:00:00Z',
    };
    const page = { page: 0, size: 200, totalElements: 1, totalPages: 1, first: true, last: true };
    http.get.mockResolvedValueOnce(
      { ...page, setupToken: 'must not leak', content: [{ ...admin, passwordHash: 'must not leak' }] });

    await expect(repository.list({ size: 200, sort: 'status,asc' })).resolves.toEqual({ ...page, content: [admin] });
    expect(http.get).toHaveBeenCalledWith(
      '/platform/admins', { size: 200, sort: 'status,asc', headers: { 'Cache-Control': 'no-cache' } });
  });

  it('names each write, so that the backend does a repeated one only once', async () => {
    const added = { id: '976369206184382464', identityId: '974180454301175808', setupLinkSent: true };
    http.request.mockResolvedValueOnce({ status: 200, data: { ...added, setupUrl: 'must not leak' } });
    http.request.mockResolvedValue({ status: 204 });
    const named = { 'Idempotency-Key': 'the-key' };

    await expect(repository.create({ username: '王医生', email: 'wang@example.test' }, 'the-key')).resolves.toEqual(added);
    expect(http.request).toHaveBeenLastCalledWith({
      url: '/platform/admins', method: 'POST', data: { username: '王医生', email: 'wang@example.test' }, headers: named,
    });

    await repository.resetPassword('42', { reason: 'lost the phone', confirmation: 'met in person' }, 'the-key');
    expect(http.request).toHaveBeenLastCalledWith({
      url: '/platform/admins/42/reset-password',
      method: 'POST',
      data: { reason: 'lost the phone', confirmation: 'met in person' },
      headers: named,
    });

    await repository.revoke('42', { reason: 'has left' }, 'the-key');
    expect(http.request).toHaveBeenLastCalledWith({
      url: '/platform/admins/42/revoke', method: 'PATCH', data: { reason: 'has left' }, headers: named,
    });
  });

  it('takes the page of a gateway for no answer', async () => {
    http.request.mockResolvedValue({ status: 200, data: '<html>sign in</html>' });
    http.get.mockResolvedValue('<html>sign in</html>');

    await expect(repository.create({ username: '王医生', email: 'wang@example.test' }, 'the-key')).rejects.toThrow(TypeError);
    await expect(repository.resetPassword('42', { reason: 'lost', confirmation: 'met' }, 'the-key')).rejects.toThrow(TypeError);
    await expect(repository.revoke('42', { reason: 'has left' }, 'the-key')).rejects.toThrow(TypeError);
    await expect(repository.list({ size: 200 })).rejects.toThrow(TypeError);
  });
});
