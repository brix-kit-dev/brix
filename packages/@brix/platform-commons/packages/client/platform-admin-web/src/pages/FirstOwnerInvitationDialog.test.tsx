/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

/* @vitest-environment jsdom */

import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import type { ChangeEventHandler, ReactNode } from 'react';
import { afterEach, describe, expect, it, vi } from 'vitest';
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
  useI18n: () => ({ t: (_key: string, fallback: string) => fallback }),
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
    Alert: ({ children }: ChildrenProps) => <div>{children}</div>,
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

    expect(screen.getByLabelText('Invitee email')).toBeTruthy();
    expect(screen.getByLabelText('Locale')).toBeTruthy();
    expect(screen.queryByLabelText('Invitation entry URL')).toBeNull();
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
    expect(screen.getByText(/belongs to a platform administrator.*invitation already, revoke it first.*invite another address/)).toBeTruthy();
    expect(screen.queryByText(/HTTP 409/)).toBeNull();

    invitationMocks.error = Object.assign(new Error('HTTP 503: '), { name: 'HttpError', status: 503 });
    rerender(<FirstOwnerInvitationDialog open tenant={{ ...tenant() }} onClose={vi.fn()} />);
    expect(screen.getByText(/^The server could not do this\./)).toBeTruthy();
    invitationMocks.error = null;
  });

  it('lets somebody else be invited once the last invitation waits no longer', () => {
    invitationMocks.loadCurrent.mockResolvedValue(null);
    const dialog = (status: string) => (
      <FirstOwnerInvitationDialog open tenant={tenant()} onClose={vi.fn()} currentInvitation={invitation(status)} />
    );
    const address = () => screen.getByLabelText<HTMLInputElement>('Invitee email');
    const { rerender } = render(dialog('PENDING'));
    expect([address().value, address().disabled]).toEqual(['first@example.test', true]);
    expect(screen.getByText('Resend invitation')).toBeTruthy();
    expect(screen.getByText('Revoke current invitation')).toBeTruthy();

    // The server names the latest invitation whatever became of it. An operator who makes somebody an administrator
    // again ends theirs.
    rerender(dialog('REVOKED'));
    expect([address().value, address().disabled]).toEqual(['', false]);
    expect(screen.queryByText('Revoke current invitation')).toBeNull();
    fireEvent.change(address(), { target: { value: 'second@example.test' } });
    fireEvent.click(screen.getByText('Send invitation'));
    expect(invitationMocks.create).toHaveBeenCalledWith('tenant-42', { inviteeEmail: 'second@example.test', locale: 'en-US' });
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
