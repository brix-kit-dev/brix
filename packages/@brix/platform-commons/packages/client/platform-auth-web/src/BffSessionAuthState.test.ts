import { afterEach, describe, expect, it, vi } from 'vitest';
import { AuthCapabilityImpl } from './AuthCapabilityImpl';
import { createBffSessionAuthState } from './BffSessionAuthState';
import { createBffTenantCapability } from './BffTenantCapability';

const SESSION = {
  authenticated: true,
  csrfToken: 'csrf-1',
  identity: { id: '21', email: 'staff@example.test', username: 'staff' },
  context: { kind: 'actor', tenantId: '42', tenantName: 'Clinic', contextId: 'ctx-1', memberType: 'MEMBER' },
  permissions: ['tenant:profile:read'],
  contexts: [
    { contextId: 'ctx-1', memberId: '7', tenantId: '42', tenantCode: 'clinic', tenantName: 'Clinic', memberType: 'MEMBER', current: true },
    { contextId: 'ctx-2', memberId: '9', tenantId: '43', tenantCode: 'hospital', tenantName: 'Hospital', memberType: 'OWNER', current: false },
  ],
  authentication: { acr: 'brix:aal2', amr: ['pwd', 'otp'], authTime: '2026-10-23T09:00:00Z' },
  expiresAt: '2026-10-23T21:00:00Z',
};

function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
}

