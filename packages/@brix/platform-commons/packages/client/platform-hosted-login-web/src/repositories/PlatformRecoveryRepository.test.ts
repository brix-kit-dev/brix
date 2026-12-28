import { describe, expect, it, vi } from 'vitest';
import { createPlatformRecoveryRepository } from './PlatformRecoveryRepository';

const URL_OF_THE_RECOVERY = '/auth/api/platform/recovery';
const EMAIL = 'admin@example.test';
const CODE = 'AAAAA-BBBBB-CCCCC-DDDDD-EEEEE';

function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
}

/** A server that gives a CSRF token, and `answer` to what is sent with it. */
function server(answer: () => Response | Promise<Response>) {
  return vi.fn(async (_input: RequestInfo | URL, init?: RequestInit) => init?.method === 'POST'
    ? answer()
    : json({ csrfToken: 'csrf-1' }));
}

describe('createPlatformRecoveryRepository', () => {
  it('sends the address and the code in the body, with the CSRF token', async () => {
    const fetchFn = server(() => json({ sent: true }));

    expect(await createPlatformRecoveryRepository(fetchFn).sendLink(EMAIL, CODE)).toBeNull();

    expect(fetchFn.mock.calls.map(([url]) => url)).toEqual([URL_OF_THE_RECOVERY, URL_OF_THE_RECOVERY]);
    const init = fetchFn.mock.calls[1][1] as RequestInit;
    expect(init).toMatchObject({ method: 'POST', credentials: 'same-origin', cache: 'no-store' });
    expect(init.headers).toMatchObject({ 'X-CSRF-TOKEN': 'csrf-1', 'Content-Type': 'application/json' });
    expect(JSON.parse(String(init.body))).toEqual({ email: EMAIL, code: CODE });
  });

  it.each([
    [401, { error: 'recovery_refused' }, 'recovery_refused'],
    // Longer than any address or code is: as wrong as any other.
    [400, { error: 'invalid_request' }, 'recovery_refused'],
    [429, { error: 'too_many_attempts' }, 'too_many_attempts'],
    [503, { error: 'temporarily_unavailable' }, 'unavailable'],
    [403, null, 'unavailable'],
    [200, {}, 'unavailable'],
  ])('reads an answer with status %i', async (status, body, error) => {
    const fetchFn = server(() => json(body, status));

    expect(await createPlatformRecoveryRepository(fetchFn).sendLink(EMAIL, CODE)).toBe(error);
  });

  it('sends no code to a server that does not answer', async () => {
    const down = vi.fn(async () => new Response('<html>', { status: 502 }));
    const away = vi.fn(async () => {
      throw new TypeError('Failed to fetch');
    });

    const full = vi.fn(async () => json({ error: 'too_many_requests' }, 429));

    expect(await createPlatformRecoveryRepository(down).sendLink(EMAIL, CODE)).toBe('not_sent');
    expect(await createPlatformRecoveryRepository(away).sendLink(EMAIL, CODE)).toBe('not_sent');
    expect(await createPlatformRecoveryRepository(full).sendLink(EMAIL, CODE)).toBe('not_sent');
    expect(down).toHaveBeenCalledTimes(1);
    expect(away).toHaveBeenCalledTimes(1);
  });

  it('does not know whether the link was sent when the answer is lost', async () => {
    const fetchFn = server(() => {
      throw new TypeError('Failed to fetch');
    });

    expect(await createPlatformRecoveryRepository(fetchFn).sendLink(EMAIL, CODE)).toBe('answer_lost');
  });
});
