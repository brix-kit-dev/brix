/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

/* @vitest-environment jsdom */

import { act, cleanup, configure, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import type { ChangeEventHandler, ReactNode } from 'react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { PLATFORM_ADMIN_ZH_CN } from '../locales/zh-CN';
import type { PlatformAdminDto } from '../types';
import { SuperAdminListPage } from './SuperAdminListPage';

// Nothing here is hidden, and to look whether it is takes most of the time of a query by role.
configure({ defaultHidden: true });

const server = vi.hoisted(() => ({ list: vi.fn(), create: vi.fn(), resetPassword: vi.fn(), revoke: vi.fn() }));
const permissions = vi.hoisted(() => new Set<string>());
const said = vi.hoisted(() => vi.fn());

vi.mock('../hooks/useRepositories', () => {
  const repositories = { admin: server };
  return { useRepositories: () => repositories };
});
vi.mock('@brix-sdk/runtime-sdk-react', async (importOriginal) => ({
  ...(await importOriginal<object>()),
  useAuth: () => ({ user: { id: '100' }, hasPermission: (each: string) => permissions.has(each) }),
  useI18n: () => ({ t: (key: string) => PLATFORM_ADMIN_ZH_CN.resources[key] }),
  useTheme: () => ({ tokens: anyToken() }),
  useUI: await import('./test-ui').then(({ shown }) => () => ({
    ...shown,
    Alert: ({ children, severity }: AlertProps) => <div role={severity === 'error' ? 'alert' : 'note'}>{children}</div>,
    Button: ({ children, onClick, disabled, loading }: ButtonProps) => (
      <button type="button" onClick={onClick} disabled={disabled || loading}>{children}</button>
    ),
    Input: ({ label, value, onChange, helperText, maxLength, disabled }: InputProps) => (
      <p>
        {label}
        <input aria-label={label} value={value} onChange={onChange} maxLength={maxLength} disabled={disabled} />
        {helperText}
      </p>
    ),
    Modal: ({ title, children, footer, onClose, closeOnEscape, showCloseButton }: ModalProps) => (
      <section role="dialog" aria-label={title} onKeyDown={() => { if (closeOnEscape) onClose(); }}>
        {showCloseButton === false ? null : <button type="button" onClick={onClose}>×</button>}{children}{footer}
      </section>
    ),
    message: { success: said },
  })),
}));

const OWN = administrator('1', {
  identityId: '100', username: '我', email: 'me@example.test', lastLoginAt: '2026-12-31T10:00:00Z',
});
const WANG = administrator('2', { username: '王医生', email: 'wang@example.test', notes: '信息科', mfaEnabled: false });
const CLOSED = administrator('3', { username: '李医生', identityStatus: 'DISABLED' });
const GONE = administrator('4', { username: '赵医生', status: 'REVOKED' });

function administrator(adminId: string, more: Partial<PlatformAdminDto>): PlatformAdminDto {
  return {
    adminId,
    identityId: `10${adminId}`,
    username: `管理员 ${adminId}`,
    email: `admin${adminId}@example.test`,
    status: 'ACTIVE',
    identityStatus: 'ACTIVE',
    mfaEnabled: true,
    createdAt: `2026-12-0${adminId}T09:00:00Z`,
    ...more,
  };
}

/** Opens the page as the server answers it. */
async function open(admins: readonly PlatformAdminDto[], more: { totalElements?: number } = {}): Promise<void> {
  server.list.mockResolvedValue({
    content: admins, page: 0, size: 200, totalElements: admins.length, totalPages: 1, first: true, last: true, ...more,
  });
  render(<SuperAdminListPage />);
  await screen.findAllByRole('row');
}

const rows = (): HTMLElement[] => screen.getAllByRole('row').slice(1);
const row = (name: string): HTMLElement => {
  const found = rows().find((each) => each.textContent?.includes(name));
  if (!found) throw new Error(`no row of ${name}`);
  return found;
};
const actions = (name: string): string[] =>
  within(row(name)).queryAllByRole('button').map((each) => each.textContent ?? '');
const dialog = () => within(screen.getByRole('dialog'));
const type = (label: string, text: string): void => {
  fireEvent.change(dialog().getByLabelText(label), { target: { value: text } });
};
const click = async (within_: { getByRole: typeof screen.getByRole }, name: string): Promise<void> => {
  await act(async () => { fireEvent.click(within_.getByRole('button', { name })); });
};
const refusal = (status: number, errorCode: string): Error => Object.assign(
  new Error(`HTTP ${status}: `), { name: 'HttpError', status, response: { errorCode, traceId: 'abc' } });
const NO_ANSWER = Object.assign(new Error('Failed to fetch'), { name: 'HttpError' });
const NOBODY_KNOWS = /^还不知道做成没有。先不要关这张表单，也不要改内容，过一会儿再点一次：不会做两遍。/;
/** What says nothing of whether it has been done; after each of them the same button is right. */
const UNCLEAR: readonly [string, Error, string][] = [
  ['no answer at all', NO_ANSWER, ''],
  ['an answer of somebody else', new TypeError('not the answer of the platform'), ''],
  ['504 endpoint.deadline_exceeded', refusal(504, 'endpoint.deadline_exceeded'), ' (endpoint.deadline_exceeded, trace abc)'],
  ['502 of a gateway', Object.assign(new Error('HTTP 502: Bad Gateway'), { name: 'HttpError', status: 502 }), ' (HTTP 502)'],
  ['409 endpoint.idempotency_in_progress', refusal(409, 'endpoint.idempotency_in_progress'), ''],
  ['409 persistence.lock_timeout', refusal(409, 'persistence.lock_timeout'), ''],
  ['409 persistence.optimistic_lock_conflict', refusal(409, 'persistence.optimistic_lock_conflict'), ''],
];
/** What a call comes to is said when this lets it. */
function held<T>(): { promise: Promise<T>; answer: (value: T) => Promise<void> } {
  let resolve: (value: T) => void = () => undefined;
  const promise = new Promise<T>((done) => { resolve = done; });
  return { promise, answer: (value) => act(async () => { resolve(value); await promise; }) };
}

describe('SuperAdminListPage', () => {
  beforeEach(() => {
    cleanup();
    vi.resetAllMocks();
    permissions.clear();
    for (const each of ['read', 'create', 'revoke', 'reset-password']) {
      permissions.add(`platform:admin:${each}`);
    }
  });

  it('says who can sign in, who still has to set up, who is kept out and who is no administrator any more', async () => {
    await open([OWN, WANG, CLOSED, GONE]);

    expect(row('我（您自己）').textContent).toContain('me@example.test');
    expect(row('我（您自己）').textContent).toContain('正常');
    expect(row('我（您自己）').textContent).toContain(new Date('2026-12-31T10:00:00Z').toLocaleString());
    expect(row('王医生').textContent).toContain('等本人设置');
    expect(row('王医生').textContent).toContain('信息科');
    expect(row('王医生').textContent).toContain('还没有登录过');
    expect(row('李医生').textContent).toContain('账号已停用');
    expect(row('赵医生').textContent).toContain('已撤销');

    cleanup();
    await open([administrator('6', { username: '孙医生', identityStatus: 'LOCKED' })]);
    expect(row('孙医生').textContent).toContain('账号已停用');
  });

  it('asks for everybody it can get, and puts the present administrators first, the one added last on top', async () => {
    await open([GONE, OWN, CLOSED, WANG], { totalElements: 230 });

    expect(server.list).toHaveBeenCalledWith({ page: 0, size: 200, sort: 'status,asc' });
    expect(rows().map((each) => /李医生|王医生|我|赵医生/.exec(each.textContent ?? '')?.[0]))
      .toEqual(['李医生', '王医生', '我', '赵医生']);
    expect(screen.getByText('一共 230 位，这里显示 4 位，在任的排在前面。')).toBeTruthy();
  });

  it('offers to reset or revoke another one, not oneself, and nobody for whom it would come to nothing', async () => {
    await open([OWN, WANG, CLOSED, GONE]);

    expect(actions('我（您自己）')).toEqual([]);
    expect(actions('王医生')).toEqual(['重置', '撤销']);
    // The server resets nobody whom an operator keeps out.
    expect(actions('李医生')).toEqual(['撤销']);
    expect(actions('赵医生')).toEqual([]);
    expect(screen.getByRole('button', { name: '添加管理员' })).toBeTruthy();
  });

  it.each([
    ['read', [], false],
    ['create', [], true],
    ['reset-password', ['重置'], false],
    ['revoke', ['撤销'], false],
  ])('offers nothing that one may not do (%s)', async (permission, buttons, mayAdd) => {
    permissions.clear();
    permissions.add(`platform:admin:${permission}`);
    await open([OWN, WANG]);

    expect(actions('王医生')).toEqual(buttons);
    expect(screen.queryByRole('button', { name: '添加管理员' }) !== null).toBe(mayAdd);
  });

  it('says so when nobody could help the only one who can sign in', async () => {
    await open([OWN, WANG, CLOSED, GONE]);
    expect(screen.getByText(/^现在只有一位管理员能登录/)).toBeTruthy();

    cleanup();
    await open([OWN, administrator('5', {})]);
    expect(screen.queryByText(/^现在只有一位管理员能登录/)).toBeNull();
  });

  it('says that it reads, and what to do when it cannot', async () => {
    server.list.mockReturnValueOnce(new Promise(() => undefined));
    render(<SuperAdminListPage />);
    expect(screen.getByText('正在读……')).toBeTruthy();

    cleanup();
    server.list.mockRejectedValueOnce(refusal(503, 'persistence.unavailable'));
    render(<SuperAdminListPage />);
    expect((await screen.findByRole('alert')).textContent)
      .toBe('服务器没有做成。请稍后再试。 (persistence.unavailable, trace abc)');
  });

  it('shows the last answer that it has asked for, whichever comes last', async () => {
    await open([OWN, WANG]);
    const [early, late] = [held<unknown>(), held<unknown>()];
    server.list.mockReturnValueOnce(early.promise).mockReturnValueOnce(late.promise);
    const all = { page: 0, size: 200, totalElements: 1, totalPages: 1, first: true, last: true };
    await click(screen, '刷新');
    await click(within(row('王医生')), '撤销');
    await click(dialog(), '取消');

    await late.answer({ ...all, content: [OWN] });
    await early.answer({ ...all, content: [OWN, WANG] });
    expect(rows()).toHaveLength(1);
  });

  describe('adding one', () => {
    const openForm = async (): Promise<void> => {
      await open([OWN]);
      await click(screen, '添加管理员');
    };

    it('says what the link does before anybody sends it, and sends none to nobody', async () => {
      await openForm();
      expect(dialog().getByRole('note').textContent).toMatch(/谁先打开这个链接，谁就成为整个平台的管理员/);

      await click(dialog(), '添加，并寄出链接');
      expect(dialog().getByText(/请填姓名/)).toBeTruthy();
      expect(dialog().getByText(/请填一个邮箱地址/)).toBeTruthy();
      type('姓名', '王医生');
      for (const wrong of ['wang', 'wang@', 'a@b.test, c@d.test', '王 <wang@example.test>']) {
        type('邮箱', wrong);
        await click(dialog(), '添加，并寄出链接');
      }
      expect(server.create).not.toHaveBeenCalled();
    });

    it('adds them, says where the link has gone, and shows them in the list', async () => {
      server.create.mockResolvedValue({ id: '2', identityId: '102', setupLinkSent: true });
      await openForm();
      type('姓名', ' 王医生 ');
      type('邮箱', ' wang@example.test ');
      type('备注（选填）', ' ');
      await click(dialog(), '添加，并寄出链接');

      expect(server.create.mock.calls[0][0]).toEqual({ username: '王医生', email: 'wang@example.test' });
      expect(dialog().getByText('已经添加 王医生，链接已经寄往 wang@example.test。')).toBeTruthy();
      expect(document.activeElement?.textContent, 'where the keyboard goes on').toMatch(/^已经添加 王医生/);
      expect(dialog().queryByLabelText('姓名')).toBeNull();
      await click(dialog(), '关闭');
      expect(screen.queryByRole('dialog')).toBeNull();
      expect(server.list).toHaveBeenCalledTimes(2);
    });

    it('keeps what is on its way as it is, and names the address that the link has gone to', async () => {
      const call = held<unknown>();
      server.create.mockReturnValue(call.promise);
      await openForm();
      type('姓名', '王医生');
      type('邮箱', 'wrong@example.test');
      await click(dialog(), '添加，并寄出链接');

      for (const label of ['姓名', '邮箱', '备注（选填）']) {
        expect((dialog().getByLabelText(label) as HTMLInputElement).disabled, label).toBe(true);
      }
      type('邮箱', 'right@example.test');
      await call.answer({ id: '2', identityId: '102', setupLinkSent: true });
      expect(dialog().getByText('已经添加 王医生，链接已经寄往 wrong@example.test。')).toBeTruthy();
    });

    it.each([
      [409, 'platform-identity.email_registered', /^这个邮箱在这里已经有账号了.*刚刚添加的.*看一眼列表.*换一个邮箱。$/],
      // What the operators are asked about names the code and the trace.
      [503, 'platform-identity.notification_provider_missing', /^这台主机还不能寄信.*provider_missing, trace abc\)$/],
      [503, 'platform-identity.setup_base_url_not_configured', /^这台主机还不能寄信.*not_configured, trace abc\)$/],
      [503, 'notification.delivery.failed', /^邮件服务器没有收下这封信，所以什么都没有改.*failed, trace abc\)$/],
      [503, 'notification.delivery.unavailable', /^邮件服务器没有收下这封信，所以什么都没有改.*unavailable, trace abc\)$/],
      [503, 'platform-admin.audit_write_failed', /^可能已经添加好了.*什么都不要改，再点一次/],
      [401, 'auth.step_up_required', /^没有确认是您本人，所以没有做/],
    ])('says what to do after %i %s, and keeps what was typed and its key', async (status, code, words) => {
      server.create.mockRejectedValue(refusal(status, code));
      await openForm();
      type('姓名', '王医生');
      type('邮箱', 'wang@example.test');
      type('备注（选填）', '信息科');
      await click(dialog(), '添加，并寄出链接');
      expect(dialog().getByRole('alert').textContent).toMatch(words);
      expect(document.activeElement?.textContent, 'where the keyboard goes on').toMatch(words);

      await click(dialog(), '添加，并寄出链接');
      const [first, second] = server.create.mock.calls;
      expect(first[0]).toEqual({ username: '王医生', email: 'wang@example.test', notes: '信息科' });
      expect(second).toEqual(first);
      expect(server.list).toHaveBeenCalledTimes(1);
      // They may be there all the same.
      await click(dialog(), '取消');
      expect(server.list).toHaveBeenCalledTimes(2);
    });

    it.each(UNCLEAR)('says after %s that nobody knows, and that the same button is right', async (_, failure, found) => {
      server.create.mockRejectedValue(failure);
      await openForm();
      type('姓名', '王医生');
      type('邮箱', 'wang@example.test');
      await click(dialog(), '添加，并寄出链接');
      const said_ = dialog().getByRole('alert').textContent ?? '';
      expect(said_).toMatch(NOBODY_KNOWS);
      expect(said_.replace(/^.*告诉运维。/, '')).toBe(found);

      await click(dialog(), '添加，并寄出链接');
      expect(server.create.mock.calls[1]).toEqual(server.create.mock.calls[0]);
    });

    it('stays open while the call is on its way, and is sent once', async () => {
      server.create.mockReturnValue(new Promise(() => undefined));
      await openForm();
      type('姓名', '王医生');
      type('邮箱', 'wang@example.test');
      await click(dialog(), '添加，并寄出链接');
      await click(dialog(), '添加，并寄出链接');
      await click(dialog(), '取消');
      fireEvent.keyDown(screen.getByRole('dialog'));

      expect(server.create).toHaveBeenCalledTimes(1);
      expect(screen.getByRole('dialog')).toBeTruthy();
      expect(dialog().queryByRole('button', { name: '×' }), 'a button that would do nothing').toBeNull();
    });

    it('sends nothing when somebody thinks better of it', async () => {
      await openForm();
      await click(dialog(), '取消');
      expect(screen.queryByRole('dialog')).toBeNull();
      expect(server.create).not.toHaveBeenCalled();
    });
  });

  describe('resetting one', () => {
    const openForm = async (): Promise<void> => {
      await open([OWN, WANG]);
      await click(within(row('王医生')), '重置');
    };

    it('says what it does at once, and asks why and how one has made sure of the person', async () => {
      await openForm();
      expect(screen.getByRole('dialog', { name: '重置 王医生' })).toBeTruthy();
      expect(dialog().getByRole('note').textContent)
        .toMatch(/马上生效.*passkey、恢复码和以前寄出的链接全部作废.*wang@example\.test/);

      type('为什么重置', '手机丢了，工单 4711');
      for (const wrong of ['', '  ', 'wang@example.test', 'see https://example.test', '两\u2028行', 'x'.repeat(201)]) {
        type('怎样确认是本人', wrong);
        await click(dialog(), '重置，并寄出链接');
        expect(dialog().getAllByText(/请写一行字，最多 200 个，不能有 @、:\/\/ 和看不见的特殊字符/)).toHaveLength(1);
      }
      expect(server.resetPassword).not.toHaveBeenCalled();
    });

    it('resets them, says where the link has gone, and reads the list again', async () => {
      server.resetPassword.mockResolvedValue(undefined);
      await openForm();
      type('为什么重置', ' 手机丢了，工单 4711 ');
      type('怎样确认是本人', '当面确认');
      await click(dialog(), '重置，并寄出链接');

      expect(server.resetPassword.mock.calls)
        .toEqual([['2', { reason: '手机丢了，工单 4711', confirmation: '当面确认' }, expect.stringMatching(/^[0-9a-f]{32}$/)]]);
      expect(dialog().getByText('已经重置 王医生，新的链接已经寄往 wang@example.test。')).toBeTruthy();
      await click(dialog(), '关闭');
      expect(server.list).toHaveBeenCalledTimes(2);
    });

    it.each([
      ['when the mail did not go out', refusal(503, 'notification.delivery.failed'), /^邮件服务器没有收下这封信，所以什么都没有改/],
      ['when no answer came', NO_ANSWER, NOBODY_KNOWS],
    ])('says what has become of it %s, and keeps the key', async (_, failure, words) => {
      server.resetPassword.mockRejectedValue(failure);
      await openForm();
      type('为什么重置', '手机丢了');
      type('怎样确认是本人', '当面确认');
      await click(dialog(), '重置，并寄出链接');
      expect(dialog().getByRole('alert').textContent).toMatch(words);

      await click(dialog(), '重置，并寄出链接');
      expect(server.resetPassword.mock.calls[1]).toEqual(server.resetPassword.mock.calls[0]);
    });

    it('closes both fields while it is on its way', async () => {
      server.resetPassword.mockReturnValue(new Promise(() => undefined));
      await openForm();
      type('为什么重置', '手机丢了');
      type('怎样确认是本人', '当面确认');
      await click(dialog(), '重置，并寄出链接');
      for (const label of ['为什么重置', '怎样确认是本人']) {
        expect((dialog().getByLabelText(label) as HTMLInputElement).disabled, label).toBe(true);
      }
    });
  });

  describe('revoking one', () => {
    const openForm = async (): Promise<void> => {
      await open([OWN, WANG]);
      await click(within(row('王医生')), '撤销');
    };

    it('says what it does at once, and asks why', async () => {
      await openForm();
      expect(dialog().getByRole('note').textContent).toMatch(/马上生效.*不再是平台管理员.*只能请运维/);
      await click(dialog(), '撤销');
      expect(dialog().getByText(/请写一行字，最多 200 个/)).toBeTruthy();
      expect(server.revoke).not.toHaveBeenCalled();
    });

    it('revokes them, says so, and reads the list again', async () => {
      server.revoke.mockResolvedValue(undefined);
      await openForm();
      type('为什么撤销', '已经离职');
      await click(dialog(), '撤销');

      expect(server.revoke.mock.calls).toEqual([['2', { reason: '已经离职' }, expect.stringMatching(/^[0-9a-f]{32}$/)]]);
      await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
      expect(said).toHaveBeenCalledWith('已经撤销 王医生。');
      expect(server.list).toHaveBeenCalledTimes(2);
    });

    it('stays open and says why it has not been done', async () => {
      server.revoke.mockRejectedValue(refusal(409, 'platform-identity.administrator_not_active'));
      await openForm();
      type('为什么撤销', '已经离职');
      await click(dialog(), '撤销');
      expect(dialog().getByRole('alert').textContent)
        .toBe('按现在的情况做不了。请刷新页面，再看一眼。 (platform-identity.administrator_not_active, trace abc)');
      expect(said).not.toHaveBeenCalled();
    });

    it('does not say that they are revoked while nobody knows, and keeps the key', async () => {
      server.revoke.mockRejectedValue(NO_ANSWER);
      await openForm();
      type('为什么撤销', '已经离职');
      await click(dialog(), '撤销');
      expect(dialog().getByRole('alert').textContent).toMatch(NOBODY_KNOWS);
      expect(said).not.toHaveBeenCalled();

      await click(dialog(), '撤销');
      expect(server.revoke.mock.calls[1]).toEqual(server.revoke.mock.calls[0]);
    });
  });
});

interface ChildrenProps {
  children?: ReactNode;
}

interface AlertProps extends ChildrenProps {
  severity: string;
}

interface ButtonProps extends ChildrenProps {
  onClick?: () => void;
  disabled?: boolean;
  loading?: boolean;
}

interface InputProps {
  label: string;
  value: string;
  onChange: ChangeEventHandler<HTMLInputElement>;
  helperText?: string;
  maxLength?: number;
  disabled?: boolean;
}

interface ModalProps extends ChildrenProps {
  title: string;
  footer: ReactNode;
  onClose: () => void;
  closeOnEscape: boolean;
  showCloseButton?: boolean;
}

/** Any token of the theme, however deep. */
function anyToken(): unknown {
  return new Proxy(() => undefined, {
    get: (_target, name) => (name === Symbol.toPrimitive ? () => '1px' : anyToken()),
  });
}
