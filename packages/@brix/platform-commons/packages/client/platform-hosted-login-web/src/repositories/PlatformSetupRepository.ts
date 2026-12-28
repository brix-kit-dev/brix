/**
 * @file Platform setup API
 * @description Calls the setup of the platform's administrators (`/auth/api/platform/setup`): the one-time
 * token of the setup link is sent once, then the recovery code when the link was asked for with one, then the
 * passkeys, then the word that the new recovery codes are stored (identity-auth BRX-IA-ONBOARD-001,
 * BRX-IA-RECOVERY-001). The login session cookie is the only client state; the API never returns the token.
 */

import type { NewPasskey, PasskeyCreation } from '../passkey';

/** What the server says about the setup. Only what a step is about is there. */
export interface PlatformSetupReply {
  readonly step?: 'start' | 'code' | 'passkeys' | 'done';
  readonly email?: string;
  /** False when the person was set up before: completing it ends their old passkeys and recovery codes. */
  readonly firstSetup?: boolean;
  /** The names of the passkeys that were made. */
  readonly passkeys?: readonly string[];
  /** Whether recovery codes were shown before; new ones take their place. */
  readonly codesShown?: boolean;
  readonly publicKey?: PasskeyCreation;
  readonly codesId?: string;
  readonly codes?: readonly string[];
  /** The setup is complete, but with other recovery codes than those that this page showed. */
  readonly otherCodes?: boolean;
  /** Stable error code, and `network` when there was no answer at all. */
  readonly error?: string;
}

export interface PlatformSetupRepository {
  /** The setup that this browser is in, if any. From now on this page is in it too. */
  state(): Promise<PlatformSetupReply>;
  /** What the server has of the setup that this page is in; another tab may have begun another one meanwhile. */
  check(): Promise<PlatformSetupReply>;
  start(token: string): Promise<PlatformSetupReply>;
  /** Gives the recovery code that the link was asked for with. */
  confirm(code: string): Promise<PlatformSetupReply>;
  /** What to ask the browser for to make a passkey. */
  challenge(): Promise<PlatformSetupReply>;
  add(passkey: NewPasskey, label: string): Promise<PlatformSetupReply>;
  /** New recovery codes; those that were shown before will not be set up. */
  codes(): Promise<PlatformSetupReply>;
  complete(codesId: string): Promise<PlatformSetupReply>;
}

/** What only this file needs to know of an answer. */
interface Answer extends PlatformSetupReply {
  readonly csrfToken?: string;
  readonly setupId?: string;
}

const SETUP_URL = '/auth/api/platform/setup';

export function createPlatformSetupRepository(
  fetchFn: typeof fetch = (input, init) => fetch(input, init),
): PlatformSetupRepository {
  // The CSRF token, and the setup that this page is in: another tab may begin another one. In memory only.
  let csrfToken = '';
  let setupId: string | undefined;

  async function call(path: string, body?: Record<string, unknown>): Promise<Answer> {
    let response: Response;
    try {
      response = await fetchFn(SETUP_URL + path, {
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
    const reply = await response.json().catch(() => null) as Answer | null;
    if (!response.ok || !reply) {
      // The rate limiter, the CSRF check and a server that is down answer in their own ways.
      const code = response.status < 500 ? reply?.error : undefined;
      return { error: response.status === 429 ? 'too_many_attempts' : code ?? 'unavailable' };
    }
    csrfToken = reply.csrfToken ?? csrfToken;
    return reply;
  }

  async function enter(answer: Promise<Answer>): Promise<PlatformSetupReply> {
    const reply = await answer;
    setupId = reply.setupId ?? setupId;
    return reply;
  }

  return {
    state: () => enter(call('')),
    check: async () => {
      const reply = await call('');
      return reply.setupId && reply.setupId !== setupId ? { error: 'setup_superseded' } : reply;
    },
    start: (token) => enter(call('', { token })),
    confirm: (code) => call('/code', { setupId, code }),
    challenge: () => call('/challenge', { setupId }),
    add: ({ id, response }, label) => call('/passkey', { setupId, label, id, response }),
    codes: () => call('/codes', { setupId }),
    complete: (codesId) => call('/complete', { setupId, codesId }),
  };
}
