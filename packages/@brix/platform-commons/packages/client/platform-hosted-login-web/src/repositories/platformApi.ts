/**
 * @file Calls of the platform pages
 * @description What the setup and the account page of the platform's administrators have in common when they
 * call the server. The login session cookie is the only client state; the CSRF token lives in memory.
 */

/** Every answer has a stable error code when a step was not done; `network` stands for no answer at all. */
interface Answer {
  readonly error?: string;
  readonly csrfToken?: string;
}

/** Whether nobody knows if the server did what it was asked: it did not say, or it did not hear from its own Owner. */
export function isUnanswered(reply: Answer): reply is { readonly error: 'network' | 'unavailable' } {
  return reply.error === 'network' || reply.error === 'unavailable';
}

export function createPlatformApi<Reply extends Answer>(fetchFn: typeof fetch, url: string) {
  let csrfToken = '';

  return async (path: string, body?: Record<string, unknown>): Promise<Reply | { readonly error: string }> => {
    let response: Response;
    try {
      response = await fetchFn(url + path, {
        method: body ? 'POST' : 'GET',
        headers: body
          ? { Accept: 'application/json', 'Content-Type': 'application/json', 'X-CSRF-TOKEN': csrfToken }
          : { Accept: 'application/json' },
        credentials: 'same-origin',
        cache: 'no-store',
        body: body && JSON.stringify(body),
      });
    } catch {
      return { error: 'network' };
    }
    const reply = await response.json().catch(() => null) as Reply | null;
    if (!response.ok || !reply) {
      // The rate limiter, the CSRF check and a server that is down answer in their own ways.
      const code = response.status < 500 ? reply?.error : undefined;
      return { error: response.status === 429 ? 'too_many_attempts' : code ?? 'unavailable' };
    }
    csrfToken = reply.csrfToken ?? csrfToken;
    return reply;
  };
}
