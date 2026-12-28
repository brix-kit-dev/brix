import { describe, expect, it, vi } from 'vitest';
import { createPlatformLoginRepository } from './PlatformLoginRepository';
import type { PasskeyAnswer } from '../passkey';

const URL_OF_THE_LOGIN = '/auth/api/platform/login';
const CONTINUE = { continueUrl: 'https://platform.example.test/oauth2/authorize?client_id=platform-console' };
const REQUEST = { challenge: 'Yw', rpId: 'platform.example.test', timeout: 300_000, userVerification: 'required' };
const ANSWER: PasskeyAnswer = {
  id: 'a2V5', response: { clientDataJSON: 'Yw', authenticatorData: 'YQ', signature: 'cw', userHandle: 'dQ' },
};

function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
}

describe('createPlatformLoginRepository', () => {
  it('asks for a challenge and sends the answer with the CSRF token that came with it', async () => {
    const fetchFn = vi.fn(async (_input: RequestInfo | URL, init?: RequestInit) => init?.method === 'POST'
      ? json(CONTINUE)
      : json({ csrfToken: 'csrf-1', publicKey: REQUEST }));
    const repository = createPlatformLoginRepository(fetchFn);

    expect(await repository.challenge()).toEqual(REQUEST);
    expect(await repository.signIn(ANSWER)).toEqual({ ...CONTINUE, onlyPasskey: false });

    expect(fetchFn.mock.calls.map(([url]) => url)).toEqual([URL_OF_THE_LOGIN, URL_OF_THE_LOGIN]);
    const init = fetchFn.mock.calls[1][1] as RequestInit;
    expect(init).toMatchObject({ method: 'POST', credentials: 'same-origin', cache: 'no-store' });
    expect(init.headers).toMatchObject({ 'X-CSRF-TOKEN': 'csrf-1', 'Content-Type': 'application/json' });
    expect(JSON.parse(String(init.body))).toEqual(ANSWER);
  });

  it('says when the person has no other passkey', async () => {
    const repository = createPlatformLoginRepository(vi.fn(async () => json({ ...CONTINUE, onlyPasskey: true })));

    expect(await repository.signIn(ANSWER)).toEqual({ ...CONTINUE, onlyPasskey: true });
  });

  it.each([
    [401, { error: 'login_refused' }, 'login_refused'],
    [429, { error: 'too_many_attempts' }, 'too_many_attempts'],
    [503, { error: 'temporarily_unavailable' }, 'unavailable'],
    [403, null, 'unavailable'],
    [200, {}, 'unavailable'],
  ])('reads an answer with status %i', async (status, body, error) => {
    const repository = createPlatformLoginRepository(vi.fn(async () => json(body, status)));

    expect(await repository.challenge()).toBe(error);
    expect(await repository.signIn(ANSWER)).toBe(error);
  });

  it('knows a page from a proxy and a server that does not answer', async () => {
    const proxy = createPlatformLoginRepository(vi.fn(async () => new Response('<html>', { status: 502 })));
    const nobody = createPlatformLoginRepository(vi.fn(async () => {
      throw new TypeError('Failed to fetch');
    }));

    expect(await proxy.challenge()).toBe('unavailable');
    expect(await nobody.signIn(ANSWER)).toBe('network');
  });
});
