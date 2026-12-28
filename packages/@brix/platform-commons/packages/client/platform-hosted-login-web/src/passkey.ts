/**
 * @file The browser's passkeys
 * @description Asks the browser for a passkey (WebAuthn Level 3 §5.1.4) and turns what it signed into the
 * JSON of the login API. Binary parts travel as base64url.
 */

/** What the login API asks for. It names no passkeys, so the browser lists the ones it has for this site. */
export interface PasskeyRequest {
  readonly challenge: string;
  readonly rpId: string;
  readonly timeout: number;
  readonly userVerification: UserVerificationRequirement;
}

export interface PasskeyAnswer {
  readonly id: string;
  readonly response: {
    readonly clientDataJSON: string;
    readonly authenticatorData: string;
    readonly signature: string;
    readonly userHandle: string;
  };
}

/** Why the browser gave no answer. `cancelled` stands for everything that it does not tell a page apart. */
export type PasskeyFailure = 'unsupported' | 'cancelled' | 'wrong_address';

export type AskPasskey = (request: PasskeyRequest) => Promise<PasskeyAnswer | PasskeyFailure>;

export const askPasskey: AskPasskey = async (request) => {
  if (window.isSecureContext === false) {
    // Without HTTPS no browser offers passkeys, however new it is.
    return 'wrong_address';
  }
  if (typeof window.PublicKeyCredential === 'undefined' || !navigator.credentials) {
    return 'unsupported';
  }
  try {
    const credential = await navigator.credentials.get({
      publicKey: {
        challenge: fromBase64Url(request.challenge),
        rpId: request.rpId,
        timeout: request.timeout,
        userVerification: request.userVerification,
      },
    }) as PublicKeyCredential | null;
    if (!credential) {
      return 'cancelled';
    }
    const { clientDataJSON, authenticatorData, signature, userHandle } =
      credential.response as AuthenticatorAssertionResponse;
    return {
      id: toBase64Url(credential.rawId),
      response: {
        clientDataJSON: toBase64Url(clientDataJSON),
        authenticatorData: toBase64Url(authenticatorData),
        signature: toBase64Url(signature),
        userHandle: userHandle ? toBase64Url(userHandle) : '',
      },
    };
  } catch (error) {
    // The site's passkeys belong to its domain; on any other address the browser refuses at once.
    return (error as { name?: string } | null)?.name === 'SecurityError' ? 'wrong_address' : 'cancelled';
  }
};

export function toBase64Url(buffer: ArrayBuffer): string {
  const text = Array.from(new Uint8Array(buffer), (byte) => String.fromCharCode(byte)).join('');
  return btoa(text).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

export function fromBase64Url(text: string) {
  return Uint8Array.from(atob(text.replace(/-/g, '+').replace(/_/g, '/')), (char) => char.charCodeAt(0));
}
