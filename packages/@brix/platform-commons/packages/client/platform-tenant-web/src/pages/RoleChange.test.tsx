/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import type { TenantMemberDto } from '../types';
import { TenantMemberPage } from './TenantMemberPage';
import { lines, refused, ui } from './test-ui';

const request = vi.hoisted(() => vi.fn());
const caller = vi.hoisted(() => ({ permissions: [] as string[] }));

vi.mock('@brix-sdk/runtime-sdk-react', async (original) => ({
  ...(await original<typeof import('@brix-sdk/runtime-sdk-react')>()),
  useAuth: () => ({ hasPermission: (permission: string) => caller.permissions.includes(permission) }),
  useHttp: () => http,
  useUI: () => ui,
}));

const http = { request };

const member = (memberId: string, memberType: string, self = false): TenantMemberDto => ({
  memberId, memberType, self, email: `${memberId}@example.test`, status: 'ACTIVE', joinedAt: '2027-01-01T04:00:00Z',
});

/** What the server has, and what it does with a change. */
let members: TenantMemberDto[];
let change: (call: { url: string; data: { role: string } }) => void;

const changes = () => request.mock.calls.map(([call]) => call).filter((call) => call.method !== 'GET');
const dialog = () => within(screen.getByRole('dialog'));
const pressInDialog = (name: string): void => { fireEvent.click(dialog().getByRole('button', { name })); };
const choose = (role: string): void => {
  fireEvent.change(dialog().getByLabelText('新角色'), { target: { value: role } });
};

async function openDialogFor(row: number): Promise<void> {
  render(<TenantMemberPage />);
  await screen.findByText('1@example.test');
  const rows = within(screen.getByRole('table')).getAllByRole('row').slice(1);
  fireEvent.click(within(rows[row]!).getByRole('button', { name: '改角色' }));
}

describe('another role for a member', () => {
  beforeEach(() => {
    caller.permissions = ['tenant:member:read', 'tenant:member:update-role'];
    members = [member('1', 'OWNER'), member('2', 'ADMIN', true), member('3', 'MEMBER')];
    change = ({ url, data }) => {
      const id = url.split('/')[3];
      members = members.map((one) => (one.memberId === id ? { ...one, memberType: data.role } : one));
    };
    request.mockImplementation(async (call) => {
      if (call.method !== 'GET') {
        return { data: change(call) };
      }
      return { data: { scope: 'TENANT', items: members, page: 1, size: 20, total: members.length } };
    });
  });

  afterEach(() => {
    cleanup();
    vi.resetAllMocks();
  });

  it('is offered for everybody but an owner, and only to whoever may give it', async () => {
    render(<TenantMemberPage />);
    await screen.findByText('1@example.test');
    expect(lines().map((line) => line.split(' | ')[4])).toEqual(['', '改角色', '改角色']);
    cleanup();

    caller.permissions = ['tenant:member:read'];
    render(<TenantMemberPage />);
    await screen.findByText('1@example.test');
    expect(screen.queryByRole('button', { name: '改角色' })).toBeNull();
    expect(screen.queryByText('操作')).toBeNull();
  });

  it('starts with the other one, says what it is for, and shows it on the list', async () => {
    await openDialogFor(2);
    expect(dialog().getByText('3@example.test 现在是成员。改了马上生效，对方不用重新登录。')).toBeTruthy();
    expect(dialog().getByLabelText<HTMLSelectElement>('新角色').value).toBe('ADMIN');
    expect(dialog().getByText('还能看到全部成员，邀请管理员和成员，改他们的角色。')).toBeTruthy();
    expect(within(dialog().getByLabelText('新角色')).getAllByRole('option').map((one) => one.textContent))
      .toEqual(['成员', '管理员']);

    pressInDialog('改角色');

    expect((await dialog().findByRole('alert')).textContent).toBe('3@example.test 现在是管理员。');
    expect(changes()).toEqual([{
      url: '/tenant/members/3/role',
      method: 'PUT',
      data: { role: 'ADMIN' },
      headers: { 'Idempotency-Key': expect.stringMatching(/^[0-9a-f]{32}$/) },
    }]);
    await waitFor(() => expect(lines()[2]).toContain('管理员'));
  });

  it('sends nothing for the role that somebody has', async () => {
    await openDialogFor(2);
    choose('MEMBER');

    pressInDialog('改角色');

    expect(dialog().getByText('3@example.test 现在就是成员，请选另一个。')).toBeTruthy();
    expect(changes()).toEqual([]);
  });

  it('tells somebody who steps down that they cannot take it back', async () => {
    await openDialogFor(1);

    expect(dialog().getByText(/^这是您自己的角色。改成成员以后，您看不到别人，也不能自己改回来/)).toBeTruthy();
    pressInDialog('改角色');

    expect((await dialog().findByRole('alert')).textContent).toBe('您现在是成员。');
  });

  it.each([
    ['platform-tenant.owner_only', 403, '对方现在是所有者，这里改不了所有者的角色。请关上这个窗口，刷新名单。'],
    ['platform-tenant.member_not_found', 404, '找不到这位成员了。请关上这个窗口，刷新名单。'],
    ['endpoint.idempotency_in_progress', 409, '不知道有没有做成。请再按一次，同样的内容不会做两遍。'],
  ])('says why %s', async (code, status, words) => {
    change = () => { throw refused(status, code); };
    await openDialogFor(2);

    pressInDialog('改角色');

    expect((await dialog().findByRole('alert')).textContent).toBe(words);
  });

  it('sends the role that somebody had when a try before may have changed it', async () => {
    change = () => { throw refused(503, 'persistence.unavailable'); };
    await openDialogFor(2);
    pressInDialog('改角色');
    await dialog().findByRole('alert');
    change = () => undefined;
    choose('MEMBER');

    pressInDialog('改角色');

    expect((await dialog().findByText('3@example.test 现在是成员。')).textContent).toBeTruthy();
    expect(changes()[1]).toMatchObject({ url: '/tenant/members/3/role', data: { role: 'MEMBER' } });
  });

  it.each([
    [1, '您的角色可能已经改了。请关上这个窗口，看看名单。'],
    [2, '您没有做这件事的权限。（endpoint.permission_denied，追踪号 abc）'],
  ])('says of a change that may not be made, in row %i, what may be behind it', async (row, words) => {
    change = () => { throw refused(403, 'endpoint.permission_denied'); };
    await openDialogFor(row);

    pressInDialog('改角色');

    expect((await dialog().findByRole('alert')).textContent).toBe(words);
  });

  it('keeps the key of the same change, so that it is made once however often it is sent', async () => {
    change = () => { throw refused(503, 'persistence.unavailable'); };
    await openDialogFor(2);
    for (const times of [1, 2]) {
      pressInDialog('改角色');
      await waitFor(() => expect(changes()).toHaveLength(times));
      await dialog().findByRole('alert');
    }

    const [first, second] = changes();
    expect(second.headers).toEqual(first.headers);
  });
});
