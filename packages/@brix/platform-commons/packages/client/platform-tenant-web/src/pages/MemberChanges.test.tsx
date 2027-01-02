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
let change: (call: { url: string; data: { role?: string; status?: string } }) => void;

const changes = () => request.mock.calls.map(([call]) => call).filter((call) => call.method !== 'GET');
const dialog = () => within(screen.getByRole('dialog'));
const pressInDialog = (name: string): void => { fireEvent.click(dialog().getByRole('button', { name })); };
const choose = (role: string): void => {
  fireEvent.change(dialog().getByLabelText('新角色'), { target: { value: role } });
};

function pressInRow(row: number, name: string): void {
  const rows = within(screen.getByRole('table')).getAllByRole('row').slice(1);
  fireEvent.click(within(rows[row]!).getByRole('button', { name }));
}

async function openDialogFor(row: number, name = '改角色'): Promise<void> {
  render(<TenantMemberPage />);
  await screen.findByText('1@example.test');
  pressInRow(row, name);
}

beforeEach(() => {
  caller.permissions = ['tenant:member:read', 'tenant:member:update-role'];
  members = [member('1', 'OWNER'), member('2', 'ADMIN', true), member('3', 'MEMBER')];
  change = ({ url, data: { role, status } }) => {
    members = members.map((one) => (one.memberId !== url.split('/')[3] ? one : {
      ...one, memberType: role ?? one.memberType, status: status ?? one.status,
    }));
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

describe('another role for a member', () => {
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
    expect(dialog().getByText('还能看到全部成员，邀请、停用管理员和成员，改他们的角色。')).toBeTruthy();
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
    ['platform-tenant.owner_only', 403, '只有所有者才能任命所有者、改所有者。您或对方的角色可能刚刚改了。请关上这个窗口，刷新名单。'],
    ['platform-tenant.caller_changed', 403, '这次没有做：您自己的角色刚刚改了，或者您被停用了。请刷新整个页面。'],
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

describe('an owner', () => {
  const roles = () => within(dialog().getByLabelText('新角色')).getAllByRole('option').map((one) => one.textContent);

  beforeEach(() => {
    caller.permissions = [
      'tenant:member:read', 'tenant:member:update-role', 'tenant:member:disable', 'tenant:owner:transfer',
    ];
    members = [member('1', 'OWNER', true), member('2', 'OWNER'), member('3', 'MEMBER')];
  });

  it('may appoint another one, and change or disable one', async () => {
    await openDialogFor(2);
    expect(lines().map((line) => line.split(' | ')[4])).toEqual(['改角色', '改角色停用', '改角色停用']);
    expect(roles()).toEqual(['成员', '管理员', '所有者']);
    choose('OWNER');
    expect(dialog().getByText('和您一样，什么都能做，也能改您的角色、停用您。')).toBeTruthy();
    pressInDialog('改角色');

    expect((await dialog().findByRole('alert')).textContent).toBe('3@example.test 现在是所有者。');
    expect(changes()[0]).toMatchObject({ url: '/tenant/members/3/role', data: { role: 'OWNER' } });
  });

  it('who steps down hears who can take it back, and is offered the next role first', async () => {
    await openDialogFor(0);

    expect(dialog().getByText(
      '这是您自己的角色。改了以后您就不是所有者了，也不能自己改回来，要请别的所有者帮忙。')).toBeTruthy();
    expect(dialog().getByLabelText<HTMLSelectElement>('新角色').value).toBe('ADMIN');
  });

  it.each(['改角色', '停用'])('hears why the last one stays: %s', async (name) => {
    change = () => { throw refused(409, 'platform-tenant.last_owner_protected'); };
    await openDialogFor(1, name);
    pressInDialog(name);

    expect((await dialog().findByRole('alert')).textContent)
      .toBe('租户里至少要有一位在用的所有者，这是最后一位。请先让另一位在用的成员当所有者；已停用的要先恢复。');
  });
});

describe('a member out of use', () => {
  beforeEach(() => {
    caller.permissions = ['tenant:member:read', 'tenant:member:update-role', 'tenant:member:disable'];
  });

  it('is offered for everybody in use but an owner and oneself, and the way back for whoever is out of use', async () => {
    members = [...members, { ...member('4', 'MEMBER'), status: 'DISABLED' }, { ...member('5', 'MEMBER'), status: 'REVOKED' }];
    const changesOffered = () => lines().map((line) => line.split(' | ')[4]);
    render(<TenantMemberPage />);
    await screen.findByText('1@example.test');
    expect(changesOffered()).toEqual(['', '改角色', '改角色停用', '改角色恢复', '改角色']);
    cleanup();

    caller.permissions = ['tenant:member:read', 'tenant:member:disable'];
    render(<TenantMemberPage />);
    await screen.findByText('1@example.test');
    expect(changesOffered()).toEqual(['', '', '停用', '恢复', '']);
  });

  it('says what happens, does it once, and brings them back', async () => {
    await openDialogFor(2, '停用');
    expect(dialog().getByText(
      '3@example.test 马上进不了这个租户，正在填、还没提交的内容会丢。已经做完的都留着，以后也可以恢复。')).toBeTruthy();
    expect(changes()).toEqual([]);

    pressInDialog('停用');

    expect((await dialog().findByRole('alert')).textContent).toBe('3@example.test 已经停用，进不了这个租户了。');
    expect(changes()).toEqual([{
      url: '/tenant/members/3/status',
      method: 'PUT',
      data: { status: 'DISABLED' },
      headers: { 'Idempotency-Key': expect.stringMatching(/^[0-9a-f]{32}$/) },
    }]);
    await waitFor(() => expect(lines()[2]).toContain('已停用'));

    pressInDialog('关闭');
    pressInRow(2, '恢复');
    expect(dialog().getByText('3@example.test 又能进这个租户，角色还是成员。对方可能要重新登录。')).toBeTruthy();
    pressInDialog('恢复');

    expect((await dialog().findByRole('alert')).textContent).toBe('3@example.test 已经恢复，可以进来了。');
    expect(changes()[1]).toMatchObject({ url: '/tenant/members/3/status', data: { status: 'ACTIVE' } });
    await waitFor(() => expect(lines()[2]).toContain('使用中'));
  });
});
