/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

/* @vitest-environment jsdom */

import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import type { ChangeEventHandler, ReactNode } from 'react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { PLATFORM_ADMIN_ZH_CN } from '../locales/zh-CN';
import { FirstOwnerInvitationDialog } from './FirstOwnerInvitationDialog';
import type { FirstOwnerInvitationDto, PlatformTenantDto } from '../types';

const invitationMocks = vi.hoisted(() => ({
  loadCurrent: vi.fn<[], Promise<null>>(),
  create: vi.fn(),
  resend: vi.fn(),
  revoke: vi.fn(),
  error: null as Error | null,
}));

vi.mock('@brix-sdk/runtime-sdk-react', () => ({
  useI18n: () => ({ t: (key: string) => PLATFORM_ADMIN_ZH_CN.resources[key] ?? key }),
  useTheme: () => ({ tokens: designTokens() }),
}));

vi.mock('../hooks/useFirstOwnerInvitation', () => ({
  useFirstOwnerInvitation: () => ({
    loading: false,
    error: invitationMocks.error,
    current: null,
    loadCurrent: invitationMocks.loadCurrent,
    create: invitationMocks.create,
    resend: invitationMocks.resend,
    revoke: invitationMocks.revoke,
  }),
}));

vi.mock('../internal/ui-kit', () => ({
  useUIStrict: () => ({
    Modal: ({ open, title, children, confirmText, onConfirm }: ModalProps) =>
      open ? (
        <section aria-label={title} role="dialog">
          {children}
          <button type="button" onClick={onConfirm}>{confirmText}</button>
        </section>
      ) : null,
    Stack: ({ children }: ChildrenProps) => <div>{children}</div>,
    Input: ({ label, value, onChange, disabled, type = 'text' }: InputProps) => (
      <label>
        {label}
        <input
          aria-label={label}
          type={type}
          value={value}
          onChange={onChange}
          disabled={disabled}
        />
      </label>
    ),
    Alert: ({ children, ...rest }: ChildrenProps & { 'data-testid'?: string }) => (
      <div data-testid={rest['data-testid']}>{children}</div>
    ),
    Button: ({ children }: ChildrenProps) => <button type="button">{children}</button>,
    message: {
      success: vi.fn(),
      error: vi.fn(),
    },
  }),
}));

