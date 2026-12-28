import { describe, expect, it, vi } from 'vitest';
import { createPlatformSetupRepository } from './PlatformSetupRepository';

const TOKEN = 'one-time-setup-token';
const PASSKEY = {
  id: 'a2V5', response: { clientDataJSON: 'Yw', attestationObject: 'YQ', transports: ['usb'] }, elsewhere: true,
};

function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
}

function requests(fetchFn: ReturnType<typeof vi.fn>) {
  return fetchFn.mock.calls.map(([url, init]) => [
    init.method, url, init.headers['X-CSRF-TOKEN'], init.body && JSON.parse(init.body),
  ]);
}

describe('createPlatformSetupRepository', () => {
  it('sends the token once and names the setup in every step after it', async () => {
    const fetchFn = vi.fn()
      .mockResolvedValueOnce(json({ step: 'passkeys', csrfToken: 'csrf', setupId: 'an older setup' }))
      .mockResolvedValueOnce(json({ step: 'passkeys', setupId: 'setup', email: 'admin@example.test', passkeys: [] }))
      .mockResolvedValueOnce(json({ publicKey: { challenge: 'Yw' } }))
      .mockResolvedValueOnce(json({ step: 'passkeys', setupId: 'setup', passkeys: ['Security key'] }))
      .mockResolvedValueOnce(json({ codesId: 'codes', codes: ['A-B'] }))
      .mockResolvedValueOnce(json({ step: 'done' }));
    const repository = createPlatformSetupRepository(fetchFn);

    await repository.state();
    expect(await repository.start(TOKEN)).toMatchObject({ step: 'passkeys', email: 'admin@example.test' });
    expect(await repository.challenge()).toEqual({ publicKey: { challenge: 'Yw' } });
    expect(await repository.add(PASSKEY, 'Security key')).toMatchObject({ passkeys: ['Security key'] });
    expect(await repository.codes()).toEqual({ codesId: 'codes', codes: ['A-B'] });
    expect(await repository.complete('codes')).toEqual({ step: 'done' });

    expect(requests(fetchFn)).toEqual([
      ['GET', '/auth/api/platform/setup', undefined, undefined],
      ['POST', '/auth/api/platform/setup', 'csrf', { token: TOKEN }],
      ['POST', '/auth/api/platform/setup/challenge', 'csrf', { setupId: 'setup' }],
      ['POST', '/auth/api/platform/setup/passkey', 'csrf',
        { setupId: 'setup', label: 'Security key', id: PASSKEY.id, response: PASSKEY.response }],
      ['POST', '/auth/api/platform/setup/codes', 'csrf', { setupId: 'setup' }],
      ['POST', '/auth/api/platform/setup/complete', 'csrf', { setupId: 'setup', codesId: 'codes' }],
    ]);
    for (const [, init] of fetchFn.mock.calls) {
      expect(init).toMatchObject({ credentials: 'same-origin', cache: 'no-store' });
    }
  });

  it('does not go over to another setup that this browser has begun', async () => {
    const fetchFn = vi.fn()
      .mockResolvedValueOnce(json({ step: 'start', csrfToken: 'csrf' }))
      .mockResolvedValueOnce(json({ step: 'passkeys', setupId: 'setup' }))
      .mockResolvedValueOnce(json({ step: 'passkeys', setupId: 'setup', passkeys: ['Key'] }))
      .mockResolvedValueOnce(json({ step: 'passkeys', setupId: 'another', passkeys: ['Key'] }))
      .mockResolvedValueOnce(json({ step: 'done', setupId: 'another' }))
      .mockResolvedValueOnce(json({ step: 'start' }))
      .mockResolvedValueOnce(json({ error: 'setup_superseded' }, 409));
    const repository = createPlatformSetupRepository(fetchFn);
    await repository.state();
    await repository.start(TOKEN);

    expect(await repository.check()).toMatchObject({ step: 'passkeys', passkeys: ['Key'] });
    expect(await repository.check()).toEqual({ error: 'setup_superseded' });
    expect(await repository.check(), 'complete').toEqual({ error: 'setup_superseded' });
    expect(await repository.check(), 'none').toMatchObject({ step: 'start' });
    expect(await repository.codes()).toEqual({ error: 'setup_superseded' });
    expect(requests(fetchFn).at(-1)).toEqual(
      ['POST', '/auth/api/platform/setup/codes', 'csrf', { setupId: 'setup' }]);
  });

  it('sends the recovery code that the link was asked for with, and names the setup', async () => {
    const fetchFn = vi.fn()
      .mockResolvedValueOnce(json({ step: 'start', csrfToken: 'csrf' }))
      .mockResolvedValueOnce(json({ step: 'code', setupId: 'setup', email: 'admin@example.test' }))
      .mockResolvedValueOnce(json({ step: 'passkeys', setupId: 'setup', passkeys: [] }));
    const repository = createPlatformSetupRepository(fetchFn);
    await repository.state();
    await repository.start(TOKEN);

    expect(await repository.confirm('A-B')).toMatchObject({ step: 'passkeys' });

    expect(requests(fetchFn).at(-1))
      .toEqual(['POST', '/auth/api/platform/setup/code', 'csrf', { setupId: 'setup', code: 'A-B' }]);
  });

  it.each([
    [json({ error: 'setup_expired' }, 409), 'setup_expired'],
    [json({ error: 'setup_invalid' }, 404), 'setup_invalid'],
    [json({ error: 'slow down' }, 429), 'too_many_attempts'],
    [json({ error: 'temporarily_unavailable' }, 503), 'unavailable'],
    [new Response('<html>Bad gateway</html>', { status: 502 }), 'unavailable'],
    [new Response('', { status: 403 }), 'unavailable'],
    [new Response('not json', { status: 200 }), 'unavailable'],
  ])('gives a stable code for an answer that is no step: %#', async (response, error) => {
    const repository = createPlatformSetupRepository(vi.fn(async () => response));

    expect(await repository.codes()).toEqual({ error });
  });

  it('says that there was no answer', async () => {
    const repository = createPlatformSetupRepository(vi.fn(async () => {
      throw new TypeError('Failed to fetch');
    }));

    expect(await repository.state()).toEqual({ error: 'network' });
  });
});
