/**
 * @file Platform account API
 * @description Calls the account page of the platform's administrators (`/auth/api/platform/account`): their own
 * passkeys and recovery codes (identity-auth BRX-IA-CRED-002, BRX-IA-CRED-004). It needs a login that is no older
 * than five minutes, and says `verification_needed` otherwise.
 */

import type { NewPasskey, PasskeyCreation } from '../passkey';
import { createPlatformApi } from './platformApi';

export interface PlatformPasskey {
  readonly id: string;
  readonly label: string;
  /** Whether it can be on more than one device. */
  readonly synced: boolean;
  /** Whether the person has signed in with this one now. */
  readonly current: boolean;
  readonly registeredAt: string;
  readonly lastUsedAt?: string;
}

/** What the server says. Only what a step is about is there. */
export interface PlatformAccountReply {
  /** The way on to the console, without another login when it has a session of this one. */
  readonly continueUrl?: string;
  readonly email?: string;
  readonly passkeys?: readonly PlatformPasskey[];
  readonly recoveryCodesLeft?: number;
  /** When these codes were made, by which the person knows them. */
  readonly recoveryCodesMadeAt?: string;
  readonly publicKey?: PasskeyCreation;
  readonly codesId?: string;
  readonly codes?: readonly string[];
  /** Stable error code, and `network` when there was no answer at all. */
  readonly error?: string;
}

export interface PlatformAccountRepository {
  /** What the person who has just signed in has registered. */
  account(): Promise<PlatformAccountReply>;
  /** What to ask the browser for to make another passkey. */
  challenge(): Promise<PlatformAccountReply>;
  add(passkey: NewPasskey, label: string): Promise<PlatformAccountReply>;
  remove(passkeyId: string): Promise<PlatformAccountReply>;
  /** New recovery codes; those before count until these are stored. */
  codes(): Promise<PlatformAccountReply>;
  stored(codesId: string): Promise<PlatformAccountReply>;
}

export function createPlatformAccountRepository(
  fetchFn: typeof fetch = (input, init) => fetch(input, init),
): PlatformAccountRepository {
  const call = createPlatformApi<PlatformAccountReply & { readonly visitId?: string }>(
    fetchFn, '/auth/api/platform/account');
  // The login that this page is about: somebody else may sign in in another tab.
  let visitId: string | undefined;

  return {
    account: async () => {
      const reply = await call('');
      visitId = 'visitId' in reply ? reply.visitId : visitId;
      return reply;
    },
    challenge: () => call('/challenge', { visitId }),
    add: ({ id, response }, label) => call('/passkey', { visitId, label, id, response }),
    remove: (passkeyId) => call('/passkey/removal', { visitId, passkeyId }),
    codes: () => call('/codes', { visitId }),
    stored: (codesId) => call('/codes/stored', { visitId, codesId }),
  };
}
