import { afterEach, describe, expect, it, vi } from 'vitest';

import { HttpCapabilityImpl } from './HttpCapabilityImpl';
import { HttpError, HttpErrorCode, type HttpResponse } from './interface';

describe('HttpCapabilityImpl error metadata', () => {
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it('preserves the original request config on non-2xx responses', async () => {
    const fetchMock = vi.fn(async () => new Response(JSON.stringify({ message: 'expired' }), {
      status: 401,
      statusText: 'Unauthorized',
      headers: { 'Content-Type': 'application/json' },
    }));
    vi.stubGlobal('fetch', fetchMock);

    const http = new HttpCapabilityImpl({
      baseURL: '/api',
      authTokenProvider: () => 'expired-token',
    });

    let caught: unknown;
    try {
      await http.get('/platform/admins', { page: 0, size: 20 });
    } catch (error) {
      caught = error;
    }

    expect(caught).toBeInstanceOf(HttpError);
    const httpError = caught as HttpError;
    expect(httpError.status).toBe(401);
    expect(httpError.config).toMatchObject({
      url: '/platform/admins',
      method: 'GET',
      params: { page: 0, size: 20 },
    });
  });

  it('does not override an explicit per-request Authorization header', async () => {
    const fetchMock = vi.fn(async () => new Response(JSON.stringify({ ok: true }), {
      status: 200,
      statusText: 'OK',
      headers: { 'Content-Type': 'application/json' },
    }));
    vi.stubGlobal('fetch', fetchMock);

    const http = new HttpCapabilityImpl({
      baseURL: '/api',
      authTokenProvider: () => 'session-token',
    });

    await http.request({
      url: '/tenant/first-owner-invitations/accept',
      method: 'POST',
      headers: {
        Authorization: 'Bearer identity-token',
      },
      data: { invitationToken: 'raw-token' },
    });

    const request = fetchMock.mock.calls[0]?.[1] as RequestInit;
    expect(request.headers).toMatchObject({
      Authorization: 'Bearer identity-token',
    });
  });
});

describe('HttpCapabilityImpl BFF session requests', () => {
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  function okFetch() {
    const fetchMock = vi.fn(async () => new Response(JSON.stringify({ ok: true }), {
      status: 200,
      headers: { 'Content-Type': 'application/json' },
    }));
    vi.stubGlobal('fetch', fetchMock);
    return fetchMock;
  }

  it('sends the CSRF token on state-changing requests only and never a bearer token', async () => {
    const fetchMock = okFetch();
    const http = new HttpCapabilityImpl({
      baseURL: '/api',
      csrfTokenProvider: () => 'csrf-1',
    });

    await http.get('/tenant/session');
    await http.post('/tenant/members', { email: 'a@example.test' });
    await http.delete('/tenant/members/1');

    const [get, post, del] = fetchMock.mock.calls.map(call => call[1] as RequestInit);
    expect(get.headers).not.toHaveProperty('X-Brix-CSRF');
    expect(post.headers).toMatchObject({ 'X-Brix-CSRF': 'csrf-1' });
    expect(del.headers).toMatchObject({ 'X-Brix-CSRF': 'csrf-1' });
    for (const request of [get, post, del]) {
      expect(request.headers).not.toHaveProperty('Authorization');
      expect(request.credentials).toBe('same-origin');
    }
  });

  it('omits the CSRF header while the session has no token', async () => {
    const fetchMock = okFetch();
    const http = new HttpCapabilityImpl({ baseURL: '/api', csrfTokenProvider: () => null });

    await http.post('/tenant/members', {});

    expect((fetchMock.mock.calls[0]?.[1] as RequestInit).headers).not.toHaveProperty('X-Brix-CSRF');
  });
});

describe('HttpCapabilityImpl response interceptors', () => {
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  const conflict = new HttpError('HTTP 409: ', HttpErrorCode.SERVER_ERROR, { status: 409 });

  function answering(...interceptors: ((error: unknown) => HttpResponse<unknown>)[]) {
    vi.stubGlobal('fetch', vi.fn(async () => new Response('{}', {
      status: 401, headers: { 'Content-Type': 'application/json' },
    })));
    const http = new HttpCapabilityImpl({ baseURL: '/api' });
    for (const onResponseError of interceptors) {
      http.addResponseInterceptor({ onResponse: (response) => response, onResponseError });
    }
    return http;
  }

  it('gives the caller what an interceptor has put in the place of a failure', async () => {
    const http = answering(() => ({ data: { id: '7' }, status: 200, statusText: '', headers: {} }));

    expect(await http.get('/platform/tenants')).toEqual({ id: '7' });
  });

  it('gives the caller the failure of an interceptor that tried, and the next interceptor hears of that one', async () => {
    const heard: unknown[] = [];
    const http = answering(
      () => { throw conflict; },
      (error) => { heard.push(error); throw error; },
    );

    await expect(http.post('/platform/tenants', {})).rejects.toBe(conflict);
    expect(heard).toEqual([conflict]);
  });

  it('gives the caller the failure itself when no interceptor can do anything', async () => {
    const http = answering((error) => { throw error; });

    await expect(http.get('/platform/tenants')).rejects.toMatchObject({ status: 401 });
  });
});
