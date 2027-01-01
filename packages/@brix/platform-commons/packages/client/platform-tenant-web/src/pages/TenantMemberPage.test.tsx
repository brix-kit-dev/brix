/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

import { afterEach, describe, expect, it, vi } from 'vitest';
import { cleanup, render, screen, waitFor } from '@testing-library/react';
import type { TenantMemberDto, TenantMemberPageDto } from '../types';
import { TenantMemberPage } from './TenantMemberPage';
import { lines, press, refused, ui } from './test-ui';

const request = vi.hoisted(() => vi.fn());

vi.mock('@brix-sdk/runtime-sdk-react', async (original) => ({
  ...(await original<typeof import('@brix-sdk/runtime-sdk-react')>()),
  useAuth: () => ({ hasPermission: () => false }),
  useHttp: () => http,
  useUI: () => ui,
}));

const http = { request };

const owner: TenantMemberDto = {
  memberId: '7', email: 'owner@example.test', memberType: 'OWNER', status: 'ACTIVE', joinedAt: '2027-01-01T04:00:00Z', self: true,
};
const colleague: TenantMemberDto = {
  memberId: '8', email: 'colleague@example.test', memberType: 'MEMBER', status: 'DISABLED', joinedAt: '2027-01-02T04:00:00Z', self: false,
};
const page = (over: Partial<TenantMemberPageDto> = {}) => ({
  data: { scope: 'TENANT', items: [owner, colleague], page: 1, size: 20, total: 2, ...over },
});

describe('TenantMemberPage', () => {
  afterEach(() => {
    cleanup();
    vi.resetAllMocks();
  });

  it('lists the members in Chinese and says which one is looking', async () => {
    request.mockResolvedValue(page());

    render(<TenantMemberPage />);

    expect(screen.getByRole('progressbar')).toBeTruthy();
    await screen.findByText('owner@example.test');
    expect(lines()).toEqual([
      'owner@example.test 您 | 所有者 | 使用中 | 2027/1/1',
      'colleague@example.test | 成员 | 已停用 | 2027/1/2',
    ]);
    expect(screen.getByText('共 2 人')).toBeTruthy();
    expect(screen.queryByRole('navigation'), 'one page needs no way to another').toBeNull();
    expect(request.mock.calls).toEqual([[{
      url: '/tenant/members', method: 'GET', params: { page: 1, size: 20 }, headers: { 'Cache-Control': 'no-cache' },
    }]]);
  });

  it('tells whoever sees only themselves that there may be others', async () => {
    request.mockResolvedValue(page({ scope: 'SELF', items: [{ ...colleague, status: 'ACTIVE', self: true }], total: 1 }));

    render(<TenantMemberPage />);

    expect(await screen.findByText('这里只列出您自己。要看其他成员，请找租户的所有者或管理员。')).toBeTruthy();
    expect(screen.queryByText('共 1 人')).toBeNull();
  });

  it('goes to the next page', async () => {
    request.mockResolvedValueOnce(page({ total: 21 }))
      .mockResolvedValueOnce(page({ items: [{ ...colleague, memberId: '28', email: 'last@example.test' }], page: 2, total: 21 }));
    render(<TenantMemberPage />);
    await screen.findByRole('navigation', { name: '第 1 页，共 2 页' });

    press('下一页');

    expect(await screen.findByText('last@example.test')).toBeTruthy();
    expect(screen.getByRole('navigation', { name: '第 2 页，共 2 页' })).toBeTruthy();
    expect(request.mock.calls[1]?.[0]).toMatchObject({ params: { page: 2, size: 20 } });
  });

  it('goes to the last page when the one it is on is gone', async () => {
    request.mockResolvedValueOnce(page({ total: 41 })).mockResolvedValueOnce(page({ page: 2, total: 41 }))
      .mockResolvedValueOnce(page({ items: [], page: 2, total: 20 })).mockResolvedValueOnce(page({ total: 20 }));
    render(<TenantMemberPage />);
    press(await screen.findByRole('button', { name: '下一页' }).then(() => '下一页'));
    await screen.findByRole('navigation', { name: '第 2 页，共 3 页' });

    press('刷新');

    expect(await screen.findByText('共 20 人')).toBeTruthy();
    await waitFor(() => expect(lines()).toHaveLength(2));
    expect(request.mock.calls.map(([call]) => call.params.page)).toEqual([1, 2, 2, 1]);
  });

  it('keeps the list while it looks again', async () => {
    request.mockResolvedValueOnce(page()).mockReturnValueOnce(new Promise(() => undefined));
    render(<TenantMemberPage />);
    await screen.findByText('owner@example.test');

    press('刷新');

    await waitFor(() => expect(request).toHaveBeenCalledTimes(2));
    expect(screen.getByText('owner@example.test')).toBeTruthy();
    expect(screen.getByRole<HTMLButtonElement>('button', { name: '刷新' }).disabled).toBe(true);
  });

  it('says in Chinese what went wrong, with what the operators look for, and tries again', async () => {
    request.mockRejectedValueOnce(refused(503, 'persistence.unavailable')).mockResolvedValueOnce(page());
    render(<TenantMemberPage />);

    expect((await screen.findByRole('alert')).textContent)
      .toBe('看不到成员名单。服务器没有做成。请稍后再试。（persistence.unavailable，追踪号 abc）再试一次');
    press('再试一次');

    expect(await screen.findByText('owner@example.test')).toBeTruthy();
    expect(screen.queryByRole('alert')).toBeNull();
  });

  it('shows what it has no word for as it is', async () => {
    request.mockResolvedValue(page({
      items: [{ ...colleague, memberType: 'AUDITOR', status: 'PAUSED', email: undefined }], total: 1,
    }));

    render(<TenantMemberPage />);

    await screen.findByText('AUDITOR');
    expect(lines()).toEqual(['账号已经不在了 | AUDITOR | PAUSED | 2027/1/2']);
  });
});
