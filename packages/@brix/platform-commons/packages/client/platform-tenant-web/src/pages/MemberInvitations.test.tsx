/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import type { MemberInvitationDto, TenantMemberDto } from '../types';
import { TenantMemberPage } from './TenantMemberPage';
import { lines, press, refused, ui } from './test-ui';

interface Call {
  readonly url: string;
  readonly method: string;
  readonly params?: { readonly page: number; readonly size: number };
  readonly data?: unknown;
  readonly headers: Readonly<Record<string, string>>;
}

const request = vi.hoisted(() => vi.fn());
const caller = vi.hoisted(() => ({ permissions: [] as string[] }));

vi.mock('@brix-sdk/runtime-sdk-react', async (original) => ({
  ...(await original<typeof import('@brix-sdk/runtime-sdk-react')>()),
  useAuth: () => ({ hasPermission: (permission: string) => caller.permissions.includes(permission) }),
  useHttp: () => http,
  useUI: () => ui,
}));

const http = { request };

const MEMBER = ['tenant:profile:read', 'tenant:member:read'];
const ADMIN = [...MEMBER, 'tenant:member:invite'];
const OWNER = [...ADMIN, 'tenant:owner:transfer'];

const somebody: TenantMemberDto = {
  memberId: '7', email: 'owner@example.test', memberType: 'OWNER', status: 'ACTIVE', joinedAt: '2027-01-01T04:00:00Z', self: true,
};
const waiting: MemberInvitationDto = {
  invitationId: '900', email: 'colleague@example.test', role: 'ADMIN', status: 'PENDING',
  createdAt: '2027-01-01T09:40:00Z', expiresAt: '2027-01-08T09:40:00Z',
};

/** What the server has, and what it does with a change. */
let open: readonly MemberInvitationDto[];
let change: (call: Call) => unknown;

const calls = (): Call[] => request.mock.calls.map(([call]) => call as Call);
const changes = (): Call[] => calls().filter((call) => call.method !== 'GET');
const keys = (): string[] => changes().map((call) => call.headers['Idempotency-Key'] ?? 'none');
const dialog = () => within(screen.getByRole('dialog'));
const fill = (label: string, value: string): void => {
  fireEvent.change(dialog().getByLabelText(label), { target: { value } });
};
const pressInDialog = (name: string): void => { fireEvent.click(dialog().getByRole('button', { name })); };

async function openPage(permissions: string[]): Promise<void> {
  caller.permissions = permissions;
  render(<TenantMemberPage />);
  await screen.findByText('owner@example.test');
}

async function inviteDialog(email: string): Promise<void> {
  await openPage(OWNER);
  press('邀请同事');
  fill('邮箱', email);
}

