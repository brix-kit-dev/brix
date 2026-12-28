import { describe, expect, it, vi } from 'vitest';
import { createPlatformAccountRepository } from './PlatformAccountRepository';

const PASSKEY = {
  id: 'a2V5', response: { clientDataJSON: 'Yw', attestationObject: 'YQ', transports: ['usb'] }, elsewhere: true,
};

function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
}

describe('createPlatformAccountRepository', () => {
  it('names the login that the page is about in every step', async () => {
    const fetchFn = vi.fn(async () => json({}))
      .mockResolvedValueOnce(json({ csrfToken: 'csrf', visitId: 'visit', email: 'admin@example.test', passkeys: [] }))
      .mockResolvedValueOnce(json({ publicKey: { challenge: 'Yw' } }))
      .mockResolvedValueOnce(json({}))
      .mockResolvedValueOnce(json({}))
      .mockResolvedValueOnce(json({ codesId: 'codes', codes: ['A-B'] }));
    const repository = createPlatformAccountRepository(fetchFn as unknown as typeof fetch);

    expect(await repository.account()).toMatchObject({ email: 'admin@example.test', passkeys: [] });
    expect(await repository.challenge()).toEqual({ publicKey: { challenge: 'Yw' } });
    expect(await repository.add(PASSKEY, 'Security key')).toEqual({});
    expect(await repository.remove('b2xk')).toEqual({});
    expect(await repository.codes()).toEqual({ codesId: 'codes', codes: ['A-B'] });
    expect(await repository.stored('codes')).toEqual({});

    const calls = fetchFn.mock.calls as unknown as [string, RequestInit & { headers: Record<string, string> }][];
    expect(calls.map(([url, init]) => [
      init.method, url, init.headers['X-CSRF-TOKEN'], init.body && JSON.parse(init.body as string),
    ])).toEqual([
      ['GET', '/auth/api/platform/account', undefined, undefined],
      ['POST', '/auth/api/platform/account/challenge', 'csrf', { visitId: 'visit' }],
      ['POST', '/auth/api/platform/account/passkey', 'csrf',
        { visitId: 'visit', label: 'Security key', id: PASSKEY.id, response: PASSKEY.response }],
      ['POST', '/auth/api/platform/account/passkey/removal', 'csrf', { visitId: 'visit', passkeyId: 'b2xk' }],
      ['POST', '/auth/api/platform/account/codes', 'csrf', { visitId: 'visit' }],
      ['POST', '/auth/api/platform/account/codes/stored', 'csrf', { visitId: 'visit', codesId: 'codes' }],
    ]);
    for (const [, init] of calls) {
      expect(init).toMatchObject({ credentials: 'same-origin', cache: 'no-store' });
    }
  });

  it.each([
    [json({ error: 'verification_needed', csrfToken: 'csrf' }, 401), 'verification_needed'],
    [json({ error: 'last_passkey' }, 409), 'last_passkey'],
    [json({ error: 'temporarily_unavailable' }, 503), 'unavailable'],
    [new Response('<html>', { status: 502 }), 'unavailable'],
    [new Response('', { status: 403 }), 'unavailable'],
  ])('says why nothing was done', async (response, error) => {
    const repository = createPlatformAccountRepository(async () => response);

    expect(await repository.account()).toEqual({ error });
  });

  it('says that there was no answer at all', async () => {
    const repository = createPlatformAccountRepository(async () => {
      throw new TypeError('Failed to fetch');
    });

    expect(await repository.remove('b2xk')).toEqual({ error: 'network' });
  });
});
