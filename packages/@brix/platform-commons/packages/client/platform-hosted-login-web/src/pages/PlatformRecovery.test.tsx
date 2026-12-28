import { act, fireEvent, render, screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { RuntimeContextProvider } from '@brix-sdk/runtime-sdk-react';
import { HostedLoginApp } from './HostedLoginApp';
import type { PlatformServices } from './PlatformPages';
import { createHostedLoginRuntime } from '../runtime';
import type { HostedLoginRepository } from '../repositories/HostedLoginRepository';
import type { HostedSetupRepository } from '../repositories/HostedSetupRepository';
import type { PlatformRecoveryRepository } from '../repositories/PlatformRecoveryRepository';

const EMAIL = 'admin@example.test';
const CODE = 'AAAAA-BBBBB-CCCCC-DDDDD-EEEEE';
const SEND = 'Send the setup link';

function open({ sendLink = async () => null, language = 'en-US' }: {
  readonly sendLink?: PlatformRecoveryRepository['sendLink'];
  readonly language?: string;
} = {}) {
  const recovery = { sendLink: vi.fn(sendLink) };
  const navigate = vi.fn();
  render(
    <RuntimeContextProvider value={createHostedLoginRuntime([language])}>
      <HostedLoginApp repository={{} as HostedLoginRepository} setupRepository={{} as HostedSetupRepository}
        platform={{ recovery } as unknown as PlatformServices}
        location={{ pathname: '/auth/platform/recovery', search: '', origin: 'https://platform.example.test' }}
        navigate={navigate} />
    </RuntimeContextProvider>,
  );
  return { sendLink: recovery.sendLink, navigate };
}

const field = (label: string | RegExp) => screen.getByLabelText<HTMLInputElement>(label);

function type(email: string, code: string) {
  fireEvent.change(field(/^Registered email/), { target: { value: email } });
  fireEvent.change(field(/^Recovery code/), { target: { value: code } });
}

async function press(name: string) {
  await act(async () => {
    fireEvent.click(screen.getByRole('button', { name }));
  });
}

describe('recovery of a platform administrator', () => {
  it('has the link sent for the address and a code, and says what comes next', async () => {
    const { sendLink } = open();

    type(` ${EMAIL} `, ` ${CODE} `);
    await press(SEND);

    expect(sendLink).toHaveBeenCalledWith(EMAIL, CODE);
    expect(screen.getByRole('heading', { level: 2 }).textContent).toBe('The setup link is on its way');
    // The button that had the focus is gone: a screen reader reads on from here.
    expect(document.activeElement).toBe(screen.getByRole('heading', { level: 2 }));
    expect(document.body.textContent).toMatch(/within 1 hour/);
    expect(document.body.textContent).toMatch(/enter the same recovery code once more/);
    // It is no longer good for a second mail.
    expect(document.body.textContent).toMatch(/use another recovery code/);
    expect(document.querySelectorAll('input')).toHaveLength(0);
    expect(document.body.textContent).not.toContain(CODE);
  });

  it('sends once, however often the button is pressed', async () => {
    let answer: (error: null) => void = () => undefined;
    const { sendLink } = open({ sendLink: () => new Promise((resolve) => { answer = resolve; }) });
    type(EMAIL, CODE);
    const form = field(/^Recovery code/).form!;

    await act(async () => {
      fireEvent.submit(form);
      fireEvent.submit(form);
    });
    await act(async () => answer(null));

    expect(sendLink).toHaveBeenCalledTimes(1);
    expect(screen.getByRole('heading', { level: 2 }).textContent).toBe('The setup link is on its way');
  });

  it('waits for both, and takes the Enter key', async () => {
    const { sendLink } = open();
    const enter = (label: RegExp) => act(async () => {
      fireEvent.submit(field(label).closest('form')!);
    });
    expect(screen.getByRole('button', { name: SEND })).toHaveProperty('disabled', true);

    type(EMAIL, ' ');
    await enter(/^Registered email/);
    expect(sendLink).not.toHaveBeenCalled();

    type(EMAIL, CODE);
    await enter(/^Recovery code/);
    expect(sendLink).toHaveBeenCalledTimes(1);
  });

  it.each([
    ['recovery_refused', /email address or the recovery code is not right/],
    ['too_many_attempts', /Too many attempts/],
    ['unavailable', /not available right now.*mailbox first.*same recovery code.*your operators/],
    ['not_sent', /no link was sent.*same recovery code.*your operators/],
    ['answer_lost', /look into your mailbox first/],
  ] as const)('says what to do when no link was sent, and keeps what was typed: %s', async (error, text) => {
    open({ sendLink: async () => error });

    type(EMAIL, CODE);
    await press(SEND);

    expect(screen.getByRole('alert').textContent).toMatch(text);
    expect(field(/^Registered email/).value).toBe(EMAIL);
    expect(field(/^Recovery code/).value).toBe(CODE);
  });

  it('gives a code to no spell checker and to no password manager, and no keyboard corrects it', () => {
    open();

    // A field takes the last two from its form, and from nothing else around it.
    const form = field(/^Recovery code/).form!;
    expect(['spellcheck', 'autocapitalize', 'autocorrect'].map((name) => form.getAttribute(name)))
      .toEqual(['false', 'characters', 'off']);
    expect(field(/^Recovery code/).autocomplete).toBe('off');
  });

  it('leads back to the login of the platform, and nowhere else', async () => {
    const { navigate } = open();
    expect(document.body.textContent).toContain('Platform Console');
    expect(document.body.textContent).not.toMatch(/staff/i);
    expect(document.querySelectorAll('a')).toHaveLength(0);

    await press('Back to sign-in');

    expect(navigate).toHaveBeenCalledWith('/bff/platform/login');
  });

  it('has all its texts in Chinese as well', async () => {
    open({ language: 'zh-CN' });
    const seen = [document.body.textContent];

    fireEvent.change(field(/^登记的邮箱/), { target: { value: EMAIL } });
    fireEvent.change(field(/^恢复码/), { target: { value: CODE } });
    await press('寄送设置链接');
    seen.push(document.body.textContent);

    expect(seen.join('\n')).not.toMatch(/员工|platform\.[a-zA-Z]/);
    expect(seen.at(-1)).toContain('设置链接已寄出');
  });
});
