/**
 * @file Platform login API
 * @description Calls the login of the platform's administrators (`/auth/api/platform/login`). It gives a
 * challenge and takes what a passkey signed; it never returns a token (identity-auth BRX-IA-FLOW-003).
 */

import type { AskPasskey, PasskeyAnswer, PasskeyFailure, PasskeyRequest } from '../passkey';

/** Stable error codes of the API, and `network` when there was no answer at all. */
export type PlatformLoginError = 'login_refused' | 'too_many_attempts' | 'unavailable' | 'network';

export interface PlatformSignedIn {
  /** Where the browser goes on. */
  readonly continueUrl: string;
  /** Whether the person has no other passkey than the one that signed in. */
  readonly onlyPasskey: boolean;
}

export interface PlatformLoginRepository {
  challenge(): Promise<PasskeyRequest | PlatformLoginError>;
  signIn(answer: PasskeyAnswer): Promise<PlatformSignedIn | PlatformLoginError>;
}

/** The whole login: a challenge, the browser's question to the person, and what the server says to the answer. */
export async function signInWithPasskey(
  repository: PlatformLoginRepository, askPasskey: AskPasskey,
): Promise<PlatformSignedIn | PlatformLoginError | PasskeyFailure> {
  const request = await repository.challenge();
  if (typeof request === 'string') {
    return request;
  }
  const answer = await askPasskey(request);
  return typeof answer === 'string' ? answer : repository.signIn(answer);
}

const LOGIN_URL = '/auth/api/platform/login';

export function createPlatformLoginRepository(
  fetchFn: typeof fetch = (input, init) => fetch(input, init),
): PlatformLoginRepository {
  // The login's CSRF token; it lives in memory only.
  let csrfToken = '';

  async function call(init: RequestInit): Promise<Record<string, unknown> | PlatformLoginError> {
    let response: Response;
    try {
      response = await fetchFn(LOGIN_URL, { credentials: 'same-origin', cache: 'no-store', ...init });
    } catch {
      return 'network';
    }
    const body = await response.json().catch(() => null) as Record<string, unknown> | null;
    if (response.ok && body) {
      return body;
    }
    if (response.status === 401) {
      return 'login_refused';
    }
    return response.status === 429 ? 'too_many_attempts' : 'unavailable';
  }

  return {
    challenge: async () => {
      const body = await call({ headers: { Accept: 'application/json' } });
      if (typeof body === 'string') {
        return body;
      }
      const request = body.publicKey as PasskeyRequest | undefined;
      if (typeof body.csrfToken !== 'string' || typeof request?.challenge !== 'string') {
        return 'unavailable';
      }
      csrfToken = body.csrfToken;
      return request;
    },
    signIn: async (answer) => {
      const body = await call({
        method: 'POST',
        headers: { Accept: 'application/json', 'Content-Type': 'application/json', 'X-CSRF-TOKEN': csrfToken },
        body: JSON.stringify(answer),
      });
      if (typeof body === 'string') {
        return body;
      }
      return typeof body.continueUrl === 'string'
        ? { continueUrl: body.continueUrl, onlyPasskey: body.onlyPasskey === true }
        : 'unavailable';
    },
  };
}