describe('FirstOwnerInvitationDialog', () => {
  afterEach(cleanup);

  it('does not ask platform super admins to enter an invitation URL', () => {
    invitationMocks.loadCurrent.mockResolvedValueOnce(null);

    render(
      <FirstOwnerInvitationDialog
        open
        tenant={tenant()}
        onClose={vi.fn()}
      />,
    );

    expect(screen.getAllByRole('textbox').map((each) => each.getAttribute('aria-label'))).toEqual(['对方的邮箱', '信的语言（选填）']);
  });

  it('says what to do when the address is a platform administrator\'s', () => {
    invitationMocks.loadCurrent.mockResolvedValue(null);
    invitationMocks.error = Object.assign(new Error('HTTP 409: '), {
      name: 'HttpError',
      status: 409,
      response: { errorCode: 'platform-tenant.first_owner_invitee_identity_not_eligible' },
    });
    const dialog = <FirstOwnerInvitationDialog open tenant={tenant()} onClose={vi.fn()} />;
    const { rerender } = render(dialog);
    // With an invitation there is no address to type until it is revoked.
    expect(screen.getByText(/它是一位平台管理员的.*已经有邀请，请先撤销，再邀请别的邮箱/)).toBeTruthy();
    expect(screen.queryByText(/HTTP 409/)).toBeNull();

    invitationMocks.error = Object.assign(new Error('HTTP 503: '), { name: 'HttpError', status: 503 });
    rerender(<FirstOwnerInvitationDialog open tenant={{ ...tenant() }} onClose={vi.fn()} />);
    expect(screen.getByText(/^服务器没有做成/)).toBeTruthy();
    invitationMocks.error = null;
  });

  it('tells a look that could not be recorded from an invitation that could not', async () => {
    const unrecorded = () => Object.assign(new Error('HTTP 503: '), {
      name: 'HttpError', status: 503, response: { errorCode: 'platform-admin.audit_write_failed' },
    });
    const look = unrecorded();
    invitationMocks.loadCurrent.mockRejectedValue(look);
    invitationMocks.error = look;
    const { rerender } = render(<FirstOwnerInvitationDialog open tenant={tenant()} onClose={vi.fn()} />);
    expect(await screen.findByText(/^这次查看没能记进操作审计，所以什么都没有显示/)).toBeTruthy();

    // The invitation may have gone out: nobody is told that nothing came of it.
    invitationMocks.error = unrecorded();
    rerender(<FirstOwnerInvitationDialog open tenant={{ ...tenant() }} onClose={vi.fn()} />);
    expect(screen.queryByText(/^这次查看没能记进操作审计/)).toBeNull();
    expect(screen.getByTestId('platform-tenant-first-owner-error').textContent).toContain('platform-admin.audit_write_failed');
    invitationMocks.error = null;
  });

  it('lets somebody else be invited once the last invitation waits no longer', () => {
    invitationMocks.loadCurrent.mockResolvedValue(null);
    const dialog = (status: string) => (
      <FirstOwnerInvitationDialog open tenant={tenant()} onClose={vi.fn()} currentInvitation={invitation(status)} />
    );
    const address = () => screen.getByLabelText<HTMLInputElement>('对方的邮箱');
    const { rerender } = render(dialog('PENDING'));
    expect([address().value, address().disabled]).toEqual(['first@example.test', true]);
    expect(screen.getByText('再寄一次')).toBeTruthy();
    expect(screen.getByText('撤销这个邀请')).toBeTruthy();
    expect(screen.getByText(/^邀请已经寄出，在等对方接受。链接到 .+ 为止有效。$/)).toBeTruthy();

    // The server names the latest invitation whatever became of it. An operator who makes somebody an administrator
    // again ends theirs.
    rerender(dialog('REVOKED'));
    expect([address().value, address().disabled]).toEqual(['', false]);
    expect(screen.queryByText('撤销这个邀请')).toBeNull();
    expect(screen.getByText('上一个邀请已经撤销，可以再邀请对方，或者邀请别人。')).toBeTruthy();
    fireEvent.change(address(), { target: { value: 'second@example.test' } });
    fireEvent.click(screen.getByText('寄出邀请'));
    expect(invitationMocks.create).toHaveBeenCalledWith('tenant-42', { inviteeEmail: 'second@example.test', locale: undefined });
    expect(invitationMocks.resend).not.toHaveBeenCalled();
  });
});

interface ChildrenProps {
  children?: ReactNode;
}

interface ModalProps extends ChildrenProps {
  open: boolean;
  title: string;
  confirmText: string;
  onConfirm: () => void;
}

interface InputProps {
  label: string;
  value: string;
  type?: string;
  disabled?: boolean;
  onChange: ChangeEventHandler<HTMLInputElement>;
}

function invitation(status: string): FirstOwnerInvitationDto {
  return { invitationId: '9', tenantId: 'tenant-42', inviteeEmail: 'first@example.test', status, expiresAt: null };
}

function tenant(): PlatformTenantDto {
  return {
    id: 'tenant-42',
    code: 'shinwa-medical',
    name: '信和医疗中心',
    status: 'PENDING_ACTIVATION',
    createdAt: '2026-08-03T00:00:00Z',
    updatedAt: '2026-08-03T00:00:00Z',
    ownerIdentityId: null,
    quotaUsed: null,
    quotaLimit: null,
    licenseStatus: null,
    defaultLocale: 'zh-CN',
    defaultTimezone: 'Asia/Tokyo',
    defaultTheme: null,
  };
}

function designTokens() {
  return {
    space: { md: 12 },
    colors: {
      text: {
        secondary: '#53616f',
      },
    },
  };
}
