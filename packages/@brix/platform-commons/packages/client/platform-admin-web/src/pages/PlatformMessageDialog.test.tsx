/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

/* @vitest-environment jsdom */

import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import type { ReactNode } from 'react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { PLATFORM_ADMIN_PERMISSIONS } from '../constants';
import { showTime } from '../internal/message-time';
import { PLATFORM_ADMIN_ZH_CN } from '../locales/zh-CN';
import type { PlatformMessageDto, PlatformMessagePayloadDto, PlatformMessageWayDto } from '../types';
import { PlatformMessageDialog } from './PlatformMessageDialog';

const mocks = vi.hoisted(() => ({
  granted: [] as string[],
  one: {
    way: null as unknown, loading: false, error: null as Error | null,
    payload: null as unknown, payloadLoading: false, payloadError: null as Error | null, showPayload: vi.fn(),
  },
}));

vi.mock('../hooks/usePlatformMessages', () => ({ usePlatformMessage: () => mocks.one }));
vi.mock('@brix-sdk/runtime-sdk-react', () => ({
  useAuth: () => ({ hasPermission: (permission: string) => mocks.granted.includes(permission) }),
  useI18n: () => ({ t: (key: string) => PLATFORM_ADMIN_ZH_CN.resources[key] }),
  useTheme: () => ({ tokens: anyToken() }),
  useUI: () => ({
    Alert: ({ children }: ChildrenProps) => <div role="alert">{children}</div>,
    Button: ({ children, onClick, disabled }: ChildrenProps & { onClick?: () => void; disabled?: boolean }) => (
      <button type="button" onClick={onClick} disabled={disabled}>{children}</button>
    ),
    Modal: ({ children, title }: ChildrenProps & { title: string }) => <section aria-label={title} role="dialog">{children}</section>,
  }),
}));

const AT = '2026-12-30T10:26:29Z';
const LATER = '2026-12-30T10:26:31Z';
const SENT: PlatformMessageDto = {
  messageId: '7291290e-2f68-40c6-95dd-fe8b84564e7e', kind: 'EVENT', messageType: 'TenantFirstOwnerAccepted',
  publisher: 'platform-tenant', writtenAt: AT, status: 'SENT', sentAt: LATER, attempts: 1,
  traceId: '77ae6d0774738a33b6e077a1671e1229',
};

function show(way: Partial<PlatformMessageWayDto> | null, state: Partial<typeof mocks.one> = {}): string {
  Object.assign(mocks.one, {
    way: way && { message: SENT, subscribers: [], ...way }, loading: false, error: null, payload: null,
    payloadLoading: false, payloadError: null,
  }, state);
  render(<PlatformMessageDialog messageId={SENT.messageId} messageType={SENT.messageType} onClose={vi.fn()} />);
  return document.body.textContent ?? '';
}

