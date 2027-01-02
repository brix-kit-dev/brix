/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

/* @vitest-environment jsdom */

import { act, cleanup, configure, fireEvent, render, screen, within } from '@testing-library/react';
import type { ChangeEventHandler, ReactNode } from 'react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { PLATFORM_ADMIN_ZH_CN } from '../locales/zh-CN';
import type { PlatformTenantDto } from '../types';
import { PlatformTenantListPage } from './PlatformTenantListPage';

// Nothing here is hidden, and to look whether it is takes most of the time of a query by role.
configure({ defaultHidden: true });

const tenants = vi.hoisted(() => ({ list: vi.fn(), updateStatus: vi.fn() }));
const license = vi.hoisted(() => ({ getInstallationQuota: vi.fn() }));
const permissions = vi.hoisted(() => new Set<string>());
const said = vi.hoisted(() => vi.fn());

vi.mock('../hooks/useRepositories', () => {
  const repositories = { tenant: tenants, license };
  return { useRepositories: () => repositories };
});
vi.mock('@brix-sdk/runtime-sdk-react', async (importOriginal) => ({
  ...(await importOriginal<object>()),
  useAuth: () => ({ hasPermission: (each: string) => permissions.has(each) }),
  useI18n: () => ({ t: (key: string) => PLATFORM_ADMIN_ZH_CN.resources[key] ?? key }),
  useTheme: () => ({ tokens: anyToken() }),
  useUI: await import('./test-ui').then(({ shown }) => () => ({
    ...shown,
    Alert: ({ children, severity }: { children?: ReactNode; severity?: string }) => (
      <div role={severity === 'error' ? 'alert' : 'note'}>{children}</div>
    ),
    Button: ({ children, onClick, disabled, loading }: ButtonProps) => (
      <button type="button" onClick={onClick} disabled={disabled || loading}>{children}</button>
    ),
    Icon: () => null,
    Input: ({ label, value, onChange, helperText }: InputProps) => (
      <p><input aria-label={label} value={value} onChange={onChange} />{helperText}</p>
    ),
    Modal: ({ open, title, children, footer }: ModalProps) => (
      open ? <section role="dialog" aria-label={title}>{children}{footer}</section> : null
    ),
    Select: () => null,
    message: { success: said },
  })),
}));

const ACME = tenant('1', 'Acme', 'ACTIVE');
const CLOSED = tenant('2', '旧诊所', 'DISABLED');
const WAITS = tenant('3', '新诊所', 'PENDING_ACTIVATION');

function tenant(id: string, name: string, status: PlatformTenantDto['status']): PlatformTenantDto {
  return {
    id, code: `t-${id}`, name, status, createdAt: '2027-01-01T00:00:00Z', updatedAt: '2027-01-01T00:00:00Z',
    ownerIdentityId: null, quotaUsed: null, quotaLimit: null, licenseStatus: null, defaultLocale: null,
    defaultTimezone: null, defaultTheme: null,
  };
}

const row = (name: string): HTMLElement => {
  const found = screen.getAllByRole('row').find((each) => each.textContent?.includes(name));
  if (!found) throw new Error(`no row of ${name}`);
  return found;
};
const buttons = (name: string): string[] =>
  within(row(name)).queryAllByRole('button').map((each) => each.textContent ?? '');
const dialog = () => within(screen.getByRole('dialog'));
const press = async (where: { getByRole: typeof screen.getByRole }, name: string): Promise<void> => {
  await act(async () => { fireEvent.click(where.getByRole('button', { name })); });
};
const write = (label: string, text: string): void => {
  fireEvent.change(dialog().getByLabelText(label), { target: { value: text } });
};
const refusal = (status: number, errorCode: string): Error => Object.assign(
  new Error(`HTTP ${status}: `), { name: 'HttpError', status, response: { errorCode, traceId: 'abc' } });

