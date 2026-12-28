import { act, fireEvent, render, screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { RuntimeContextProvider } from '@brix-sdk/runtime-sdk-react';
import { HostedLoginApp } from './HostedLoginApp';
import type { PlatformServices } from './PlatformPages';
import { createHostedLoginRuntime } from '../runtime';
import type { AskPasskey, PasskeyAnswer, PasskeyRequest } from '../passkey';
import type { HostedLoginRepository } from '../repositories/HostedLoginRepository';
import type { HostedSetupRepository } from '../repositories/HostedSetupRepository';
import type { PlatformLoginRepository } from '../repositories/PlatformLoginRepository';

const ORIGIN = 'https://platform.example.test';
const REQUEST: PasskeyRequest = {
  challenge: 'Y2hhbGxlbmdl', rpId: 'platform.example.test', timeout: 300_000, userVerification: 'required',
};
const ANSWER: PasskeyAnswer = {
  id: 'a2V5', response: { clientDataJSON: 'Yw', authenticatorData: 'YQ', signature: 'cw', userHandle: 'dQ' },
};
const SIGN_IN = 'Sign in with a passkey';
const RECOVER = 'None of your passkeys works? Use a recovery code';

function open({
  repository, askPasskey = async () => ANSWER, pathname = '/auth/platform/login', search = '', language = 'en-US',
}: {
  readonly repository?: Partial<PlatformLoginRepository>;
  readonly askPasskey?: AskPasskey;
  readonly pathname?: string;
  readonly search?: string;
  readonly language?: string;
} = {}) {
  const platform: PlatformLoginRepository = {
    challenge: vi.fn(async () => REQUEST),
    signIn: vi.fn(async () => ({ continueUrl: `${ORIGIN}/oauth2/authorize?client_id=platform-console` })),
    ...repository,
  };
  const passkey = vi.fn(askPasskey);
  const navigate = vi.fn();
  render(
    <RuntimeContextProvider value={createHostedLoginRuntime([language])}>
      <HostedLoginApp repository={{} as HostedLoginRepository} setupRepository={{} as HostedSetupRepository}
        platform={{ login: platform, askPasskey: passkey } as unknown as PlatformServices}
        location={{ pathname, search, origin: ORIGIN }}
        navigate={navigate} />
    </RuntimeContextProvider>,
  );
  return { platform, passkey, navigate };
}

async function press(name: string) {
  await act(async () => {
    fireEvent.click(screen.getByRole('button', { name }));
  });
}

describe('login of the platform administrators', () => {
  it('asks for a passkey when its button is pressed, and goes on', async () => {
    const { platform, passkey, navigate } = open();
    expect(screen.getByText('Platform administrator sign-in')).toBeTruthy();
    expect(platform.challenge).not.toHaveBeenCalled();

    await press(SIGN_IN);

    expect(passkey).toHaveBeenCalledWith(REQUEST);
    expect(platform.signIn).toHaveBeenCalledWith(ANSWER);
    expect(navigate).toHaveBeenCalledWith(`${ORIGIN}/oauth2/authorize?client_id=platform-console`);
    expect(screen.queryByRole('alert')).toBeNull();
  });

  it('asks nobody who they are and leads to no other login', () => {
    open();

    expect(document.querySelectorAll('input, a')).toHaveLength(0);
    expect(screen.getAllByRole('button').map((button) => button.textContent)).toEqual([SIGN_IN, RECOVER]);
    expect(document.body.textContent).toContain('Platform Console');
    expect(document.body.textContent).not.toMatch(/staff/i);
  });

  it.each([
    ['unsupported', /does not support passkeys/],
    ['cancelled', /Nothing was confirmed/],
    ['wrong_address', /do not work at this address/],
  ] as const)('says what to do when the browser gives no passkey: %s', async (failure, text) => {
    const { platform, navigate } = open({ askPasskey: async () => failure });

    await press(SIGN_IN);

    expect(screen.getByRole('alert').textContent).toMatch(text);
    expect(platform.signIn).not.toHaveBeenCalled();
    expect(navigate).not.toHaveBeenCalled();
  });

  it.each([
    ['login_refused', /was refused/],
    ['too_many_attempts', /Too many attempts/],
    ['unavailable', /unavailable right now/],
    ['network', /Network error/],
  ] as const)('says what to do when the server does not sign in: %s', async (error, text) => {
    const signIn = vi.fn<[PasskeyAnswer], ReturnType<PlatformLoginRepository['signIn']>>()
      .mockResolvedValueOnce(error)
      .mockResolvedValueOnce({ continueUrl: `${ORIGIN}/platform` });
    const { platform, navigate } = open({ repository: { signIn } });

    await press(SIGN_IN);
    expect(screen.getByRole('alert').textContent).toMatch(text);
    expect(navigate).not.toHaveBeenCalled();

    await press(SIGN_IN);
    expect(platform.challenge).toHaveBeenCalledTimes(2);
    expect(navigate).toHaveBeenCalledWith(`${ORIGIN}/platform`);
  });

  it('does not ask for a passkey without a challenge', async () => {
    const { passkey } = open({ repository: { challenge: async () => 'network' } });

    await press(SIGN_IN);

    expect(screen.getByRole('alert').textContent).toMatch(/Network error/);
    expect(passkey).not.toHaveBeenCalled();
  });

  it('leads whoever has no passkey left to the recovery', async () => {
    const { platform, navigate } = open();

    await press(RECOVER);

    expect(navigate).toHaveBeenCalledWith('/auth/platform/recovery');
    expect(platform.challenge).not.toHaveBeenCalled();
  });

  it('never goes on to another origin', async () => {
    const { navigate } = open({ repository: { signIn: async () => ({ continueUrl: 'https://attacker.example/' }) } });

    await press(SIGN_IN);

    expect(screen.getByRole('alert').textContent).toMatch(/unavailable right now/);
    expect(navigate).not.toHaveBeenCalled();
  });

  it.each([
    ['?reason=login_expired', /expired or finished in another window/],
    ['?reason=access_denied', /cannot use the platform console/],
    ['?reason=context_unavailable', /platform console is not available/],
    ['?reason=temporarily_unavailable', /unavailable right now/],
    ['?reason=%3Cscript%3E', /could not be completed/],
  ])('starts again after a login that was not completed: %s', async (search, text) => {
    const { navigate } = open({ pathname: '/auth/platform/error', search });
    expect(screen.getByText(text)).toBeTruthy();
    expect(document.body.textContent).not.toMatch(/staff/i);

    await press('Sign in again');

    expect(navigate).toHaveBeenCalledWith('/bff/platform/login');
  });

  it('says that somebody has signed out, and leads back to the login of this console only', async () => {
    const { navigate } = open({ pathname: '/auth/platform/signed-out' });
    expect(screen.getByText('Signed out')).toBeTruthy();
    expect(document.body.textContent).toContain('Platform Console');
    expect(document.body.textContent).not.toMatch(/staff/i);
    expect(document.querySelector('a, input')).toBeNull();

    await press('Sign in again');

    expect(navigate).toHaveBeenCalledWith('/bff/platform/login');
  });

  it('has all its texts in Chinese as well', () => {
    open({ language: 'zh-CN' });

    expect(screen.getByRole('button', { name: '用 passkey 登录' })).toBeTruthy();
    expect(document.body.textContent).toContain('平台控制台');
    expect(document.body.textContent).not.toMatch(/员工|platform\.[a-zA-Z]/);
  });
});
