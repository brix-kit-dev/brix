/**
 * @file Platform recovery API
 * @description Calls the recovery of the platform's administrators (`/auth/api/platform/recovery`): for the
 * registered mail address and one recovery code it mails a setup link. It signs nobody in
 * (identity-auth BRX-IA-CRED-004).
 */

/**
 * Why there is no link. After `unavailable` and `answer_lost` only the mailbox knows whether it was sent all the
 * same; with `not_sent` the code did not get as far as the server.
 */
export type PlatformRecoveryError =
  'recovery_refused' | 'too_many_attempts' | 'unavailable' | 'answer_lost' | 'not_sent';

export interface PlatformRecoveryRepository {
  /** Has the setup link sent; the result is why it was not. */
  sendLink(email: string, code: string): Promise<PlatformRecoveryError | null>;
}

const RECOVERY_URL = '/auth/api/platform/recovery';
const REQUEST: RequestInit = { credentials: 'same-origin', cache: 'no-store' };

export function createPlatformRecoveryRepository(
  fetchFn: typeof fetch = (input, init) => fetch(input, init),
): PlatformRecoveryRepository {
  return {
    sendLink: async (email, code) => {
      const page = await fetchFn(RECOVERY_URL, { ...REQUEST, headers: { Accept: 'application/json' } })
        .then((response) => response.json())
        .catch(() => null) as { readonly csrfToken?: unknown } | null;
      if (typeof page?.csrfToken !== 'string') {
        return 'not_sent';
      }
      let response: Response;
      try {
        response = await fetchFn(RECOVERY_URL, {
          ...REQUEST,
          method: 'POST',
          headers: {
            Accept: 'application/json', 'Content-Type': 'application/json', 'X-CSRF-TOKEN': page.csrfToken,
          },
          body: JSON.stringify({ email, code }),
        });
      } catch {
        return 'answer_lost';
      }
      if (response.status === 400 || response.status === 401) {
        return 'recovery_refused';
      }
      if (response.status === 429) {
        return 'too_many_attempts';
      }
      const reply = await response.json().catch(() => null) as { readonly sent?: unknown } | null;
      return response.ok && reply?.sent === true ? null : 'unavailable';
    },
  };
}
