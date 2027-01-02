import { describe, expect, it, vi } from 'vitest';
import { createHostedLoginRepository } from './HostedLoginRepository';

function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
}

describe('createHostedLoginRepository', () => {
  it('sends the login session CSRF token with every step, same-origin only', async () => {
    const fetchFn = vi.fn(async (input: RequestInfo | URL) => String(input).endsWith('/state')
      ? json({ step: 'identify', csrfToken: 'csrf-1' })
      : json({ step: 'password' }));
    const repository = createHostedLoginRepository(fetchFn);

    await repository.state();
    const next = await repository.identify('staff@example.test');

    expect(next.step).toBe('password');
    const [url, init] = fetchFn.mock.calls[1] as [string, RequestInit];
    expect(url).toBe('/auth/api/identify');
    expect(init.credentials).toBe('same-origin');
    expect(init.headers).toMatchObject({ 'X-CSRF-TOKEN': 'csrf-1' });
    expect(JSON.parse(String(init.body))).toEqual({ identifier: 'staff@example.test' });
  });

  it('reads what an invitation is for, and joins the tenant where it is none that the page knows', async () => {
    const invitation = { id: 'an invitation', tenantName: 'New Clinic', inviteeEmail: 'someone@clinic.test' };
    for (const [answered, kind] of [['MEMBER', 'MEMBER'], ['FIRST_OWNER', 'FIRST_OWNER'],
      ['PATIENT', 'MEMBER'], [undefined, 'MEMBER']]) {
      const repository = createHostedLoginRepository(vi.fn(async () =>
        json({ step: 'password', invitation: { ...invitation, kind: answered } })));

      expect((await repository.openInvitation('a token')).invitation).toEqual({ ...invitation, kind });
    }
  });

  it('sends what somebody accepts an invitation with to that invitation, never to the login', async () => {
    const fetchFn = vi.fn(async () => json({ step: 'totp' }));
    const repository = createHostedLoginRepository(fetchFn);

    await repository.invitation();
    await repository.acceptPassword('an invitation', 'a password');
    await repository.acceptTotp('an invitation', '123456');

    expect(fetchFn.mock.calls.map(([path, init]: any[]) => [init.method, path, init.body])).toEqual([
      ['GET', '/auth/api/invitation', undefined],
      ['POST', '/auth/api/invitation/password', '{"invitationId":"an invitation","password":"a password"}'],
      ['POST', '/auth/api/invitation/totp', '{"invitationId":"an invitation","code":"123456"}'],
    ]);
  });

  it('reads whose confirmation it is', async () => {
    const confirmation = { account: 'staff@example.test', contextId: 'a context' };
    const fetchFn = vi.fn(async () => json({ step: 'password', confirmation }));

    expect(await createHostedLoginRepository(fetchFn).confirm())
      .toMatchObject({ step: 'password', confirmation });
    expect(fetchFn).toHaveBeenCalledWith('/auth/api/verify', expect.objectContaining({ method: 'POST' }));
  });

  it('sends what somebody confirms with to the confirmation, never to the login', async () => {
    const fetchFn = vi.fn(async () => json({ step: 'totp' }));
    const repository = createHostedLoginRepository(fetchFn);

    await repository.confirmPassword('a context', 'a password');
    await repository.confirmTotp('123456');

    expect(fetchFn.mock.calls.map(([path, init]: any[]) => [path, init.body])).toEqual([
      ['/auth/api/verify/password', '{"contextId":"a context","password":"a password"}'],
      ['/auth/api/verify/totp', '{"code":"123456"}'],
    ]);
  });

  it('reports throttling and rejected requests without a step', async () => {
    const throttled = createHostedLoginRepository(vi.fn(async () => json({ error: 'too_many_requests' }, 429)));
    const rejected = createHostedLoginRepository(vi.fn(async () => new Response('Forbidden', { status: 403 })));

    expect(await throttled.password('x')).toEqual({ error: 'too_many_attempts' });
    expect(await rejected.password('x')).toEqual({ error: 'unavailable' });
  });
});
