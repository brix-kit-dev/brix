import { act, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { RuntimeContextProvider } from '@brix-sdk/runtime-sdk-react';
import { HostedLoginApp } from './HostedLoginApp';
import type { PlatformServices } from './PlatformPages';
import { createHostedLoginRuntime } from '../runtime';
import type { CreatePasskey, NewPasskey, PasskeyCreation } from '../passkey';
import type { HostedLoginRepository } from '../repositories/HostedLoginRepository';
import type { HostedSetupRepository } from '../repositories/HostedSetupRepository';
import type { PlatformSetupReply, PlatformSetupRepository } from '../repositories/PlatformSetupRepository';

const TOKEN = 'one-time-setup-token';
const PUBLIC_KEY = { challenge: 'Y2hhbGxlbmdl' } as PasskeyCreation;
const PASSKEY: NewPasskey = {
  id: 'a2V5', response: { clientDataJSON: 'Yw', attestationObject: 'YQ', transports: ['internal'] }, elsewhere: false,
};
const CODES = ['AAAAA-BBBBB', 'CCCCC-DDDDD'];
const OTHER_CODES = ['EEEEE-FFFFF', 'GGGGG-HHHHH'];
const USED_CODE = 'JJJJJ-KKKKK';
const UNDER_WAY: PlatformSetupReply = {
  step: 'passkeys', email: 'admin@example.test', firstSetup: true, passkeys: [], codesShown: false,
};

/** The server: it keeps the passkeys and gives other codes each time, unless a test says otherwise. */
function server(overrides: Partial<PlatformSetupRepository> = {}, begun: PlatformSetupReply = UNDER_WAY) {
  let passkeys = begun.passkeys ?? [];
  let shown = 0;
  return {
    state: vi.fn(async (): Promise<PlatformSetupReply> => ({ step: 'start' })),
    check: vi.fn(async (): Promise<PlatformSetupReply> => ({ ...begun, passkeys })),
    start: vi.fn(async (): Promise<PlatformSetupReply> => begun),
    confirm: vi.fn(async (): Promise<PlatformSetupReply> => ({ ...begun, step: 'passkeys' })),
    challenge: vi.fn(async (): Promise<PlatformSetupReply> => ({ publicKey: PUBLIC_KEY })),
    add: vi.fn(async (_: NewPasskey, label: string): Promise<PlatformSetupReply> => {
      passkeys = [...passkeys, label];
      return { ...begun, step: 'passkeys', passkeys };
    }),
    codes: vi.fn(async (): Promise<PlatformSetupReply> => {
      shown += 1;
      return { codesId: `codes-${shown}`, codes: shown === 1 ? CODES : OTHER_CODES };
    }),
    complete: vi.fn(async (): Promise<PlatformSetupReply> => ({ step: 'done' })),
    ...overrides,
  };
}

async function open(setup: PlatformSetupRepository, {
  token = TOKEN, create = async () => PASSKEY, language = 'en-US',
}: { readonly token?: string | null; readonly create?: CreatePasskey; readonly language?: string } = {}) {
  const createPasskey = vi.fn(create);
  const navigate = vi.fn();
  await act(async () => {
    render(
      <RuntimeContextProvider value={createHostedLoginRuntime([language])}>
        <HostedLoginApp repository={{} as HostedLoginRepository} setupRepository={{} as HostedSetupRepository}
          platform={{ setup, createPasskey } as unknown as PlatformServices}
          location={{ pathname: '/auth/platform/setup', search: '', origin: 'https://platform.example.test' }}
          navigate={navigate} linkToken={token} />
      </RuntimeContextProvider>,
    );
  });
  return { createPasskey, navigate };
}

async function press(name: string) {
  await act(async () => {
    fireEvent.click(screen.getByRole('button', { name }));
  });
}

function heading(): string | null {
  return screen.getByRole('heading', { level: 2 }).textContent;
}

function items(name: string) {
  return Array.from(screen.getByRole('list', { name }).children, (item) => item.textContent);
}

const store = () => act(async () => {
  fireEvent.click(screen.getByRole('checkbox'));
});

afterEach(() => vi.unstubAllGlobals());

describe('setup of a platform administrator', () => {
  it('registers a passkey, shows the recovery codes and completes once they are stored', async () => {
    const setup = server();
    const { createPasskey, navigate } = await open(setup);
    expect(setup.start).toHaveBeenCalledWith(TOKEN);
    expect(heading()).toBe('Register your first passkey');
    expect(document.body.textContent).toContain('admin@example.test');
    expect(screen.queryByRole('button', { name: 'Continue' })).toBeNull();

    fireEvent.change(screen.getByLabelText('Name (optional)'), { target: { value: ' Office computer ' } });
    await press('Register a passkey');
    expect(createPasskey).toHaveBeenCalledWith(PUBLIC_KEY);
    expect(setup.add).toHaveBeenCalledWith(PASSKEY, 'Office computer');
    expect(items('Your passkeys')).toEqual(['Office computer']);
    expect(heading()).toBe('Register a spare one (recommended)');

    await press('Continue without');
    expect(items('Recovery codes')).toEqual(CODES);
    expect(document.body.textContent).not.toMatch(/shown before/);
    const complete = screen.getByRole('button', { name: 'Complete setup' });
    expect(complete).toHaveProperty('disabled', true);

    await store();
    await press('Complete setup');
    expect(setup.complete).toHaveBeenCalledWith('codes-1');
    expect(heading()).toBe('Setup complete');
    expect(document.body.textContent).not.toContain(CODES[0]);
    expect(document.body.textContent).not.toMatch(/previous passkeys/);

    await press('Sign in');
    expect(navigate).toHaveBeenCalledWith('/bff/platform/login');
  });

  it('takes a second passkey, and no third', async () => {
    vi.stubGlobal('navigator', { userAgent: 'Mozilla/5.0 (Windows NT 10.0; Win64; x64)' });
    const passkeys = [PASSKEY, { ...PASSKEY, elsewhere: true }];
    await open(server(), { create: async () => passkeys.shift()! });

    await press('Register a passkey');
    expect(items('Your passkeys')).toEqual(['Windows']);
    await press('Register another one');

    expect(items('Your passkeys')).toEqual(['Windows', 'Security key or phone']);
    expect(heading()).toBe('Both passkeys are ready');
    expect(screen.queryByRole('textbox')).toBeNull();
    expect(screen.getAllByRole('button').map((button) => button.textContent)).toEqual(['Continue']);
  });

  it('says what a person who was set up before loses', async () => {
    await open(server({}, { ...UNDER_WAY, firstSetup: false }));
    expect(document.body.textContent).toMatch(/previous passkeys and recovery codes stop working/);
    expect(document.body.textContent).toMatch(/the new passkey replaces the previous one at once/);

    await press('Register a passkey');
    await press('Continue without');
    await store();
    await press('Complete setup');

    expect(document.body.textContent).toMatch(/previous passkeys and recovery codes have stopped working/);
  });

  it('goes on where it was when the page is loaded again, with other codes', async () => {
    const setup = server({
      state: vi.fn(async () => ({ ...UNDER_WAY, passkeys: ['Windows'], codesShown: true })),
    });
    await open(setup, { token: null });
    expect(setup.start).not.toHaveBeenCalled();
    expect(items('Your passkeys')).toEqual(['Windows']);

    await press('Continue without');

    expect(document.body.textContent).toMatch(/codes that were shown before do not work any more/);
  });

  it('begins anew with a link, whatever this browser was doing', async () => {
    const setup = server({ state: vi.fn(async () => ({ ...UNDER_WAY, passkeys: ['Windows'] })) });

    await open(setup);

    expect(setup.start).toHaveBeenCalledWith(TOKEN);
    expect(heading()).toBe('Register your first passkey');
  });

  it('asks for the recovery code first when the link was asked for with one', async () => {
    const setup = server({}, { ...UNDER_WAY, step: 'code', firstSetup: false });
    await open(setup);
    expect(heading()).toBe('Enter the same recovery code once more');
    expect(document.body.textContent).toContain('admin@example.test');
    expect(screen.getAllByRole('button').map((button) => button.textContent)).toEqual(['Continue']);
    expect(screen.getByRole('button', { name: 'Continue' })).toHaveProperty('disabled', true);

    fireEvent.change(screen.getByLabelText(/^Recovery code/), { target: { value: ` ${USED_CODE} ` } });
    await press('Continue');

    expect(setup.confirm).toHaveBeenCalledWith(USED_CODE);
    expect(heading()).toBe('Register your first passkey');
    expect(document.body.textContent).not.toContain(USED_CODE);
  });

  it.each([
    ['code_refused', /not the recovery code that this link was asked for with/],
    ['too_many_attempts', /Too many attempts/],
    ['network', /Network error/],
  ])('keeps the code that was typed when it is not taken: %s', async (error, text) => {
    const setup = server({ confirm: async () => ({ error }) }, { ...UNDER_WAY, step: 'code' });
    await open(setup);
    const code = screen.getByLabelText<HTMLInputElement>(/^Recovery code/);
    fireEvent.change(code, { target: { value: USED_CODE } });

    await act(async () => {
      fireEvent.submit(code.closest('form')!);
    });

    expect(screen.getByRole('alert').textContent).toMatch(text);
    expect(code.value).toBe(USED_CODE);
    expect(['spellcheck', 'autocapitalize', 'autocorrect'].map((name) => code.form!.getAttribute(name)))
      .toEqual(['false', 'characters', 'off']);
  });

  it('is over when the link stopped working before the code came', async () => {
    const setup = server({ confirm: async () => ({ error: 'setup_invalid' }) }, { ...UNDER_WAY, step: 'code' });
    await open(setup);
    fireEvent.change(screen.getByLabelText(/^Recovery code/), { target: { value: USED_CODE } });

    await press('Continue');

    expect(heading()).toBe('This setup link does not work');
  });

  it.each([
    ['a link without a token', {}, null],
    ['a link that is no good', { start: async () => ({ error: 'setup_invalid' }) }, TOKEN],
  ])('cannot begin with %s, and leads to the login', async (_, overrides, token) => {
    const { navigate } = await open(server(overrides), { token });
    expect(heading()).toBe('This setup link does not work');

    await press('Sign in');

    expect(navigate).toHaveBeenCalledWith('/bff/platform/login');
  });

  it.each([
    // Not to reload the page, as the steps say: the link would be gone with it.
    ['unavailable', /not available right now.*if you close this page, open it from the email again/],
    ['network', /Network error/],
    ['too_many_attempts', /Too many attempts/],
  ])('keeps the link for another try when the server cannot be asked: %s', async (error, text) => {
    const start = vi.fn<[string], Promise<PlatformSetupReply>>()
      .mockResolvedValueOnce({ error })
      .mockResolvedValueOnce(UNDER_WAY);
    await open(server({ start }));
    expect(heading()).toBe('The setup cannot be opened right now');
    expect(screen.getByRole('alert').textContent).toMatch(text);

    await press('Try again');

    expect(start.mock.calls).toEqual([[TOKEN], [TOKEN]]);
    expect(heading()).toBe('Register your first passkey');
  });

  it('says that nothing from this page works when the link was used elsewhere meanwhile', async () => {
    const { navigate } = await open(server({ complete: async () => ({ error: 'setup_void' }) }));
    await press('Register a passkey');
    await press('Continue without');
    await store();

    await press('Complete setup');

    expect(heading()).toBe('This setup did not take effect');
    expect(document.body.textContent).toMatch(/passkeys and the recovery codes from this page do not work/);
    expect(document.body.textContent).not.toMatch(/just completed/);
    await press('Sign in');
    expect(navigate).toHaveBeenCalledWith('/bff/platform/login');
  });

  it('says that the setup was started again in another tab', async () => {
    await open(server({ challenge: async () => ({ error: 'setup_superseded' }) }));

    await press('Register a passkey');

    expect(heading()).toBe('The setup was started again in another tab');
    expect(document.body.textContent).toMatch(/open the link in the email again/);
    expect(screen.queryByRole('button')).toBeNull();
  });

  it('does not say that nothing was set up when the time is over or the server was restarted', async () => {
    const { navigate } = await open(server({ complete: async () => ({ error: 'setup_expired' }) }));
    await press('Register a passkey');
    await press('Continue without');
    await store();

    await press('Complete setup');

    expect(heading()).toBe('This setup was interrupted');
    expect(document.body.textContent)
      .toMatch(/pressed "Complete setup" before.*sign in first.*keep the recovery codes.*open the link in the email again/);
    await press('Sign in');
    expect(navigate).toHaveBeenCalledWith('/bff/platform/login');
  });

  it.each([
    ['cancelled', /Nothing was registered/],
    ['already_registered', /already holds the first passkey/],
    ['not_for_login', /cannot be used to sign in here/],
    ['unsupported', /does not support passkeys/],
    ['wrong_address', /do not work at this address/],
  ] as const)('says what to do when the browser makes no passkey: %s', async (failure, text) => {
    const setup = server();
    await open(setup, { create: async () => failure });

    await press('Register a passkey');

    expect(screen.getByRole('alert').textContent).toMatch(text);
    expect(setup.add).not.toHaveBeenCalled();
    expect(screen.getByRole('button', { name: 'Register a passkey' })).toHaveProperty('disabled', false);
  });

  it.each([
    ['at once', async () => PASSKEY, 1],
    ['at the next try, when the device already has it', async () => 'already_registered' as const, 0],
  ])('shows a passkey that was registered though its answer was lost: %s', async (_, create, sent) => {
    // The server took the passkey; what it said never arrived.
    const add = vi.fn(async (): Promise<PlatformSetupReply> => ({ error: 'network' }));
    const check = async () => ({ ...UNDER_WAY, passkeys: ['Windows'] });
    await open(server({ add, check }), { create });

    await press('Register a passkey');

    expect(add).toHaveBeenCalledTimes(sent);
    expect(items('Your passkeys')).toEqual(['Windows']);
    expect(heading()).toBe('Register a spare one (recommended)');
    expect(screen.queryByRole('alert')).toBeNull();
  });

  it.each([
    ['the server has none', { ...UNDER_WAY }],
    ['the server cannot be asked', { error: 'network' }],
  ])('says that a passkey was not registered when %s', async (_, reply) => {
    await open(server({ add: async () => ({ error: 'network' }), check: async () => reply as PlatformSetupReply }));
    fireEvent.change(screen.getByLabelText('Name (optional)'), { target: { value: 'Office computer' } });

    await press('Register a passkey');

    expect(screen.getByRole('alert').textContent).toMatch(/Network error/);
    expect(heading()).toBe('Register your first passkey');
    expect(screen.getByLabelText('Name (optional)')).toHaveProperty('value', 'Office computer');
  });

  it.each([
    ['the answer was lost', async () => PASSKEY],
    ['the device already has it', async () => 'already_registered' as const],
  ])('does not go over to the setup that another tab has begun: %s', async (_, create) => {
    await open(server({
      add: async () => ({ error: 'network' }), check: async () => ({ error: 'setup_superseded' }),
    }), { create });

    await press('Register a passkey');

    expect(heading()).toBe('The setup was started again in another tab');
  });

  it('keeps the name when the server refuses the passkey', async () => {
    const add = vi.fn<[NewPasskey, string], Promise<PlatformSetupReply>>()
      .mockResolvedValue({ error: 'passkey_refused' });
    await open(server({ add }));
    fireEvent.change(screen.getByLabelText('Name (optional)'), { target: { value: 'Office computer' } });

    await press('Register a passkey');

    expect(screen.getByRole('alert').textContent).toMatch(/did not pass the checks/);
    expect(screen.getByLabelText('Name (optional)')).toHaveProperty('value', 'Office computer');
  });

  it('shows the codes that count when others were made in another tab', async () => {
    const complete = vi.fn<[string], Promise<PlatformSetupReply>>()
      .mockResolvedValueOnce({ error: 'codes_replaced' })
      .mockResolvedValueOnce({ step: 'done' });
    await open(server({ complete }));
    await press('Register a passkey');
    await press('Continue without');
    await store();

    await press('Complete setup');
    expect(items('Recovery codes')).toEqual(OTHER_CODES);
    expect(document.body.textContent).toMatch(/Those recovery codes do not work any more/);
    expect(screen.getByRole('checkbox')).toHaveProperty('checked', false);

    await store();
    await press('Complete setup');
    expect(complete.mock.calls).toEqual([['codes-1'], ['codes-2']]);
    expect(heading()).toBe('Setup complete');
  });

  it('asks for another passkey when somebody else has this one', async () => {
    await open(server({ complete: async () => ({ error: 'passkey_taken' }) }));
    await press('Register a passkey');
    await press('Continue without');
    await store();

    await press('Complete setup');

    expect(heading()).toBe('Register your first passkey');
    expect(screen.queryByRole('list', { name: 'Your passkeys' })).toBeNull();
    expect(screen.getByRole('alert').textContent).toMatch(/registered for another account/);
  });

  it.each([
    ['Register another one', { challenge: async () => ({ step: 'done' as const }) }],
    ['Continue without', { codes: async () => ({ step: 'done' as const }) }],
  ])('hears at any step that the setup is complete: %s', async (button, overrides) => {
    // The page was loaded again after its last press was not answered; the server has found out what came of that.
    const state = async () => ({ ...UNDER_WAY, firstSetup: false, passkeys: ['Windows'], codesShown: true });
    await open(server({ state, ...overrides }), { token: null });

    await press(button);

    expect(heading()).toBe('Setup complete');
    expect(document.body.textContent).toMatch(/recovery codes work from now on.*only the last one works/);
    expect(document.body.textContent).toMatch(/previous passkeys and recovery codes have stopped working/);
  });

  it('says which codes work when those of another tab were set up', async () => {
    await open(server({ complete: async () => ({ step: 'done', otherCodes: true }) }));
    await press('Register a passkey');
    await press('Continue without');
    await store();

    await press('Complete setup');

    expect(heading()).toBe('Setup complete');
    expect(screen.getByRole('alert').textContent).toMatch(/codes that you stored from this page do not work/);
    expect(document.body.textContent).not.toMatch(/recovery codes work from now on.*only the last one works/);
  });

  it.each(['network', 'unavailable'])('is completed by the second press when the first answer was lost: %s', async (error) => {
    const complete = vi.fn<[string], Promise<PlatformSetupReply>>()
      .mockResolvedValueOnce({ error })
      .mockResolvedValueOnce({ step: 'done' });
    await open(server({ complete }));
    await press('Register a passkey');
    await press('Continue without');
    await store();

    await press('Complete setup');
    expect(items('Recovery codes')).toEqual(CODES);
    expect(screen.getByRole('alert').textContent).toMatch(/may be complete already.*press "Complete setup" again.*Keep the codes/);

    await press('Complete setup');
    expect(heading()).toBe('Setup complete');
    expect(document.body.textContent).toMatch(/recovery codes work from now on.*only the last one works/);
  });

  it.each([
    ['copied', async () => undefined, /^Copied$/],
    ['not copied', async () => { throw new Error('denied'); }, /could not be copied/],
  ])('copies the codes, one in a line: %s', async (_, writeText, text) => {
    const copy = vi.fn<[string], Promise<undefined>>(writeText);
    vi.stubGlobal('navigator', { userAgent: '', clipboard: { writeText: copy } });
    await open(server());
    await press('Register a passkey');
    expect(items('Your passkeys')).toEqual(['This device']);
    await press('Continue without');

    await press('Copy all');

    expect(copy).toHaveBeenCalledWith(CODES.join('\n'));
    expect(screen.getByRole('status').textContent).toMatch(text);
  });

  it('has all its texts in Chinese as well', async () => {
    const seen: (string | null)[] = [];
    const look = () => seen.push(document.body.textContent);
    await open(server({}, { ...UNDER_WAY, step: 'code', firstSetup: false }), { language: 'zh-CN' });
    look();
    fireEvent.change(screen.getByLabelText(/^恢复码/), { target: { value: USED_CODE } });
    await press('下一步');
    look();
    await press('登记 passkey');
    look();
    await press('再登记一把');
    look();
    await press('下一步');
    look();
    await store();
    await press('完成设置');
    look();

    expect(seen.join('\n')).not.toMatch(/setup\.|platform\.[a-zA-Z]|员工/);
    expect(seen.at(-1)).toContain('设置完成');
  });
});