describe('a tenant goes out of use and comes back', () => {
  beforeEach(async () => {
    cleanup();
    vi.resetAllMocks();
    permissions.clear();
    permissions.add('platform:tenant:read').add('platform:tenant:update-status');
    tenants.list.mockResolvedValue({
      content: [ACME, CLOSED, WAITS], page: 0, size: 20, totalElements: 3, totalPages: 1, first: true, last: true,
    });
    license.getInstallationQuota.mockResolvedValue({ installationId: 'default', quota: 2, used: 1 });
  });

  async function open(): Promise<void> {
    render(<PlatformTenantListPage />);
    await screen.findAllByRole('row');
  }

  it('is offered for a tenant that is in use or out of use, to whoever may', async () => {
    await open();
    expect([buttons('Acme'), buttons('旧诊所'), buttons('新诊所')]).toEqual([['停用'], ['恢复'], []]);

    cleanup();
    permissions.delete('platform:tenant:update-status');
    await open();
    expect([buttons('Acme'), buttons('旧诊所')]).toEqual([[], []]);
  });

  it('says in words how each tenant is, not in the codes of the server', async () => {
    await open();
    expect([ACME, CLOSED, WAITS].map(({ name }) => within(row(name)).getAllByRole('cell')[2].textContent))
      .toEqual(['在用', '已停用', '等第一位所有者']);
  });

  it('says why there is nothing when a look could not be recorded', async () => {
    tenants.list.mockRejectedValue(refusal(503, 'platform-admin.audit_write_failed'));
    render(<PlatformTenantListPage />);
    expect(await screen.findByText(/^这次查看没能记进操作审计，所以什么都没有显示/)).toBeTruthy();
  });

  it('takes one out of use with the reason, and looks at the tenants and the quota again', async () => {
    tenants.updateStatus.mockResolvedValue(undefined);
    await open();
    await press(within(row('Acme')), '停用');
    expect(screen.getByRole('dialog', { name: '停用 Acme' })).toBeTruthy();
    expect(dialog().getByRole('note').textContent).toMatch(/马上生效.*都进不来.*还没提交的内容会丢.*空出一个租户名额/);
    expect(dialog().getByText(/租户的所有者和管理员以后看得到/)).toBeTruthy();

    await press(dialog(), '停用');
    expect(dialog().getByText(/请写一行字/)).toBeTruthy();
    write('为什么停用', 'see https://example.test');
    await press(dialog(), '停用');
    expect(tenants.updateStatus).not.toHaveBeenCalled();
    write('为什么停用', ' 合同到期 ');
    await press(dialog(), '停用');

    expect(tenants.updateStatus.mock.calls).toEqual([['1', { status: 'DISABLED', reason: '合同到期' }, expect.any(String)]]);
    expect(screen.queryByRole('dialog')).toBeNull();
    expect(said).toHaveBeenCalledWith('已经停用 Acme，里面的人进不来了。');
    expect([tenants.list.mock.calls.length, license.getInstallationQuota.mock.calls.length]).toEqual([2, 2]);
  });

  it.each([
    [409, 'platform-tenant.installation_quota_exceeded', /^租户名额已经用完，所以没有恢复/],
    [409, 'platform-tenant.tenant_status_not_changeable', /^这个租户在等第一位所有者，或者已经删除/],
    [404, 'platform-tenant.tenant_not_found', /^这里没有它，或者已经不在了/],
    [503, 'platform-admin.audit_write_failed', /^可能已经做好了，但是没能记进操作审计.*再点一次/],
    [504, 'endpoint.deadline_exceeded', /^还不知道做成没有/],
    [401, 'auth.step_up_required', /^没有确认是您本人，所以没有做/],
  ])('puts one back, and says what to do after %i %s', async (status, code, words) => {
    tenants.updateStatus.mockRejectedValueOnce(refusal(status, code)).mockResolvedValue(undefined);
    await open();
    await press(within(row('旧诊所')), '恢复');
    expect(dialog().getByRole('note').textContent).toMatch(/各人的角色和以前一样.*名额满了就恢复不了/);
    write('为什么恢复', '续约了');
    await press(dialog(), '恢复');
    expect(dialog().getByRole('alert').textContent).toMatch(words);

    await press(dialog(), '恢复');
    const [first, second] = tenants.updateStatus.mock.calls;
    expect(first.slice(0, 2)).toEqual(['2', { status: 'ACTIVE', reason: '续约了' }]);
    expect(second, 'the same key').toEqual(first);
    expect(said).toHaveBeenCalledWith('已经恢复 旧诊所。');
  });
});

interface ButtonProps {
  children?: ReactNode;
  onClick?: () => void;
  disabled?: boolean;
  loading?: boolean;
}

interface InputProps {
  label?: string;
  value?: string;
  onChange?: ChangeEventHandler<HTMLInputElement>;
  helperText?: string;
}

interface ModalProps {
  open?: boolean;
  title?: string;
  children?: ReactNode;
  footer?: ReactNode;
}

/** Whatever token a page asks for. */
function anyToken(): unknown {
  return new Proxy(() => undefined, {
    get: (_target, name) => (name === Symbol.toPrimitive ? () => '1px' : anyToken()),
  });
}
