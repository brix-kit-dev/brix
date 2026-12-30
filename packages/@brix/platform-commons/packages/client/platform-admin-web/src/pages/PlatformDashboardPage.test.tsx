/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

/* @vitest-environment jsdom */

import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import type { ReactNode } from 'react';
import { MemoryRouter, useLocation } from 'react-router-dom';
import { afterEach, expect, it, vi } from 'vitest';
import { PlatformDashboardPage } from './PlatformDashboardPage';

const permissions = vi.hoisted((): string[] => []);

vi.mock('@brix-sdk/runtime-sdk-react', () => ({
  useAuth: () => ({
    user: { username: 'operator', roles: [] }, hasPermission: (permission: string) => permissions.includes(permission),
  }),
  useI18n: () => ({ t: (_key: string, fallback: string | { defaultValue: string }) =>
    typeof fallback === 'string' ? fallback : fallback.defaultValue }),
  useTheme: () => ({ tokens: anyToken() }),
}));

vi.mock('../internal/ui-kit', () => ({
  AdminPageShell: ({ children }: ChildrenProps) => <main>{children}</main>,
  useUIStrict: () => ({
    Card: ({ children }: ChildrenProps) => <section>{children}</section>,
    Icon: () => null,
    Button: ({ children, onClick }: ChildrenProps & { onClick: () => void }) => (
      <button type="button" onClick={onClick}>{children}</button>
    ),
  }),
}));

afterEach(() => {
  cleanup();
  permissions.length = 0;
});

it('leads whoever may see the messages of the host to them', () => {
  permissions.push('platform:message:read');
  render(<MemoryRouter><PlatformDashboardPage /><Address /></MemoryRouter>);

  expect(document.body.textContent).toContain('What the modules send each other: how far it has come, and what has stopped.');
  fireEvent.click(screen.getAllByRole('button')[0]);

  expect(screen.getByTestId('address').textContent).toBe('/platform/messages');
});

it('leads every administrator to their own passkeys and recovery codes, and to no password', () => {
  render(<MemoryRouter><PlatformDashboardPage /><Address /></MemoryRouter>);

  expect(document.body.textContent).toContain('Your own passkeys and recovery codes.');
  expect(document.body.textContent).not.toMatch(/password|credential/i);
  fireEvent.click(screen.getByRole('button'));

  expect(screen.getByTestId('address').textContent).toBe('/platform/me/security');
});

interface ChildrenProps {
  children?: ReactNode;
}

function Address(): JSX.Element {
  return <span data-testid="address">{useLocation().pathname}</span>;
}

/** Design tokens of any depth: the styles do not matter here. */
function anyToken(): unknown {
  return new Proxy(() => '', { get: (_, name) => (name === Symbol.toPrimitive ? () => '' : anyToken()) });
}
