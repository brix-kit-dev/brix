/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

/* @vitest-environment jsdom */

import { cleanup, render, screen } from '@testing-library/react';
import type { ReactNode } from 'react';
import { afterEach, expect, it, vi } from 'vitest';
import { AuditLogPage } from './AuditLogPage';

const audit = vi.hoisted(() => ({
  data: null as unknown, loading: false, error: null, query: {}, setQuery: vi.fn(), refresh: vi.fn(),
}));

vi.mock('../hooks/useAuditLog', () => ({ useAuditLog: () => audit }));
vi.mock('@brix-sdk/runtime-sdk-react', async () => ({
  useI18n: () => ({ t: (_key: string, fallback: string | { defaultValue: string }) =>
    typeof fallback === 'string' ? fallback : fallback.defaultValue }),
  useTheme: () => ({ tokens: anyToken() }),
  useUI: await import('./test-ui').then(({ shown }) => () => ({
    ...shown, Button: ({ children }: ChildrenProps) => <button type="button">{children}</button>, Select: () => null,
  })),
}));

function show(tenantId: string | undefined): void {
  audit.data = {
    content: [{ id: '1', action: 'MESSAGES_VIEWED', targetType: 'MESSAGE', tenantId, result: 'SUCCESS', createdAt: '2026-12-30T10:26:29Z' }],
    totalElements: 1,
  };
  render(<AuditLogPage />);
}

afterEach(cleanup);

it('names the tenant of a record', () => {
  show('1057243065040769025');

  expect(screen.getByRole('cell', { name: '1057243065040769025' })).toBeTruthy();
});

it('names the first of many tenants and how many more there are, and keeps the others at hand', () => {
  // One look at messages sees those of as many tenants as the page holds.
  const others = Array.from({ length: 99 }, (_, index) => String(1057243065040769026n + BigInt(index)));
  show(['1057243065040769025', ...others].join(','));

  const summary = screen.getByText('1057243065040769025 and 99 more');
  expect(summary.tagName).toBe('SUMMARY');
  expect(summary.parentElement?.textContent).toContain(others.join(', '));
});

interface ChildrenProps {
  children?: ReactNode;
}

/** Design tokens of any depth: the styles do not matter here. */
function anyToken(): unknown {
  return new Proxy(() => '', { get: (_, name) => (name === Symbol.toPrimitive ? () => '' : anyToken()) });
}
