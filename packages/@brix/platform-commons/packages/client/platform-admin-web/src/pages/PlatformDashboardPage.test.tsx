/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

/* @vitest-environment jsdom */

import { fireEvent, render, screen } from '@testing-library/react';
import type { ReactNode } from 'react';
import { MemoryRouter, useLocation } from 'react-router-dom';
import { expect, it, vi } from 'vitest';
import { PlatformDashboardPage } from './PlatformDashboardPage';

vi.mock('@brix-sdk/runtime-sdk-react', () => ({
  useAuth: () => ({ user: { username: 'operator', roles: [] }, hasPermission: () => false }),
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