describe('createBffSessionAuthState', () => {
  it('takes the place of the page that sends somebody to the login, so that Back leads past it', async () => {
    const replace = vi.fn();
    vi.stubGlobal('window', { location: { pathname: '/platform/tenants', search: '?page=2', replace } });
    try {
      await createBffSessionAuthState({ fetchFn: vi.fn(async () => json({ authenticated: false })) }).login();
    } finally {
      vi.unstubAllGlobals();
    }

    expect(replace.mock.calls).toEqual([['/bff/login?returnTo=%2Fplatform%2Ftenants%3Fpage%3D2']]);
  });

  it('takes identity, context and permissions from the BFF session and holds no token', async () => {
    const fetchFn = vi.fn(async () => json(SESSION));
    const state = createBffSessionAuthState({ fetchFn, navigate: vi.fn() });
    const auth = new AuthCapabilityImpl(state);

    expect(await state.load()).toBe(true);

    expect(fetchFn).toHaveBeenCalledWith('/bff/session', expect.objectContaining({ credentials: 'same-origin' }));
    expect(auth.isAuthenticated()).toBe(true);
    expect(auth.getToken()).toBeNull();
    expect(auth.getVerifiedActorContext()).toMatchObject({ kind: 'actor', tenantId: '42', subjectId: '21' });
    expect(auth.hasPermission('tenant:profile:read')).toBe(true);
    expect(auth.canAccessRoute({
      allowedContexts: ['actor'],
      tenantContext: 'required',
      permissions: ['tenant:member:read'],
    })).toMatchObject({ allowed: false, reason: 'permission_denied' });
    expect(state.csrfToken()).toBe('csrf-1');
  });

  it('is anonymous when the BFF says that there is no session', async () => {
    const state = createBffSessionAuthState({ fetchFn: vi.fn(async () => json({ authenticated: false })), navigate: vi.fn() });
    expect(await state.load()).toBe(false);
    expect(new AuthCapabilityImpl(state).isAuthenticated()).toBe(false);
    expect(new AuthCapabilityImpl(state).canAccessRoute({ allowedContexts: ['actor'] }).reason).toBe('anonymous');
    expect(state.csrfToken()).toBeNull();
  });

  it.each<[string, () => Promise<Response>]>([
    ['nobody answers', async () => { throw new TypeError('Failed to fetch'); }],
    ['the session store is down', async () => json({ error: 'temporarily_unavailable' }, 503)],
    ['somebody asks too often', async () => json({ error: 'too_many_requests' }, 429)],
    ['the answer is a page', async () => new Response('<!doctype html>', { status: 200 })],
    ['the answer says nothing of a session', async () => json({})],
    ['the session is of nobody', async () => json({ ...SESSION, identity: {} })],
    ['the session of a tenant names none', async () => json({ ...SESSION, context: { kind: 'actor' } })],
    ['the session is of another kind', async () => json({ ...SESSION, context: { kind: 'subject', tenantId: '42' } })],
  ])('does not take it for signed out when %s', async (_, answer) => {
    const state = createBffSessionAuthState({ fetchFn: vi.fn(answer), navigate: vi.fn() });
    const changes = vi.fn();
    state.subscribeAuthChange?.(changes);
    await expect(state.load()).rejects.toThrow('BFF_SESSION_UNAVAILABLE');
    expect(changes, 'nobody hears that the user is signed out').not.toHaveBeenCalled();
  });

  it('says what the BFF answered, so that a host without one can be told from one that is down', async () => {
    const asked = (answer: () => Promise<Response>) =>
      createBffSessionAuthState({ fetchFn: vi.fn(answer), navigate: vi.fn() }).load();
    await expect(asked(async () => json({}, 404))).rejects.toMatchObject({ status: 404 });
    await expect(asked(async () => json({}, 503))).rejects.toMatchObject({ status: 503 });
    await expect(asked(async () => { throw new TypeError('Failed to fetch'); })).rejects.toMatchObject({ status: 0 });
  });

  it('does not wait without end for a BFF that takes the call and never answers', async () => {
    vi.useFakeTimers();
    try {
      const fetchFn = vi.fn((_: RequestInfo | URL, init?: RequestInit) => new Promise<Response>((_resolve, reject) => {
        init?.signal?.addEventListener('abort', () => reject(new DOMException('aborted', 'AbortError')));
      }));
      const state = createBffSessionAuthState({ fetchFn, navigate: vi.fn() });
      const session = expect(state.load()).rejects.toThrow('BFF_SESSION_UNAVAILABLE');
      const logout = expect(state.logout?.()).rejects.toThrow('BFF_LOGOUT_FAILED');
      await vi.advanceTimersByTimeAsync(30_000);
      await session;
      await logout;
    } finally {
      vi.useRealTimers();
    }
  });

  it("takes a platform administrator's session, which has no tenant", async () => {
    const fetchFn = vi.fn(async () => json({
      authenticated: true,
      csrfToken: 'csrf-p',
      identity: { id: '1', email: 'admin@example.test', username: 'admin' },
      context: { kind: 'platform' },
      permissions: ['platform:tenant:read'],
      expiresAt: '2026-10-23T21:00:00Z',
    }));
    const state = createBffSessionAuthState({
      sessionUrl: '/bff/platform/session',
      loginUrl: '/bff/platform/login',
      logoutUrl: '/bff/platform/logout',
      fetchFn,
      navigate: vi.fn(),
    });
    const auth = new AuthCapabilityImpl(state);
    expect(await state.load()).toBe(true);
    expect(fetchFn).toHaveBeenCalledWith('/bff/platform/session', expect.anything());
    expect(auth.isAuthenticated()).toBe(true);
    expect(auth.getToken()).toBeNull();
    expect(auth.getCurrentTenant()).toBeNull();
    expect(auth.getActiveContext()).toMatchObject({ kind: 'platform', subjectId: '1' });
    expect(auth.canAccessRoute({
      allowedContexts: ['platform'], tenantContext: 'forbidden', permissions: ['platform:tenant:read'],
    }).allowed).toBe(true);
    expect(auth.canAccessRoute({ allowedContexts: ['actor'], tenantContext: 'required' }).allowed).toBe(false);
  });

  it('logs out through the BFF with the CSRF token and sends logins to the BFF', async () => {
    const fetchFn = vi.fn(async () => json(SESSION));
    const navigate = vi.fn();
    const state = createBffSessionAuthState({ fetchFn, navigate });
    await state.load();

    fetchFn.mockImplementation(async () => json({ loggedOut: true }));
    await state.logout?.();
    state.redirectToLogin('/tenant/members?page=2');

    expect(fetchFn).toHaveBeenLastCalledWith('/bff/logout', expect.objectContaining({
      method: 'POST',
      headers: expect.objectContaining({ 'X-Brix-CSRF': 'csrf-1' }),
    }));
    expect(new AuthCapabilityImpl(state).isAuthenticated()).toBe(false);
    expect(navigate).toHaveBeenCalledWith('/bff/login?returnTo=%2Ftenant%2Fmembers%3Fpage%3D2');
  });

  it.each<[string, () => Promise<Response>]>([
    ['nobody answers', async () => { throw new TypeError('Failed to fetch'); }],
    ['the login cannot be ended for now', async () => json({ error: 'temporarily_unavailable' }, 503)],
    ['the session is another one by now', async () => json({ error: 'csrf_invalid' }, 403)],
    ['somebody else answers with a page', async () => new Response('<!doctype html>', { status: 200 })],
  ])('is not signed out when %s', async (_, answer) => {
    const fetchFn = vi.fn(async () => json(SESSION));
    const state = createBffSessionAuthState({ fetchFn, navigate: vi.fn() });
    await state.load();
    fetchFn.mockImplementation(answer);
    await expect(state.logout?.()).rejects.toThrow('BFF_LOGOUT_FAILED');
    expect(new AuthCapabilityImpl(state).isAuthenticated()).toBe(true);
    expect(state.csrfToken()).toBe('csrf-1');
  });

  it('switches contexts through the BFF and only follows same-origin redirects', async () => {
    const origin = 'https://console.example.test';
    const fetchFn = vi.fn(async (input: RequestInfo | URL) => String(input) === '/bff/session'
      ? json(SESSION)
      : json({ redirect: `${origin}/oauth2/authorize?prompt=none` }));
    const navigate = vi.fn();
    const state = createBffSessionAuthState({ fetchFn, navigate, origin });
    await state.load();

    await state.switchContext('ctx-2', '/tenant');

    expect(fetchFn).toHaveBeenLastCalledWith('/bff/switch', expect.objectContaining({
      method: 'POST',
      headers: expect.objectContaining({ 'X-Brix-CSRF': 'csrf-1' }),
      body: JSON.stringify({ contextId: 'ctx-2', returnTo: '/tenant' }),
    }));
    expect(navigate).toHaveBeenCalledWith(`${origin}/oauth2/authorize?prompt=none`);

    fetchFn.mockImplementation(async () => json({ redirect: 'https://attacker.example/x' }));
    await expect(state.switchContext('ctx-2', '/tenant')).rejects.toThrow('context_switch_failed');
    fetchFn.mockImplementation(async () => json({ error: 'context_not_available' }, 403));
    await expect(state.switchContext('ctx-x', '/tenant')).rejects.toThrow('context_not_available');
    expect(navigate).toHaveBeenCalledTimes(1);
  });

  it('exposes the current and available Actor contexts as the tenant capability', async () => {
    const fetchFn = vi.fn(async () => json(SESSION));
    const state = createBffSessionAuthState({ fetchFn, navigate: vi.fn() });
    const tenants = createBffTenantCapability(state, () => '/tenant');
    const changes = vi.fn();
    tenants.onTenantChange(changes);

    await state.load();

    expect(tenants.getCurrentTenantId()).toBe('42');
    expect(tenants.getCurrentContext?.()).toMatchObject({ role: 'actor', contextId: 'ctx-1', refId: '7', roleType: 'MEMBER' });
    expect(tenants.getAvailableContexts?.().map((context) => context.tenant.name)).toEqual(['Clinic', 'Hospital']);
    expect(changes).toHaveBeenCalledWith(expect.objectContaining({ tenantId: '42' }));
  });
});

