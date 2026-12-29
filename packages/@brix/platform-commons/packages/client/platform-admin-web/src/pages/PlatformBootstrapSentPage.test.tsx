/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

/* @vitest-environment jsdom */

import { fireEvent, render, screen } from '@testing-library/react';
import type { ReactNode } from 'react';
import { describe, expect, it, vi } from 'vitest';
import { PlatformBootstrapSentPage } from './PlatformBootstrapSentPage';

vi.mock('@brix-sdk/runtime-sdk-react', () => ({
  useI18n: () => ({ t: (_key: string, fallback: string) => fallback }),
  useTheme: () => ({ tokens: designTokens() }),
}));

vi.mock('../internal/ui-kit', () => ({
  AdminPageShell: ({ children }: ChildrenProps) => <main>{children}</main>,
  PageHeader: ({ title, subtitle }: { title: string; subtitle: string }) => <h1>{title}. {subtitle}</h1>,
  MailDeliveryVisual: ({ label }: { label: string }) => <span>{label}</span>,
  useUIStrict: () => ({
    Card: ({ children }: ChildrenProps) => <div>{children}</div>,
    Icon: () => null,
    Button: ({ children, onClick }: ChildrenProps & { onClick: () => void }) => (
      <button type="button" onClick={onClick}>{children}</button>
    ),
  }),
}));

describe('PlatformBootstrapSentPage', () => {
  it('leaves for the console with a page load, so that it starts on its session at the BFF and asks for a passkey', () => {
    const leave = vi.fn();
    render(<PlatformBootstrapSentPage leave={leave} />);
    expect(leave).not.toHaveBeenCalled();

    fireEvent.click(screen.getByRole('button', { name: 'Sign in' }));

    expect(leave.mock.calls).toEqual([['/platform']]);
  });

  it('says what the mail leads to: a passkey and recovery codes', () => {
    render(<PlatformBootstrapSentPage leave={vi.fn()} />);

    expect(document.body.textContent).toMatch(/register a passkey/);
    expect(document.body.textContent).toMatch(/recovery codes/);
    expect(document.body.textContent).not.toMatch(/password|authenticator|6-digit|Mailpit/i);
  });
});

interface ChildrenProps {
  children?: ReactNode;
}

function designTokens() {
  const text = { fontSize: 14, lineHeight: 1.5 };
  return {
    space: { sm: 8, md: 12, lg: 16, xl: 24 },
    shape: { md: 8, full: 999 },
    shadows: { sm: 'none' },
    breakpoints: { md: 768 },
    typography: { titleSmall: text, label: text, labelSmall: text, bodySmall: text },
    colors: {
      brand: { primary: '#1677ff' },
      border: { subtle: '#d9d9d9' },
      surface: { elevated: '#ffffff' },
      text: { primary: '#1f2933', secondary: '#53616f', disabled: '#9aa5b1' },
    },
  };
}