describe('PlatformMessageDialog', () => {
  afterEach(() => {
    cleanup();
    vi.clearAllMocks();
    mocks.granted = [];
  });

  it('follows the message from its outbox through Kafka to each module that takes it', () => {
    const page = show({
      subscribers: [
        { moduleId: 'brix-app-tenant', handling: 'PARKED', at: LATER, reasonCode: 'EVENT_HANDLER_FAILED', attempts: 5 },
        { moduleId: 'platform-audit', handling: 'RECORDED', at: LATER, attempts: 0 },
        { moduleId: 'sample', handling: 'NONE', attempts: 0 },
        { moduleId: 'slow', handling: 'UNKNOWN', attempts: 0 },
      ],
    });

    expect(page).toContain(`写进发件表${showTime(AT)}，platform-tenant 写的`);
    expect(page).toContain(`送到 Kafka${showTime(LATER)}`);
    expect(page).toContain(
      `brix-app-tenant 处理${showTime(LATER)} 停下来等人：处理不了（处理程序报错了，EVENT_HANDLER_FAILED），试了 5 次`);
    expect(page).toContain(`platform-audit 处理有处理记录，${showTime(LATER)}`);
    expect(page).toContain('sample 处理还没有处理记录');
    expect(page).toContain('slow 处理现在读不到');
    expect(page).toContain('77ae6d0774738a33b6e077a1671e1229');
  });

  it.each([
    [{ status: 'WAITING', attempts: 0 }, '送到 Kafka等着发'],
    [{ status: 'WAITING', attempts: 2, reasonCode: 'EVENT_BROKER_UNAVAILABLE' },
      '等着发；试过 2 次，上一次没成：EVENT_BROKER_UNAVAILABLE'],
    [{ status: 'WAITING', attempts: 0, reasonCode: 'REPUBLISHED' }, '等着发：运维让它重新发'],
    [{ status: 'PARKED', attempts: 5, stoppedAt: LATER, reasonCode: 'EVENT_BROKER_REFUSED' },
      `${showTime(LATER)} 停下来等人：没发出去（EVENT_BROKER_REFUSED），试了 5 次`],
    [{ status: 'DISCARDED', attempts: 5, stoppedAt: LATER }, `${showTime(LATER)} 被运维丢弃`],
  ] as Array<[Partial<PlatformMessageDto>, string]>)('says how far it came: %j', (how, said) => {
    expect(show({ message: { ...SENT, sentAt: undefined, ...how } })).toContain(said);
  });

  it('says so when no module here takes it, and what became of a command', () => {
    expect(show({})).toContain('这台主机上没有模块订阅');
    cleanup();
    expect(show({ subscribers: [
      { moduleId: 'sample-orders', handling: 'REJECTED', at: LATER, reasonCode: 'orders.already_shipped', attempts: 0 },
    ] })).toContain(`被拒绝（orders.already_shipped），${showTime(LATER)}`);
  });

  it('offers what the message says to nobody without the permission of its own', () => {
    mocks.granted = [PLATFORM_ADMIN_PERMISSIONS.MESSAGE_READ];
    expect(show({})).not.toContain('看内容');
    cleanup();

    mocks.granted.push(PLATFORM_ADMIN_PERMISSIONS.MESSAGE_READ_PAYLOAD);
    show({});
    expect(mocks.one.showPayload, 'opening the message is no look at what it says').not.toHaveBeenCalled();
    fireEvent.click(screen.getByRole('button', { name: '看内容' }));
    expect(mocks.one.showPayload).toHaveBeenCalledTimes(1);
  });

  it('shows what it says as it came, and each value that is left out as such', () => {
    mocks.granted = [PLATFORM_ADMIN_PERMISSIONS.MESSAGE_READ_PAYLOAD];
    const payload: PlatformMessagePayloadDto = {
      messageId: SENT.messageId,
      parts: [
        { text: '{\n  "tenantId": 9223372036854775807,\n  "price": 10.50,\n  "note": "<b>已遮：个人信息</b>",\n  "patientName": ' },
        { masked: 'personal' }, { text: ',\n  "code": ' }, { masked: 'credential' }, { text: ',\n  "x": ' },
        { masked: 'financial' }, { text: '\n}' },
      ],
    };

    show({}, { payload });

    const content = screen.getByTestId('platform-message-content');
    expect(content.textContent).toBe('{\n  "tenantId": 9223372036854775807,\n  "price": 10.50,\n  "note": "<b>已遮：个人信息</b>",\n'
      + '  "patientName": 已遮：个人信息,\n  "code": 已遮：密码、钥匙一类,\n  "x": 已遮：financial\n}');
    expect([...content.querySelectorAll('mark')].map((each) => each.textContent), 'the message itself can say so, too')
      .toEqual(['已遮：个人信息', '已遮：密码、钥匙一类', '已遮：financial']);
    expect(content.querySelector('b')).toBeNull();
  });

  it('says what a failure means, and lets the content be asked for again', () => {
    const failed = (status: number, errorCode: string) =>
      Object.assign(new Error(`HTTP ${status}: `), { name: 'HttpError', status, response: { errorCode } });
    mocks.granted = [PLATFORM_ADMIN_PERMISSIONS.MESSAGE_READ_PAYLOAD];

    expect(show(null, { error: failed(404, 'platform-admin.message_not_found') })).toContain('发件表里没有这条消息。');
    cleanup();
    show({}, { payloadError: failed(503, 'platform-admin.audit_write_failed') });
    expect(screen.getByRole('alert').textContent).toContain('这次查看没能记进操作审计');
    expect(screen.queryByTestId('platform-message-content')).toBeNull();
    expect(screen.getByRole<HTMLButtonElement>('button', { name: '看内容' }).disabled).toBe(false);
  });
});

interface ChildrenProps {
  children?: ReactNode;
}

/** Design tokens of any depth: the styles do not matter here. */
function anyToken(): unknown {
  return new Proxy(() => '', { get: (_, name) => (name === Symbol.toPrimitive ? () => '' : anyToken()) });
}
