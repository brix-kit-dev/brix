import { act, configure, fireEvent, render, screen, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { RuntimeContextProvider } from '@brix-sdk/runtime-sdk-react';
import { HostedLoginApp } from './HostedLoginApp';
import type { PlatformServices } from './PlatformPages';
import { createHostedLoginRuntime } from '../runtime';
import type { NewPasskey, NewPasskeyFailure, PasskeyAnswer, PasskeyCreation, PasskeyRequest } from '../passkey';
import type { HostedLoginRepository } from '../repositories/HostedLoginRepository';
import type { HostedSetupRepository } from '../repositories/HostedSetupRepository';
import type {
  PlatformAccountReply, PlatformAccountRepository, PlatformPasskey,
} from '../repositories/PlatformAccountRepository';

// Nothing with a role is hidden on this page, and asking jsdom for the style of all that surrounds it takes seconds.
configure({ defaultHidden: true });

const ORIGIN = 'https://platform.example.test';
const REQUEST = { challenge: 'Y2hhbGxlbmdl' } as PasskeyRequest;
const ANSWER = { id: 'a2V5' } as PasskeyAnswer;
const PUBLIC_KEY = { challenge: 'Y2hhbGxlbmdl' } as PasskeyCreation;
const NEW_PASSKEY: NewPasskey = {
  id: 'bmV3', response: { clientDataJSON: 'Yw', attestationObject: 'YQ', transports: ['usb'] }, elsewhere: true,
};
const LAPTOP: PlatformPasskey = {
  id: 'laptop', label: 'Laptop', synced: true, current: true, registeredAt: '2026-12-28T06:07:00Z',
  lastUsedAt: '2026-12-29T06:07:00Z',
};
const KEY: PlatformPasskey = {
  id: 'key', label: 'Security key', synced: false, current: false, registeredAt: '2026-12-28T06:08:00Z',
};
const CODES = ['AAAAA-BBBBB', 'CCCCC-DDDDD'];
const VERIFY: PlatformAccountReply = { error: 'verification_needed' };
const CONFIRM = 'Confirm with a passkey';
const GO_ON = 'Go to the platform console';

/** The server: it keeps the passkeys, unless a test says otherwise. */
function server(passkeys: PlatformPasskey[], overrides: Partial<PlatformAccountRepository> = {}) {
  return {
    account: vi.fn(async (): Promise<PlatformAccountReply> => (
      {
        email: 'admin@example.test', passkeys: [...passkeys], recoveryCodesLeft: 9,
        recoveryCodesMadeAt: '2026-11-05T06:07:00Z', continueUrl: '/platform',
      }
    )),
    challenge: vi.fn(async (): Promise<PlatformAccountReply> => ({ publicKey: PUBLIC_KEY })),
    add: vi.fn(async ({ id }: NewPasskey, label: string): Promise<PlatformAccountReply> => {
      passkeys.push({ ...KEY, id, label });
      return {};
    }),
    remove: vi.fn(async (id: string): Promise<PlatformAccountReply> => {
      passkeys.splice(passkeys.findIndex((passkey) => passkey.id === id), 1);
      return {};
    }),
    codes: vi.fn(async (): Promise<PlatformAccountReply> => ({ codesId: 'codes', codes: CODES })),
    stored: vi.fn(async (): Promise<PlatformAccountReply> => ({})),
    ...overrides,
  };
}

async function open(account: PlatformAccountRepository, {
  pathname = '/auth/platform/account', language = 'en-US', created = NEW_PASSKEY, signIn = {},
}: {
  readonly pathname?: string;
  readonly language?: string;
  readonly created?: NewPasskey | NewPasskeyFailure;
  readonly signIn?: { readonly onlyPasskey?: boolean };
} = {}) {
  const login = {
    challenge: vi.fn(async () => REQUEST),
    signIn: vi.fn(async () => ({ continueUrl: `${ORIGIN}/oauth2/authorize?client_id=platform-console`, ...signIn })),
  };
  const askPasskey = vi.fn(async () => ANSWER);
  const createPasskey = vi.fn(async () => created);
  const navigate = vi.fn();
  await act(async () => {
    render(
      <RuntimeContextProvider value={createHostedLoginRuntime([language])}>
        <HostedLoginApp repository={{} as HostedLoginRepository} setupRepository={{} as HostedSetupRepository}
          platform={{ account, login, askPasskey, createPasskey } as unknown as PlatformServices}
          location={{ pathname, search: '', origin: ORIGIN }} navigate={navigate} />
      </RuntimeContextProvider>,
    );
  });
  return { login, createPasskey, navigate };
}

async function press(name: string) {
  await act(async () => {
    fireEvent.click(screen.getByRole('button', { name }));
  });
}

function passkeys(): HTMLElement[] {
  return within(screen.getByRole('list', { name: 'Passkeys' })).getAllByRole('listitem');
}

function page(): string {
  return document.body.textContent ?? '';
}

afterEach(() => vi.unstubAllGlobals());

describe('account page of a platform administrator', () => {
  it('asks for a passkey first, and then shows what is registered', async () => {
    const account = server([LAPTOP, KEY]);
    account.account.mockResolvedValueOnce(VERIFY);
    const { login, navigate } = await open(account);
    expect(screen.queryByRole('list')).toBeNull();

    await press(CONFIRM);

    expect(login.signIn).toHaveBeenCalledWith(ANSWER);
    expect(navigate).not.toHaveBeenCalled();
    expect(page()).toContain('admin@example.test');
    expect(passkeys().map((item) => item.querySelector('strong')?.textContent)).toEqual(['Laptop', 'Security key']);
    expect(passkeys()[0].textContent).toMatch(/Dec 2[89], 2026.*Last used.*Dec (29|30), 2026/);
    expect(passkeys()[0].textContent).toMatch(/Synced to your other devices.*Used for this sign-in/);
    expect(passkeys()[1].textContent).toMatch(/Not used yet.*On one device only/);
    expect(page()).toMatch(/Unused recovery codes: 9 \(generated Nov 5, 2026, .*\)/);
    expect(page()).not.toMatch(/This is your only one/);

    await press(GO_ON);
    expect(navigate).toHaveBeenCalledWith('/platform');
  });

  it('says why the passkey did not sign in', async () => {
    const account = server([LAPTOP]);
    account.account.mockResolvedValueOnce(VERIFY);
    const { login } = await open(account);
    login.signIn.mockResolvedValueOnce('login_refused' as never);

    await press(CONFIRM);

    expect(screen.getByRole('alert').textContent).toMatch(/was refused/);
    expect(account.account).toHaveBeenCalledTimes(1);
  });

  it('registers another passkey', async () => {
    const account = server([LAPTOP]);
    const { createPasskey } = await open(account);
    expect(page()).toMatch(/This is your only one/);
    expect(screen.queryByRole('button', { name: /^Remove/ })).toBeNull();

    fireEvent.change(screen.getByLabelText('Name (optional)'), { target: { value: ' Blue key ' } });
    await press('Register another one');

    expect(createPasskey).toHaveBeenCalledWith(PUBLIC_KEY);
    expect(account.add).toHaveBeenCalledWith(NEW_PASSKEY, 'Blue key');
    expect(passkeys()).toHaveLength(2);
    expect(page()).toMatch(/Your passkey is registered/);
    expect(page()).not.toMatch(/This is your only one/);
    expect(screen.getByLabelText('Name (optional)')).toHaveProperty('value', '');
  });

  it('calls a passkey after the thing that it is on when it gets no name', async () => {
    const account = server([LAPTOP]);
    await open(account);

    await press('Register another one');

    expect(account.add).toHaveBeenCalledWith(NEW_PASSKEY, 'Security key or phone');
  });

  it.each([
    ['cancelled', /Nothing was registered/],
    ['already_registered', /holds one of your passkeys already/],
  ] as const)('says what to do when the browser makes no passkey: %s', async (created, text) => {
    const account = server([LAPTOP]);
    await open(account, { created });

    await press('Register another one');

    expect(screen.getByRole('alert').textContent).toMatch(text);
    expect(account.add).not.toHaveBeenCalled();
    expect(passkeys()).toHaveLength(1);
  });

  it('shows the passkey that a device holds although the page did not know of it', async () => {
    const known = [LAPTOP];
    const account = server(known);
    await open(account, { created: 'already_registered' });
    known.push(KEY);

    await press('Register another one');

    expect(screen.getByRole('alert').textContent).toMatch(/holds one of your passkeys already/);
    expect(passkeys()).toHaveLength(2);
  });

  // Whether the server did it or not, its answer never arrived. The account knows.
  it.each(['network', 'unavailable'])('finds out what came of a change without an answer: %s', async (error) => {
    const known = [LAPTOP, KEY];
    const account = server(known);
    await open(account);

    account.add.mockResolvedValueOnce({ error });
    await press('Register another one');
    expect(screen.getByRole('alert').textContent)
      .toMatch(/(Network error|not available right now).*was not registered.*Register one again/);
    expect(page()).not.toMatch(/Your passkey is registered/);

    account.add.mockImplementationOnce(async ({ id }, label) => {
      known.push({ ...KEY, id, label });
      return { error };
    });
    await press('Register another one');
    expect(screen.getByRole('alert').textContent).toMatch(/Your passkey is registered/);
    expect(passkeys()).toHaveLength(3);

    account.remove.mockResolvedValueOnce({ error });
    await press('Remove Security key');
    await press('Remove it');
    expect(screen.getByRole('alert').textContent)
      .toMatch(/(Network error|not available right now).*was not removed/);
    expect(passkeys()).toHaveLength(3);

    account.remove.mockImplementationOnce(async (id) => {
      known.splice(known.findIndex((passkey) => passkey.id === id), 1);
      return { error };
    });
    await press('Remove Security key');
    await press('Remove it');
    expect(screen.getByRole('alert').textContent).toMatch(/The passkey is removed/);
    expect(passkeys()).toHaveLength(2);
  });

  // The device keeps what the browser has made, so whoever chose it once more would wonder why it does not work.
  it.each([
    ['passkey_refused', /did not pass the check.*was not registered/],
    ['too_many_attempts', /Too many attempts.*was not registered/],
    ['too_many_passkeys', /10 passkeys.*was not registered/],
    ['passkey_taken', /registered already\.$/],
  ])('says so when the passkey that the browser has made is not registered: %s', async (error, text) => {
    const account = server([LAPTOP]);
    account.add.mockResolvedValueOnce({ error });
    await open(account);

    await press('Register another one');
    expect(screen.getByRole('alert').textContent).toMatch(text);

    await press('Register another one');
    expect(screen.getByRole('alert').textContent).toMatch(/Your passkey is registered/);
  });

  // The login has ended meanwhile: the host was started anew, or somebody signed out in another tab.
  it('says what was not done when it asks for the passkey again', async () => {
    const account = server([LAPTOP, KEY], {
      add: vi.fn(async () => VERIFY), remove: vi.fn(async () => VERIFY), stored: vi.fn(async () => VERIFY),
    });
    await open(account);

    await press('Register another one');
    expect(screen.getByRole('alert').textContent).toMatch(/^\W*The passkey that you have just made was not registered/);
    await press(CONFIRM);
    expect(screen.getByRole('alert').textContent).toMatch(/was not registered/);

    await press('Remove Security key');
    await press('Remove it');
    expect(screen.getByRole('alert').textContent).toMatch(/^\W*The passkey was not removed/);
    await press(CONFIRM);

    await press('Generate new recovery codes');
    expect(screen.queryByRole('alert')).toBeNull();
    fireEvent.click(screen.getByRole('checkbox'));
    await press('Use these codes from now on');
    expect(screen.getByRole('alert').textContent).toMatch(/new recovery codes are not in use.*previous ones still work/);
    expect(page()).not.toContain(CODES[0]);
    await press(CONFIRM);
    expect(screen.getByRole('alert').textContent).toMatch(/new recovery codes are not in use/);
    expect(page()).toMatch(/Unused recovery codes: 9/);
  });

  it('says what nobody knows when it asks for the passkey again and there was no answer before', async () => {
    const account = server([LAPTOP, KEY]);
    await open(account);

    account.add.mockResolvedValueOnce({ error: 'network' });
    account.account.mockResolvedValueOnce(VERIFY);
    await press('Register another one');
    expect(screen.getByRole('alert').textContent).toMatch(/There was no answer.*Check the list of passkeys/);
    await press(CONFIRM);

    account.stored.mockResolvedValueOnce({ error: 'network' }).mockResolvedValueOnce(VERIFY);
    await press('Generate new recovery codes');
    fireEvent.click(screen.getByRole('checkbox'));
    await press('Use these codes from now on');
    await press('Use these codes from now on');
    expect(screen.getByRole('alert').textContent)
      .toMatch(/There was no answer.*may be in use already.*time at which.*Keep both/);
    await press(CONFIRM);
    expect(screen.getByRole('alert').textContent).toMatch(/may be in use already/);
  });

  // One view asks for the passkey and the other has the account, and each reason can come up in both.
  it.each(['en-US', 'zh-CN'])('has words for whatever is refused: %s', async (language) => {
    const account = server([LAPTOP, KEY]);
    const { login } = await open(account, { language });
    const [another, generate, confirm] = language === 'zh-CN'
      ? ['再登记一把', '生成新的恢复码', '用 passkey 确认'] : ['Register another one', 'Generate new recovery codes', CONFIRM];
    for (const error of ['visit_superseded', 'passkey_taken', 'passkey_refused', 'invalid_label', 'too_many_passkeys',
      'codes_replaced', 'last_passkey', 'too_many_attempts', 'unavailable', 'network', 'Forbidden']) {
      for (const then of [VERIFY, undefined]) {
        account.add.mockResolvedValueOnce({ error });
        if (then) {
          account.account.mockResolvedValueOnce(then);
        }
        await press(another);
        expect(screen.getAllByRole('alert')[0].textContent, error).toMatch(/[.。]$/);
        expect(page(), error).not.toMatch(/hostedLogin|platform\.[a-zA-Z]/);
        account.account.mockReset();
        account.account.mockResolvedValue({ email: 'admin@example.test', passkeys: [LAPTOP, KEY], recoveryCodesLeft: 9,
          recoveryCodesMadeAt: '2026-11-05T06:07:00Z' });
        const again = screen.queryByRole('button', { name: confirm });
        if (again) {
          login.signIn.mockResolvedValueOnce('cancelled' as never);
          await press(confirm);
          expect(page(), error).not.toMatch(/hostedLogin|platform\.[a-zA-Z]/);
          await press(confirm);
        }
        expect(screen.getByRole('button', { name: generate })).toBeTruthy();
      }
    }
  });

  it.each([
    ['lost', { error: 'network' }],
    ['there', {}],
  ])('says nothing of a change when it finds the account of somebody else, whether the answer was %s', async (_, reply) => {
    const account = server([LAPTOP, KEY], { remove: async () => reply });
    await open(account);
    account.account.mockResolvedValue({ email: 'another@example.test', passkeys: [{ ...LAPTOP, id: 'other' }] });

    await press('Remove Security key');
    await press('Remove it');

    expect(page()).toContain('another@example.test');
    expect(screen.getAllByRole('alert')[0].textContent).toMatch(/signed in again/);
    expect(page()).not.toMatch(/The passkey is removed|Network error/);
  });

  it('removes a passkey when that is confirmed', async () => {
    const account = server([LAPTOP, KEY]);
    await open(account);

    await press('Remove Security key');
    expect(account.remove).not.toHaveBeenCalled();
    expect(page()).toMatch(/end within 15 minutes/);
    expect(page()).not.toMatch(/you will sign in again/);
    await press('Cancel');
    expect(page()).not.toMatch(/end within 15 minutes/);

    await press('Remove Security key');
    await press('Remove it');

    expect(account.remove).toHaveBeenCalledWith('key');
    expect(passkeys()).toHaveLength(1);
    expect(page()).toMatch(/The passkey is removed/);
    expect(screen.queryByRole('button', { name: /^Remove/ })).toBeNull();
  });

  it('asks for another passkey after the one of this sign-in is removed', async () => {
    const account = server([LAPTOP, KEY]);
    await open(account);

    await press('Remove Laptop');
    expect(page()).toMatch(/you will sign in again/);
    account.account.mockResolvedValueOnce(VERIFY);
    await press('Remove it');

    expect(page()).toMatch(/The passkey is removed/);
    await press(CONFIRM);
    expect(passkeys()).toHaveLength(1);
    expect(page()).not.toMatch(/The passkey is removed/);
  });

  it('shows new recovery codes, which count once they are stored', async () => {
    const account = server([LAPTOP, KEY]);
    await open(account);

    await press('Generate new recovery codes');
    expect(Array.from(screen.getByRole('list', { name: 'Recovery codes' }).children, (item) => item.textContent))
      .toEqual(CODES);
    expect(page()).toMatch(/Your previous codes work until/);
    expect(screen.getByRole('button', { name: 'Use these codes from now on' })).toHaveProperty('disabled', true);
    expect(account.stored).not.toHaveBeenCalled();

    fireEvent.click(screen.getByRole('checkbox'));
    await press('Use these codes from now on');

    expect(account.stored).toHaveBeenCalledWith('codes');
    expect(page()).toMatch(/The new recovery codes are in use/);
    expect(page()).not.toContain(CODES[0]);
  });

  it.each(['network', 'unavailable'])('does not say which codes work before it knows: %s', async (error) => {
    const account = server([LAPTOP, KEY]);
    account.stored.mockResolvedValueOnce({ error });
    await open(account);
    await press('Generate new recovery codes');
    fireEvent.click(screen.getByRole('checkbox'));

    await press('Use these codes from now on');
    expect(screen.getByRole('alert').textContent).toMatch(/may be in use already.*again in a moment.*Keep both/);
    expect(page()).toContain(CODES[0]);

    // The rate limiter answers this time, and still nobody knows.
    account.stored.mockResolvedValueOnce({ error: 'too_many_attempts' });
    await press('Use these codes from now on');
    expect(screen.getByRole('alert').textContent).toMatch(/may be in use already/);

    account.account.mockResolvedValueOnce({
      passkeys: [LAPTOP, KEY], recoveryCodesLeft: 10, recoveryCodesMadeAt: '2026-12-28T06:07:00Z',
    });
    await press('Cancel');
    expect(page()).not.toContain(CODES[0]);
    expect(page()).toMatch(/Unused recovery codes: 10 \(generated Dec 28, 2026/);
    expect(screen.getByRole('alert').textContent).toMatch(/The new recovery codes are in use/);
  });

  it('says that the previous codes work when it finds out that nothing has changed', async () => {
    const account = server([LAPTOP, KEY]);
    account.stored.mockResolvedValueOnce({ error: 'network' });
    await open(account);
    await press('Generate new recovery codes');
    fireEvent.click(screen.getByRole('checkbox'));
    await press('Use these codes from now on');

    await press('Cancel');

    expect(screen.getByRole('alert').textContent).toMatch(/^\W*The new recovery codes are not in use/);
  });

  it('says whose codes it shows when somebody else has signed in before it knows', async () => {
    const account = server([LAPTOP, KEY], { stored: vi.fn(async () => ({ error: 'network' })) });
    await open(account);
    await press('Generate new recovery codes');
    fireEvent.click(screen.getByRole('checkbox'));
    await press('Use these codes from now on');
    account.account.mockResolvedValue({ email: 'another@example.test', passkeys: [LAPTOP, KEY], recoveryCodesLeft: 3 });

    await press('Cancel');

    expect(page()).toContain('another@example.test');
    expect(screen.getByRole('alert').textContent).toMatch(/signed in again/);
  });

  it('is back at once when the person wants no new codes after all', async () => {
    const account = server([LAPTOP, KEY]);
    await open(account);
    await press('Generate new recovery codes');

    await press('Cancel');

    expect(page()).not.toContain(CODES[0]);
    expect(passkeys()).toHaveLength(2);
    expect(account.account).toHaveBeenCalledTimes(1);
  });

  it('says which codes work when the new ones came too late', async () => {
    const account = server([LAPTOP, KEY], { stored: vi.fn(async () => ({ error: 'codes_replaced' })) });
    await open(account);
    await press('Generate new recovery codes');
    fireEvent.click(screen.getByRole('checkbox'));

    await press('Use these codes from now on');

    expect(screen.getByRole('alert').textContent).toMatch(/ones that work are those generated at the time that this page shows/);
    expect(passkeys()).toHaveLength(2);
  });

  it('asks for the passkey again when the last sign-in is too old', async () => {
    const account = server([LAPTOP, KEY]);
    account.codes.mockResolvedValueOnce(VERIFY);
    await open(account);

    await press('Generate new recovery codes');
    expect(page()).toMatch(/more than 5 minutes/);
    expect(screen.queryByRole('alert')).toBeNull();

    await press(CONFIRM);
    await press('Generate new recovery codes');
    expect(page()).toContain(CODES[0]);
  });

  it('shows the account anew when somebody has signed in again in this browser', async () => {
    const account = server([LAPTOP, KEY]);
    account.remove.mockResolvedValueOnce({ error: 'visit_superseded' });
    await open(account);
    account.account.mockResolvedValueOnce({ email: 'other@example.test', passkeys: [KEY], recoveryCodesLeft: 0 });

    await press('Remove Security key');
    await press('Remove it');

    expect(page()).toContain('other@example.test');
    expect(screen.getAllByRole('alert')[0].textContent).toMatch(/signed in again in this browser/);
    expect(page()).toMatch(/You have no recovery codes left/);
  });

  it('leaves for the console only once', async () => {
    const { navigate } = await open(server([LAPTOP, KEY]));

    await press(GO_ON);
    await press(GO_ON);

    expect(navigate).toHaveBeenCalledTimes(1);
  });

  it('tries again when the account cannot be read', async () => {
    const account = server([LAPTOP]);
    account.account.mockResolvedValueOnce({ error: 'unavailable' });
    await open(account);
    expect(screen.getByRole('alert').textContent).toMatch(/cannot be read right now/);

    await press('Try again');

    expect(passkeys()).toHaveLength(1);
  });

  it('is where whoever has only one passkey registers the second, right after the login', async () => {
    const account = server([LAPTOP]);
    const { navigate } = await open(account, { pathname: '/auth/platform/login', signIn: { onlyPasskey: true } });

    await press('Sign in with a passkey');
    expect(page()).toMatch(/You have only one passkey/);
    expect(navigate).not.toHaveBeenCalled();
    expect(account.account).not.toHaveBeenCalled();

    await press('Register a second one');
    await press('Register another one');
    expect(passkeys()).toHaveLength(2);

    await press(GO_ON);
    expect(navigate).toHaveBeenCalledWith(`${ORIGIN}/oauth2/authorize?client_id=platform-console`);
  });

  it('is passed over by whoever wants to register the second passkey later', async () => {
    const { navigate } = await open(server([LAPTOP]), {
      pathname: '/auth/platform/login', signIn: { onlyPasskey: true },
    });

    await press('Sign in with a passkey');
    await press('Later, go to the platform console');

    expect(navigate).toHaveBeenCalledWith(`${ORIGIN}/oauth2/authorize?client_id=platform-console`);
  });

  it('has all its texts in Chinese as well', async () => {
    const account = server([LAPTOP, KEY]);
    account.account.mockResolvedValueOnce(VERIFY);
    await open(account, { language: 'zh-CN' });
    expect(page()).not.toMatch(/platform\.[a-zA-Z]/);

    await press('用 passkey 确认');
    await press('移除 Laptop');
    expect(page()).toContain('账号安全');
    expect(page()).not.toMatch(/platform\.[a-zA-Z]/);
    await press('取消');
    await press('生成新的恢复码');
    expect(page()).not.toMatch(/platform\.[a-zA-Z]/);
  });
});