describe('the invitations on the page of the members', () => {
  beforeEach(() => {
    open = [];
    change = () => undefined;
    request.mockImplementation(async (call: Call) => {
      if (call.method !== 'GET') {
        return { data: change(call) };
      }
      if (call.url === '/tenant/members') {
        return { data: { scope: 'TENANT', items: [somebody], page: 1, size: 20, total: 1 } };
      }
      const { page, size } = call.params!;
      return { data: { items: open.slice((page - 1) * size, page * size), page, size, total: open.length } };
    });
  });

  afterEach(() => {
    cleanup();
    vi.resetAllMocks();
  });

  it('sends one, says until when its link works, and shows it among those that wait', async () => {
    change = () => {
      open = [waiting];
      return waiting;
    };
    await openPage(OWNER);
    expect(screen.queryByText('还没接受的邀请'), 'nobody is waited for').toBeNull();

    press('邀请同事');
    fill('邮箱', ' colleague@example.test ');
    fill('角色', 'ADMIN');
    pressInDialog('寄出邀请');

    expect((await dialog().findByRole('alert')).textContent)
      .toMatch(/^邀请已经寄给 colleague@example\.test，里面的链接到 2027\/1\/8 \d\d:40 为止有效。$/);
    expect(changes()).toEqual([{
      url: '/tenant/member-invitations',
      method: 'POST',
      data: { email: 'colleague@example.test', role: 'ADMIN' },
      headers: { 'Idempotency-Key': expect.stringMatching(/^[0-9a-f]{32}$/) },
    }]);

    pressInDialog('关闭');

    expect(screen.queryByRole('dialog')).toBeNull();
    expect(screen.getByText('还没接受的邀请')).toBeTruthy();
    expect(lines(1)).toEqual([
      expect.stringMatching(/^colleague@example\.test \| 管理员 \| 等对方接受 \| 2027\/1\/8 \d\d:40 \| 重发撤销$/),
    ]);
  });

  it('lets an owner give every role, and an administrator all but that of an owner', async () => {
    const roles = () => within(dialog().getByLabelText('角色')).getAllByRole('option')
      .map((option) => option.textContent);

    await openPage(OWNER);
    press('邀请同事');
    expect(roles()).toEqual(['成员', '管理员', '所有者']);
    cleanup();

    await openPage(ADMIN);
    press('邀请同事');
    expect(roles()).toEqual(['成员', '管理员']);
  });

  it('leaves the invitation of an owner to the owners', async () => {
    open = [{ ...waiting, invitationId: '901', email: 'chief@example.test', role: 'OWNER' }, waiting];

    await openPage(ADMIN);

    await screen.findByText('chief@example.test');
    expect(lines(1).map((line) => line.split(' | ')[4])).toEqual(['所有者才能改', '重发撤销']);
  });

  it('offers a plain member nothing of it, and does not even ask for the invitations', async () => {
    open = [waiting];

    await openPage(MEMBER);

    expect(screen.queryByRole('button', { name: '邀请同事' })).toBeNull();
    expect(screen.queryByText('colleague@example.test')).toBeNull();
    expect(calls().map((call) => call.url)).toEqual(['/tenant/members']);
  });

  it.each(['', 'colleague', 'colleague@localhost', 'Colleague <colleague@example.test>'])(
    'sends nothing to "%s", which is no address', async (email) => {
      await inviteDialog(email);

      pressInDialog('寄出邀请');

      expect(dialog().getByText('请填完整的邮箱，比如 name@example.com。')).toBeTruthy();
      expect(changes()).toEqual([]);
    });

  it('sends the same content with the same key when nobody knows what became of it', async () => {
    change = () => { throw refused(0); };
    await inviteDialog('colleague@example.test');

    pressInDialog('寄出邀请');

    expect((await dialog().findByRole('alert')).textContent).toBe('不知道有没有做成。请再按一次，同样的内容不会做两遍。');
    pressInDialog('寄出邀请');
    await waitFor(() => expect(keys()).toHaveLength(2));
    fill('邮箱', 'other@example.test');
    await waitFor(() => pressInDialog('寄出邀请'));
    await waitFor(() => expect(keys()).toHaveLength(3));
    expect(keys()[1]).toBe(keys()[0]);
    expect(keys()[2]).not.toBe(keys()[0]);
  });

  it.each([
    [409, 'platform-tenant.already_member', '这个邮箱的主人已经在成员名单里了。'],
    [409, 'platform-tenant.member_invitation_exists', '这个邮箱已经有一张还没接受的邀请。要再寄一次，请在名单里重发。'],
    [403, 'platform-tenant.owner_only',
      '给所有者的邀请，只有所有者能发、能改。这个邮箱已经有这样一张的话，请找所有者处理。'],
    [503, 'notification.delivery.failed',
      '邮件没有寄出去，所以什么都没有改。请稍后再试。（notification.delivery.failed，追踪号 abc）'],
    [500, 'endpoint.internal_error',
      '不知道有没有做成。请再按一次，同样的内容不会做两遍。（endpoint.internal_error，追踪号 abc）'],
  ])('says in Chinese why not: %i %s', async (status, code, words) => {
    change = () => { throw refused(status, code); };
    await inviteDialog('colleague@example.test');

    pressInDialog('寄出邀请');

    expect((await dialog().findByRole('alert')).textContent).toBe(words);
    expect(dialog().getByLabelText<HTMLInputElement>('邮箱').value).toBe('colleague@example.test');
  });

  it('keeps what the console has said, such as that the session is another one by now', async () => {
    const said = '登录已经换过，这次的改动没有保存。请刷新页面再试。';
    change = () => { throw refused(403, 'BFF_CSRF_REJECTED', said); };
    await inviteDialog('colleague@example.test');

    pressInDialog('寄出邀请');

    expect((await dialog().findByRole('alert')).textContent).toBe(`${said}（BFF_CSRF_REJECTED，追踪号 abc）`);
  });

  it('stays while the server has not answered, and sends nothing twice', async () => {
    change = () => new Promise(() => undefined);
    await inviteDialog('colleague@example.test');

    pressInDialog('寄出邀请');
    pressInDialog('寄出邀请');

    expect(dialog().getByRole<HTMLButtonElement>('button', { name: '取消' }).disabled).toBe(true);
    expect(dialog().queryByRole('button', { name: '关掉窗口' })).toBeNull();
    await waitFor(() => expect(changes()).toHaveLength(1));
  });

  it('sends one again after saying that the earlier link ends', async () => {
    open = [{ ...waiting, status: 'EXPIRED' }];
    change = () => {
      open = [{ ...waiting, expiresAt: '2027-01-09T09:40:00Z' }];
      return open[0];
    };
    await openPage(ADMIN);
    await screen.findByText('链接已过期');

    press('重发');
    expect(dialog().getByText('会给 colleague@example.test 寄一封新邮件，以前寄的链接马上作废。')).toBeTruthy();
    expect(changes()).toEqual([]);
    pressInDialog('重发');

    expect((await dialog().findByRole('alert')).textContent)
      .toMatch(/^邀请已经寄给 colleague@example\.test，里面的链接到 2027\/1\/9 \d\d:40 为止有效。$/);
    expect(changes()).toEqual([{
      url: '/tenant/member-invitations/900/resend', method: 'POST',
      headers: { 'Idempotency-Key': expect.stringMatching(/^[0-9a-f]{32}$/) },
    }]);
    expect(await screen.findByText('等对方接受')).toBeTruthy();
  });

  it('takes one back after saying what it means', async () => {
    open = [waiting];
    change = () => { open = []; };
    await openPage(ADMIN);
    await screen.findByText('等对方接受');

    press('撤销');
    expect(dialog().getByText('寄给 colleague@example.test 的链接马上作废。以后要请对方加入，得重新邀请。')).toBeTruthy();
    pressInDialog('撤销邀请');

    expect((await dialog().findByRole('alert')).textContent).toBe('给 colleague@example.test 的邀请已经撤销。');
    expect(changes()).toEqual([{
      url: '/tenant/member-invitations/900', method: 'DELETE',
      headers: { 'Idempotency-Key': expect.stringMatching(/^[0-9a-f]{32}$/) },
    }]);
    await waitFor(() => expect(screen.queryByText('还没接受的邀请')).toBeNull());
  });

  it('shows what has become of an invitation in the meantime', async () => {
    open = [waiting];
    change = () => {
      open = [];
      throw refused(409, 'platform-tenant.member_invitation_not_pending');
    };
    await openPage(ADMIN);
    await screen.findByText('等对方接受');

    press('撤销');
    pressInDialog('撤销邀请');

    expect((await dialog().findByRole('alert')).textContent).toBe('这张邀请已经被接受，或者已经撤销了。');
    await waitFor(() => expect(screen.queryByText('还没接受的邀请')).toBeNull());
  });

  it('goes through those that wait page by page', async () => {
    open = Array.from({ length: 21 }, (_, index) => ({ ...waiting, invitationId: `${index}`, email: `p${index}@example.test` }));
    await openPage(ADMIN);
    await screen.findByText('p0@example.test');

    press('下一页');

    expect(await screen.findByText('p20@example.test')).toBeTruthy();
    expect(lines(1)).toHaveLength(1);
  });

  it('shows the members when only the invitations cannot be read, and looks for both again', async () => {
    const answers = request.getMockImplementation()!;
    request.mockImplementation(async (call: Call) => {
      if (call.url === '/tenant/member-invitations') throw refused(503, 'persistence.unavailable');
      return answers(call);
    });
    await openPage(ADMIN);

    expect((await screen.findByRole('alert')).textContent)
      .toBe('看不到还没接受的邀请。服务器没有做成。请稍后再试。（persistence.unavailable，追踪号 abc）再试一次');

    open = [waiting];
    request.mockClear();
    request.mockImplementation(answers);
    press('刷新');

    expect(await screen.findByText('colleague@example.test')).toBeTruthy();
    expect(screen.queryByRole('alert')).toBeNull();
    expect(calls().map((call) => call.url).sort()).toEqual(['/tenant/member-invitations', '/tenant/members']);
  });
});
