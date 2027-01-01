import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { RuntimeContextProvider } from '@brix-sdk/runtime-sdk-react';
import { HostedLoginApp } from './HostedLoginApp';
import type { PlatformServices } from './PlatformPages';
import { createHostedLoginRuntime } from '../runtime';
import type { HostedLoginRepository, LoginStepResponse } from '../repositories/HostedLoginRepository';
import type { HostedSetupRepository } from '../repositories/HostedSetupRepository';

const ORIGIN = 'https://console.example.test';

const INVITATION = { tenantName: 'New Clinic', inviteeEmail: 'owner@clinic.test', kind: 'FIRST_OWNER' as const };

function repository(overrides: Partial<HostedLoginRepository> = {}): HostedLoginRepository {
  return {
    state: vi.fn(async (): Promise<LoginStepResponse> => ({ step: 'identify' })),
    openInvitation: vi.fn(async (): Promise<LoginStepResponse> => ({ step: 'password', invitation: INVITATION })),
    identify: vi.fn(async (): Promise<LoginStepResponse> => ({ step: 'password' })),
    password: vi.fn(async (): Promise<LoginStepResponse> => ({ step: 'totp' })),
    totp: vi.fn(async (): Promise<LoginStepResponse> => ({
      step: 'done', continueUrl: `${ORIGIN}/oauth2/authorize?client_id=tenant-console`,
    })),
    select: vi.fn(async (): Promise<LoginStepResponse> => ({
      step: 'done', continueUrl: `${ORIGIN}/oauth2/authorize?client_id=tenant-console`,
    })),
    restart: vi.fn(async (): Promise<LoginStepResponse> => ({ step: 'identify' })),
    signOut: vi.fn(async (): Promise<LoginStepResponse> => ({ step: 'identify' })),
    ...overrides,
  };
}

const PLATFORM = {} as PlatformServices;

const SETUP: HostedSetupRepository = {
  state: vi.fn(async () => ({ step: 'setup-start' as const })),
  start: vi.fn(async () => ({ step: 'setup-invalid' as const })),
  password: vi.fn(async () => ({})),
  complete: vi.fn(async () => ({})),
};

function renderApp(repo: HostedLoginRepository, pathname = '/auth/login', search = '', linkToken: string | null = null) {
  const navigate = vi.fn();
  render(
    <RuntimeContextProvider value={createHostedLoginRuntime(['en-US'])}>
      <HostedLoginApp repository={repo} setupRepository={SETUP} platform={PLATFORM}
        location={{ pathname, search, origin: ORIGIN }}
        navigate={navigate} linkToken={linkToken} qrCode={async () => 'data:image/png;base64,'} />
    </RuntimeContextProvider>,
  );
  return navigate;
}

async function enter(label: string, value: string, button: string) {
  fireEvent.change(await screen.findByLabelText(label, { exact: false }), { target: { value } });
  await act(async () => {
    fireEvent.click(screen.getByRole('button', { name: button }));
  });
}

