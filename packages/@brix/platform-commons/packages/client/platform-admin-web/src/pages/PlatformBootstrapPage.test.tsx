/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

/* @vitest-environment jsdom */

import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import type { ReactNode } from 'react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { PlatformBootstrapPage } from './PlatformBootstrapPage';

const toast = vi.hoisted(() => vi.fn());
const goTo = vi.hoisted(() => vi.fn());
const repository = vi.hoisted(() => ({ status: vi.fn(), session: vi.fn(), createFirstAdmin: vi.fn() }));

vi.mock('react-router-dom', () => ({ useNavigate: () => goTo }));
vi.mock('../hooks/useRepositories', () => {
  const repositories = { bootstrap: repository };
  return { useRepositories: () => repositories };
});
vi.mock('@brix-sdk/runtime-sdk-react', () => ({
  useI18n: () => ({ t: (_key: string, fallback: string) => fallback }),
  useTheme: () => ({ tokens: designTokens() }),
}));
vi.mock('../internal/ui-kit', () => ({
  AdminPageShell: ({ children }: ChildrenProps) => <main>{children}</main>,
  PageHeader: ({ title }: { title: string }) => <h1>{title}</h1>,
  useUIStrict: () => ({
    Alert: ({ children }: ChildrenProps) => <div role="alert">{children}</div>,
    Card: ({ children }: ChildrenProps) => <div>{children}</div>,
    Input: ({ label, value, onChange, type }: InputProps) => (
      <input aria-label={label} type={type} value={value} onChange={onChange} />
    ),
    Button: ({ children }: ChildrenProps) => <button type="submit">{children}</button>,
    message: { error: toast },
  }),
}));

afterEach(() => {
  cleanup();
  vi.clearAllMocks();
});

describe('PlatformBootstrapPage', () => {
  it.each([
    [400, { error: 'platform-identity.bootstrap_setup_code_invalid' }, /not the setup code/],
    [409, { error: 'platform-identity.bootstrap_setup_code_expired' }, /start the server again/],
    [403, { error: 'origin_not_allowed' }, /open it there/],
    [429, { error: 'too_many_attempts' }, /15 minutes/],
    [429, { error: 'too_many_requests' }, /Wait/],
    [409, { error: 'platform-identity.bootstrap_closed' }, /\/platform to sign in/],
    [409, { error: 'platform-identity.bootstrap_disabled' }, /switched off/],
    [503, { error: 'temporarily_unavailable' }, /server's log/],
    [503, null, /server's log/],
    [404, { errorCode: 'endpoint.not_found' }, /brix\.identity-provider\.enabled/],
    [undefined, undefined, /no clear answer/],
  ])('says what to do when it gets no session: %s %j', async (status, response, text) => {
    repository.session.mockRejectedValue(refusal(status, response));

    submit();

    expect((await screen.findByRole('alert')).textContent).toMatch(text);
    await waitFor(() => expect(toast).toHaveBeenCalledWith(expect.stringMatching(text)));
    expect(repository.createFirstAdmin).not.toHaveBeenCalled();
    expect(goTo).not.toHaveBeenCalled();
  });

  it.each([
    [400, { errorCode: 'platform-identity.bootstrap_session_invalid' }, /somebody else has entered the setup code/],
    [401, { errorCode: 'endpoint.authentication_required' }, /https address/],
    [403, { errorCode: 'BFF_CSRF_REJECTED' }, /Submit it again/],
    [409, { errorCode: 'platform-identity.bootstrap_email_registered' }, /look for the mail/],
    [503, { errorCode: 'notification.delivery.failed' }, /nobody was created/],
    [409, { errorCode: 'endpoint.idempotency_in_progress' }, /nobody is created twice/],
    [504, { errorCode: 'endpoint.deadline_exceeded' }, /nobody is created twice/],
    [undefined, undefined, /nobody is created twice/],
    [400, { errorCode: 'endpoint.invalid_request' }, /did not accept this\. \(endpoint\.invalid_request\)$/],
  ])('says what to do when nobody is created: %s %j', async (status, response, text) => {
    repository.session.mockResolvedValue({ csrfToken: 'csrf', expiresIn: 300 });
    repository.createFirstAdmin.mockRejectedValue(refusal(status, response));

    submit();

    expect((await screen.findByRole('alert')).textContent).toMatch(text);
    expect(goTo).not.toHaveBeenCalled();
  });

  it('says in its own words that no mail went out', async () => {
    repository.session.mockResolvedValue({ csrfToken: 'csrf', expiresIn: 300 });
    repository.createFirstAdmin.mockResolvedValue({ setupLinkSent: false });

    submit();

    await waitFor(() => expect(toast).toHaveBeenCalledTimes(1));
    expect(toast).not.toHaveBeenCalledWith(expect.stringMatching(/no clear answer/));
    expect(goTo).not.toHaveBeenCalled();
  });

  it('goes on to the page that says where the link is', async () => {
    repository.session.mockResolvedValue({ csrfToken: 'csrf', expiresIn: 300 });
    repository.createFirstAdmin.mockResolvedValue({ setupLinkSent: true });

    submit();

    await waitFor(() => expect(goTo).toHaveBeenCalledWith('/platform/bootstrap/sent', { replace: true }));
    expect(screen.queryByRole('alert')).toBeNull();
    expect(toast).not.toHaveBeenCalled();
  });
});

function submit(): void {
  render(<PlatformBootstrapPage />);
  fireEvent.change(screen.getByLabelText('Bootstrap setup code'), { target: { value: 'a setup code' } });
  fireEvent.change(screen.getByLabelText('Username'), { target: { value: 'first.admin' } });
  fireEvent.change(screen.getByLabelText('Email'), { target: { value: 'first.admin@example.test' } });
  fireEvent.click(screen.getByRole('button', { name: 'Create first admin' }));
}

function refusal(status: number | undefined, response: unknown): Error {
  return Object.assign(new Error(status ? `HTTP ${status}` : 'Request timeout after 30000ms'), { name: 'HttpError', status, response });
}

interface ChildrenProps {
  children?: ReactNode;
}

interface InputProps {
  label: string;
  type: string;
  value: string;
  onChange: () => void;
}

function designTokens() {
  return {
    space: { md: 12, xl: 24 },
    shadows: { none: 'none' },
    colors: { border: { subtle: '#d9d9d9' }, status: { error: '#b91c1c' } },
  };
}
