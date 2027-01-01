/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

/* @vitest-environment jsdom */

import { cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import type { ChangeEventHandler, ReactNode } from 'react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { PLATFORM_ADMIN_ZH_CN } from '../locales/zh-CN';
import type { PlatformMessageDto, PlatformMessageOverviewDto } from '../types';
import { PlatformMessagesPage } from './PlatformMessagesPage';

const hook = vi.hoisted(() => ({
  data: null as unknown, loading: false, error: null as Error | null, query: {}, search: vi.fn(), older: vi.fn(), refresh: vi.fn(),
}));

vi.mock('../hooks/usePlatformMessages', () => ({ usePlatformMessages: () => hook }));
vi.mock('./PlatformMessageDialog', () => ({
  PlatformMessageDialog: ({ messageId }: { messageId: string }) => <div role="dialog">{messageId}</div>,
}));
vi.mock('@brix-sdk/runtime-sdk-react', async () => ({
  useI18n: () => ({ t: (key: string) => PLATFORM_ADMIN_ZH_CN.resources[key] }),
  useTheme: () => ({ tokens: anyToken() }),
  useUI: await import('./test-ui').then(({ shown }) => () => ({
    ...shown,
    Alert: ({ children }: ChildrenProps) => <div role="status">{children}</div>,
    Button: ({ children, onClick, disabled, type = 'button' }: ButtonProps) => (
      <button type={type} onClick={onClick} disabled={disabled}>{children}</button>
    ),
    Input: ({ label, value, onChange, helperText }: InputProps) => (
      <span>{label}<input aria-label={label} value={value} onChange={onChange} />{helperText}</span>
    ),
    Select: ({ label, value, onChange, options }: SelectProps) => (
      <select aria-label={label} value={value} onChange={(event) => onChange(event.target.value)}>
        {options.map((each) => <option key={each.value} value={each.value}>{each.label}</option>)}
      </select>
    ),
  })),
}));

const SENT: PlatformMessageDto = {
  messageId: '7291290e-2f68-40c6-95dd-fe8b84564e7e',
  kind: 'EVENT',
  messageType: 'TenantFirstOwnerAccepted',
  publisher: 'platform-tenant',
  tenantId: '9223372036854775807',
  writtenAt: '2026-12-30T10:26:29Z',
  status: 'SENT',
  sentAt: '2026-12-30T10:26:30Z',
  attempts: 1,
};
const QUIET: PlatformMessageOverviewDto = {
  readAt: '2026-12-30T10:30:00Z',
  backlog: { waiting: 0, unfinished: 0, parkedInOutboxes: 0, parkedAtSubscriptions: 0 },
  subscriptions: [
    { moduleId: 'platform-audit', kind: 'EVENT', messageType: 'IdentityAuditFactRecorded', unfinished: 0, parked: 0 },
  ],
  stopped: [],
  messages: [SENT],
  messageTypes: ['IdentityAuditFactRecorded', 'TenantFirstOwnerAccepted'],
  unread: [],
};

function show(overview: Partial<PlatformMessageOverviewDto> | null, state: Partial<typeof hook> = {}): string {
  Object.assign(hook, { data: overview && { ...QUIET, ...overview }, loading: false, error: null, query: {} }, state);
  render(<PlatformMessagesPage />);
  return document.body.textContent ?? '';
}

const button = (name: string): HTMLButtonElement => screen.getByRole<HTMLButtonElement>('button', { name });

describe('PlatformMessagesPage', () => {
  afterEach(() => {
    cleanup();
    vi.clearAllMocks();
  });

  it('shows the latest messages with every digit of their numbers, and no table of stopped ones while there are none', () => {
    const page = show({ messages: [SENT, { ...SENT, messageId: 'm-2', kind: 'COMMAND', tenantId: undefined, status: 'PARKED' }] });

    expect(page).toContain('9223372036854775807');
    expect(page).toContain('已送出');
    expect(screen.getByText('没发出去', { selector: 'td *' })).toBeTruthy();
    expect(screen.getByText('命令')).toBeTruthy();
    expect(screen.getByText('平台'), 'a message of the platform has no tenant').toBeTruthy();
    expect(page).not.toContain('停下来的消息');
    expect(page).not.toContain('再往前');

    fireEvent.click(button(SENT.messageId));
    expect(screen.getByRole('dialog').textContent).toBe(SENT.messageId);
  });

  it('says of a number that nobody knows now that it is not known: 0 would be good news', () => {
    const page = show({
      backlog: { waiting: 3, waitingSince: '2026-12-30T10:28:00Z', parkedInOutboxes: 1 },
      subscriptions: [{ moduleId: 'platform-audit', kind: 'EVENT', messageType: 'IdentityAuditFactRecorded' }],
    });

    expect(page).toContain('等着发3还没有送到 Kafka，最老的一条等了 2 分钟');
    expect(page).toContain('还没处理完现在读不到');
    expect(page).toContain('没发出去1停着，等人处理');
    expect(page).toContain('处理不了现在读不到');
    expect(within(screen.getAllByRole('table')[0]).getAllByText('现在读不到')).toHaveLength(2);
  });

  it('says at most how many a module has before it', () => {
    expect(show({ backlog: { ...QUIET.backlog, unfinished: 7 } })).toContain('还没处理完最多 7');
  });

  it('names the modules that cannot be read, and does not claim that there are no messages', () => {
    const page = show({ messages: [], unread: ['brix-app-tenant', 'platform-identity'] });

    expect(screen.getByRole('status').textContent).toContain('brix-app-tenant, platform-identity');
    expect(page).toContain('读得到的模块里没有。');
    expect(page).not.toContain('现在没有消息。');
    cleanup();
    expect(show({ messages: [] })).toContain('现在没有消息。');
    cleanup();
    expect(show({ messages: [] }, { query: { status: 'PARKED' } })).toContain('没有这样的消息。');
  });

  it('lists what has stopped; a record that is no message cannot be opened', () => {
    show({
      stopped: [
        { place: 'SUBSCRIPTION', moduleId: 'brix-app-tenant', attempts: 0, since: '2026-12-30T09:00:00Z' },
        {
          place: 'OUTBOX', moduleId: 'platform-tenant', messageId: 'stopped-1', messageType: 'TenantFirstOwnerAccepted',
          reasonCode: 'EVENT_BROKER_REFUSED', attempts: 5, since: '2026-12-30T10:00:00Z',
        },
      ],
    });

    const [, unreadable, refused] = within(screen.getAllByRole('table')[1]).getAllByRole('row');
    expect(unreadable.textContent).toContain('brix-app-tenant 处理不了');
    expect(unreadable.textContent).toContain('读不懂的记录');
    expect(within(unreadable).queryByRole('button')).toBeNull();
    expect(refused.textContent).toContain('platform-tenant 没发出去');
    expect(refused.textContent).toContain('EVENT_BROKER_REFUSED5');
    fireEvent.click(within(refused).getByRole('button'));
    expect(screen.getByRole('dialog').textContent).toBe('stopped-1');
  });

  it('searches when somebody says so and not at every key: each look is a record in the audit log', () => {
    show({});

    fireEvent.change(screen.getByLabelText('类型'), { target: { value: 'TenantFirstOwnerAccepted' } });
    fireEvent.change(screen.getByLabelText('状态'), { target: { value: 'SENT' } });
    fireEvent.change(screen.getByLabelText('编号'), { target: { value: ' 7291290e ' } });
    fireEvent.change(screen.getByLabelText('这个时间以前'), { target: { value: '2026-12-30 19:' } });
    expect(document.body.textContent).toContain('像这样写：2026-12-30 19:26');
    fireEvent.submit(document.querySelector('form')!);
    expect(hook.search, 'what is no time is not asked for').not.toHaveBeenCalled();

    fireEvent.change(screen.getByLabelText('这个时间以前'), { target: { value: '2026-12-30 19:26' } });
    fireEvent.submit(document.querySelector('form')!);
    expect(hook.search.mock.calls).toEqual([[{
      messageType: 'TenantFirstOwnerAccepted', status: 'SENT', messageId: '7291290e',
      writtenBefore: new Date(2026, 11, 30, 19, 26).toISOString(),
    }]]);
  });

  it('leads to older messages and back to the latest, and asks nothing twice while an answer is on its way', () => {
    show({ older: 'platform-tenant:7' }, { query: { status: 'SENT', olderThan: 'platform-tenant:9' } });

    fireEvent.click(button('再往前'));
    expect(hook.older).toHaveBeenCalledTimes(1);
    fireEvent.click(button('回到最新的'));
    expect(hook.search).toHaveBeenCalledWith({ status: 'SENT', olderThan: undefined });
    cleanup();

    show({ older: 'platform-tenant:7' }, { loading: true });
    expect([button('刷新'), button('查找'), button('再往前')].map((each) => each.disabled)).toEqual([true, true, true]);
  });

  it('shows nothing of an earlier answer beside a failure, and says what the failure means', () => {
    const failed = (status: number, errorCode: string) =>
      Object.assign(new Error(`HTTP ${status}: `), { name: 'HttpError', status, response: { errorCode, traceId: 't-1' } });

    const page = show({ backlog: { ...QUIET.backlog, waiting: 41 } }, { error: failed(503, 'platform-admin.audit_write_failed') });
    expect(page).toContain('这次查看没能记进操作审计，所以什么都没有显示。');
    expect(page).not.toMatch(/41|7291290e/);
    cleanup();
    expect(show(null, { error: failed(504, 'persistence.timeout') })).toContain('查得太久，请换个条件。');
    cleanup();
    expect(show(null, { error: failed(403, 'permission.denied') })).toContain('您没有做这件事的权限。 (permission.denied, trace t-1)');
  });
});

interface ChildrenProps {
  children?: ReactNode;
}

interface ButtonProps extends ChildrenProps {
  onClick?: () => void;
  disabled?: boolean;
  type?: 'button' | 'submit';
}

interface InputProps {
  label: string;
  value: string;
  helperText?: string;
  onChange: ChangeEventHandler<HTMLInputElement>;
}

interface SelectProps {
  label: string;
  value: string;
  options: Array<{ value: string; label: string }>;
  onChange: (value: string) => void;
}

/** Design tokens of any depth: the styles do not matter here. */
function anyToken(): unknown {
  return new Proxy(() => '', { get: (_, name) => (name === Symbol.toPrimitive ? () => '' : anyToken()) });
}