describe('HostedLoginApp', () => {
  it('walks identifier, password and TOTP, then continues the authorization request', async () => {
    const repo = repository();
    const navigate = renderApp(repo);

    await enter('Email', 'staff@example.test', 'Next');
    await enter('Password', 'secret password', 'Sign in');
    expect(await screen.findByText('staff@example.test')).toBeTruthy();
    await enter('Verification code', '123 456', 'Verify');

    expect(repo.identify).toHaveBeenCalledWith('staff@example.test');
    expect(repo.password).toHaveBeenCalledWith('secret password');
    expect(repo.totp).toHaveBeenCalledWith('123456');
    await waitFor(() => expect(navigate).toHaveBeenCalledWith(`${ORIGIN}/oauth2/authorize?client_id=tenant-console`));
  });

  it('never follows a continue URL to another origin', async () => {
    const navigate = renderApp(repository({
      state: vi.fn(async () => ({ step: 'done' as const, continueUrl: 'https://attacker.example/' })),
    }));

    expect(await screen.findByText('Sign-in is unavailable right now. Reload the page and try again.')).toBeTruthy();
    expect(navigate).not.toHaveBeenCalled();
  });

  it('shows stable errors and lets the user start over', async () => {
    const repo = repository({
      password: vi.fn(async () => ({ step: 'password' as const, error: 'invalid_credentials' })),
    });
    renderApp(repo);

    await enter('Email', 'nobody@example.test', 'Next');
    await enter('Password', 'wrong', 'Sign in');

    expect(await screen.findByText('The email or password is incorrect.')).toBeTruthy();
    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: 'Use another account' }));
    });
    expect(repo.restart).toHaveBeenCalled();
    expect(await screen.findByLabelText('Email', { exact: false })).toBeTruthy();
  });

  it('explains a missing tenant without offering a credential field', async () => {
    renderApp(repository({ state: vi.fn(async () => ({ step: 'no-tenant' as const })) }));

    expect(await screen.findByText('You have not joined a tenant yet')).toBeTruthy();
    expect(document.querySelector('input')).toBeNull();
  });

  it.each([
    ['login_expired', 'The sign-in expired or finished in another window. Sign in again.'],
    ['temporarily_unavailable', 'Sign-in is unavailable right now. Try again later.'],
  ])('renders login errors from the BFF: %s', async (reason, text) => {
    renderApp(repository(), '/auth/error', `?reason=${reason}`);

    expect(await screen.findByText(text)).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Sign in again' })).toBeTruthy();
  });

  it('lets staff of several tenants choose one with a one-time ticket', async () => {
    const options = [
      { ticket: 't-clinic', tenantName: 'Clinic', tenantCode: 'clinic', memberType: 'MEMBER' },
      { ticket: 't-hospital', tenantName: 'Hospital', tenantCode: 'hospital', memberType: 'OWNER' },
    ];
    const repo = repository({ totp: vi.fn(async () => ({ step: 'select-tenant' as const, options })) });
    const navigate = renderApp(repo);

    await enter('Email', 'multi@example.test', 'Next');
    await enter('Password', 'secret password', 'Sign in');
    await enter('Verification code', '123456', 'Verify');
    expect(await screen.findByText('Choose a tenant')).toBeTruthy();
    expect(document.body.textContent).not.toContain('t-hospital');
    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: 'Hospital（Owner）' }));
    });

    expect(repo.select).toHaveBeenCalledWith('t-hospital');
    await waitFor(() => expect(navigate).toHaveBeenCalledWith(`${ORIGIN}/oauth2/authorize?client_id=tenant-console`));
  });

  describe('invitation link (identity-auth BRX-IA-ONBOARD-002)', () => {
    it('signs the invited account in and continues to the console of the new tenant', async () => {
      const repo = repository({
        totp: vi.fn(async () => ({ step: 'done' as const, continueUrl: `${ORIGIN}/tenant` })),
      });
      const navigate = renderApp(repo, '/auth/invitation', '', 'invitation-token-0123456789');

      expect(await screen.findByText('Accept the tenant owner invitation')).toBeTruthy();
      expect(screen.getByText('New Clinic')).toBeTruthy();
      expect(screen.getByText('owner@clinic.test')).toBeTruthy();
      expect(repo.openInvitation).toHaveBeenCalledWith('invitation-token-0123456789');
      expect(screen.queryByRole('button', { name: 'Use another account' })).toBeNull();
      expect(document.body.textContent).not.toContain('invitation-token-0123456789');

      await enter('Password', 'secret password', 'Sign in');
      await enter('Verification code', '123456', 'Verify');
      expect(repo.identify).not.toHaveBeenCalled();
      await waitFor(() => expect(navigate).toHaveBeenCalledWith(`${ORIGIN}/tenant`));
    });

    it('says to a later member that they join the tenant, not that they take it over', async () => {
      renderApp(repository({
        openInvitation: vi.fn(async () => ({
          step: 'password' as const, invitation: { ...INVITATION, kind: 'MEMBER' as const },
        })),
      }), '/auth/invitation', '', 'invitation-token-0123456789');

      expect(await screen.findByText('Sign in with the invited account to join the tenant')).toBeTruthy();
      expect(screen.getByText('Accept the tenant invitation')).toBeTruthy();
      expect(screen.getByText('New Clinic')).toBeTruthy();
      expect(screen.queryByText(/owner invitation|take over/)).toBeNull();
    });

    it('resumes the invitation of the login session after a reload', async () => {
      const repo = repository({
        state: vi.fn(async () => ({ step: 'totp' as const, invitation: INVITATION })),
      });
      renderApp(repo, '/auth/invitation', '', null);

      expect(await screen.findByText('New Clinic')).toBeTruthy();
      expect(await screen.findByLabelText('Verification code', { exact: false })).toBeTruthy();
      expect(repo.openInvitation).not.toHaveBeenCalled();
    });

    it('opens the link in hand, whatever invitation the login session holds', async () => {
      const repo = repository({
        state: vi.fn(async () => ({ step: 'totp' as const, invitation: { ...INVITATION, tenantName: 'Old Clinic' } })),
      });
      renderApp(repo, '/auth/invitation', '', 'invitation-token-0123456789');

      expect(await screen.findByText('New Clinic')).toBeTruthy();
      expect(repo.openInvitation).toHaveBeenCalledWith('invitation-token-0123456789');
      expect(screen.queryByText('Old Clinic')).toBeNull();
    });

    it('asks for the link in the mail when the time for the login is over', async () => {
      renderApp(repository({
        password: vi.fn(async () => ({ step: 'identify' as const, error: 'step_expired' })),
      }), '/auth/invitation', '', 'invitation-token-0123456789');

      await enter('Password', 'secret password', 'Sign in');

      expect(await screen.findByText(/Open the invitation link in the mail again/)).toBeTruthy();
      expect(document.querySelector('input')).toBeNull();
    });

    it('does not call an invitation invalid when a reload cannot be answered now', async () => {
      renderApp(repository({ state: vi.fn(async () => ({ error: 'unavailable' })) }), '/auth/invitation', '', null);

      expect(await screen.findByText(/cannot be accepted right now/)).toBeTruthy();
    });

    it('leads whoever has accepted it before to the sign-in', async () => {
      const navigate = renderApp(repository({
        openInvitation: vi.fn(async () => ({ step: 'invitation-invalid' as const, error: 'invitation_invalid' })),
      }), '/auth/invitation', '', 'invitation-token-0123456789');

      expect(await screen.findByText(/If you have accepted it already, sign in/)).toBeTruthy();
      fireEvent.click(screen.getByRole('button', { name: 'Sign in' }));
      expect(navigate).toHaveBeenCalledWith('/bff/login');
    });

    it('explains an invitation that can no longer be accepted, without a credential field', async () => {
      renderApp(repository({
        openInvitation: vi.fn(async () => ({ step: 'invitation-invalid' as const, error: 'invitation_taken' })),
      }), '/auth/invitation', '', 'invitation-token-0123456789');

      expect(await screen.findByText('This tenant already has an owner, so the invitation no longer applies.')).toBeTruthy();
      expect(document.querySelector('input')).toBeNull();
    });

    it.each([
      ['invitation_already_member', /is in this tenant already.*Sign in as usual/],
      ['invitation_tenant_closed', /This tenant is out of use/],
    ])('explains %s', async (error, text) => {
      renderApp(repository({
        openInvitation: vi.fn(async () => ({ step: 'invitation-invalid' as const, error })),
      }), '/auth/invitation', '', 'invitation-token-0123456789');

      expect(await screen.findByText(text)).toBeTruthy();
    });

    it('says that the account of a platform administrator accepts none', async () => {
      renderApp(repository({
        openInvitation: vi.fn(async () => ({ step: 'invitation-invalid' as const, error: 'invitation_not_eligible' })),
      }), '/auth/invitation', '', 'invitation-token-0123456789');

      expect(await screen.findByText(/This account is a platform administrator's.*invite another address/)).toBeTruthy();
      expect(screen.queryByText(/send it again/)).toBeNull();
      expect(screen.queryByRole('button')).toBeNull();
    });

    it('asks the invitee to finish the account setup first', async () => {
      renderApp(repository({
        openInvitation: vi.fn(async () => ({ step: 'invitation-setup-required' as const, invitation: INVITATION })),
      }), '/auth/invitation', '', 'invitation-token-0123456789');

      expect(await screen.findByText('Set up your account first')).toBeTruthy();
      expect(document.querySelector('input')).toBeNull();
    });

    it('needs the token of the link', async () => {
      const repo = repository();
      renderApp(repo, '/auth/invitation', '', null);

      expect(await screen.findByText(/Open the invitation link in the mail again/)).toBeTruthy();
      expect(repo.openInvitation).not.toHaveBeenCalled();
    });
  });

  it('fetches fresh tickets when a choice has expired', async () => {
    const first = [{ ticket: 'old', tenantName: 'Clinic', tenantCode: 'clinic', memberType: 'MEMBER' }];
    const fresh = [{ ticket: 'new', tenantName: 'Clinic', tenantCode: 'clinic', memberType: 'MEMBER' }];
    const state = vi.fn()
      .mockResolvedValueOnce({ step: 'select-tenant', options: first })
      .mockResolvedValueOnce({ step: 'select-tenant', options: fresh });
    const repo = repository({ state, select: vi.fn(async () => ({ step: 'select-tenant' as const, error: 'ticket_invalid' })) });
    renderApp(repo);

    const clinic = await screen.findByRole('button', { name: 'Clinic（Member）' });
    await act(async () => {
      fireEvent.click(clinic);
    });

    expect(await screen.findByText('That choice expired. Choose again.')).toBeTruthy();
    expect(repo.select).toHaveBeenCalledWith('old');
    expect(state).toHaveBeenCalledTimes(2);
  });
  it('gives every style the nonce that the server wrote into the page, or its policy would take none', async () => {
    const meta = document.head.appendChild(document.createElement('meta'));
    meta.name = 'csp-nonce';
    meta.content = 'of-this-page';
    document.querySelectorAll('style').forEach((style) => style.remove());
    renderApp(repository());
    await screen.findByLabelText('Email', { exact: false });
    meta.remove();

    const styles = Array.from(document.querySelectorAll('style'));
    expect(styles.length).toBeGreaterThan(0);
    expect(styles.filter((style) => style.nonce !== 'of-this-page')).toEqual([]);
  });

  it('carries the SHINWA sign-in look: brand panel and footer', async () => {
    renderApp(repository());
    await screen.findByLabelText('Email', { exact: false });

    expect(screen.getByText('BRIX FRAMEWORK')).toBeTruthy();
    expect(screen.getByText('A SHINWA platform product')).toBeTruthy();
    expect(screen.getByAltText('SHINWA')).toBeTruthy();
  });

  it('shows the password on request and starts hidden again at the next attempt', async () => {
    renderApp(repository());
    await enter('Email', 'staff@example.test', 'Next');
    const field = await screen.findByLabelText('Password', { exact: false });
    expect((field as HTMLInputElement).type).toBe('password');

    fireEvent.mouseOver(screen.getByRole('button', { name: 'Show' }));
    expect((await screen.findByRole('tooltip')).textContent).toBe('Show');
    fireEvent.click(screen.getByRole('button', { name: 'Show' }));
    expect((screen.getByLabelText('Password', { exact: false }) as HTMLInputElement).type).toBe('text');
    expect(screen.getByRole('button', { name: 'Hide' })).toBeTruthy();

    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: 'Use another account' }));
    });
    await enter('Email', 'other@example.test', 'Next');
    expect(((await screen.findByLabelText('Password', { exact: false })) as HTMLInputElement).type).toBe('password');
  });
});