describe('going on with another session of the same person', () => {
  const ADMINISTRATOR = {
    ...SESSION,
    context: { kind: 'platform' },
    contexts: undefined,
    authentication: { acr: 'brix:aal2-phr', amr: ['hwk', 'user'], authTime: '2026-12-31T01:00:00Z' },
  };
  const AGAIN = {
    ...ADMINISTRATOR, csrfToken: 'csrf-2',
    authentication: { ...ADMINISTRATOR.authentication, authTime: '2026-12-31T01:06:00Z' },
  };

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  async function loadedWith(session: unknown, confirmUrl?: string) {
    vi.stubGlobal('window', {
      location: { pathname: '/platform/tenants', search: '?page=2' },
      addEventListener: vi.fn(), removeEventListener: vi.fn(),
    });
    const fetchFn = vi.fn(async () => json(session));
    const navigate = vi.fn();
    const state = createBffSessionAuthState({ fetchFn, navigate, confirmUrl });
    await state.load();
    const changes = vi.fn();
    state.subscribeAuthChange(changes);
    return { state, fetchFn, navigate, changes };
  }

  it('takes over the CSRF token and says when they have proved who they are', async () => {
    const { state, fetchFn, changes } = await loadedWith(ADMINISTRATOR);
    expect(await state.renew()).toBe(Date.parse('2026-12-31T01:00:00Z'));
    expect(changes, 'it is the same session').not.toHaveBeenCalled();

    fetchFn.mockImplementation(async () => json(AGAIN));

    expect(await state.renew()).toBe(Date.parse('2026-12-31T01:06:00Z'));
    expect(state.csrfToken()).toBe('csrf-2');
    expect(changes).toHaveBeenCalledTimes(1);
  });

  it('takes over the role that they have been given meanwhile, with its permissions', async () => {
    const { state, fetchFn, changes } = await loadedWith(SESSION);
    fetchFn.mockImplementation(async () => json({
      ...SESSION, context: { ...SESSION.context, memberType: 'ADMIN' },
      permissions: ['tenant:member:invite', 'tenant:profile:read'],
    }));

    expect(await state.renew()).not.toBeNull();

    expect(new AuthCapabilityImpl(state).hasPermission('tenant:member:invite')).toBe(true);
    expect(state.getAuthState().user?.roles).toEqual(['ADMIN']);
    expect(changes).toHaveBeenCalledTimes(1);
  });

  it('keeps the permissions while the BFF cannot read them, and takes over that there are none', async () => {
    const { state, fetchFn, changes } = await loadedWith(SESSION);
    const mayRead = () => new AuthCapabilityImpl(state).hasPermission('tenant:profile:read');
    fetchFn.mockImplementation(async () => json({ ...SESSION, permissions: undefined }));

    expect(await state.renew()).not.toBeNull();
    expect(mayRead()).toBe(true);
    expect(changes).not.toHaveBeenCalled();

    fetchFn.mockImplementation(async () => json({ ...SESSION, permissions: [] }));
    await state.renew();
    expect(mayRead()).toBe(false);
  });

  it.each([
    ['of somebody else', ADMINISTRATOR, { ...AGAIN, identity: { id: '22' } }],
    ['of the same person in another tenant', SESSION, {
      ...SESSION, csrfToken: 'csrf-2', context: { ...SESSION.context, tenantId: '43', contextId: 'ctx-2' },
    }],
    ['of nobody', ADMINISTRATOR, { authenticated: false }],
  ])('takes over no session %s', async (_, before, after) => {
    const { state, fetchFn, navigate, changes } = await loadedWith(before);
    fetchFn.mockImplementation(async () => json(after));

    expect(await state.renew()).toBeNull();

    expect(state.csrfToken()).toBe('csrf-1');
    expect(changes).not.toHaveBeenCalled();
    expect(navigate).not.toHaveBeenCalled();
  });

  it('stays as it is while the BFF says nothing', async () => {
    const { state, fetchFn } = await loadedWith(ADMINISTRATOR);
    fetchFn.mockImplementation(async () => json({ error: 'temporarily_unavailable' }, 503));

    await expect(state.renew()).rejects.toThrow('BFF_SESSION_UNAVAILABLE');

    expect(state.csrfToken()).toBe('csrf-1');
  });

  it('asks somebody to confirm who they are only at a console that has a page for it', () => {
    expect(createBffSessionAuthState().confirmation).toBeNull();
    expect(createBffSessionAuthState({ confirmUrl: '/auth/platform/verify' }).confirmation?.step()).toBeNull();
  });

  it.each([
    ['somebody else', { ...AGAIN, identity: { id: '22' } }],
    ['nobody', { authenticated: false }],
  ])('loads the page anew when %s is signed in by the time of the answer', async (_, after) => {
    const { state, fetchFn, navigate } = await loadedWith(ADMINISTRATOR, '/auth/platform/verify');
    fetchFn.mockImplementation(async () => json(after));

    expect(await state.confirmation?.ask()).toBe(false);

    expect(navigate.mock.calls).toEqual([['/platform/tenants?page=2']]);
  });
});
