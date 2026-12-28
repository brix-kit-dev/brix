/**
 * @file The browser's passkeys
 * @description Asks the browser for a passkey (WebAuthn Level 3 §5.1.4) or for a new one (§5.1.3), and turns
 * what it gives into the JSON of the login and setup APIs. Binary parts travel as base64url.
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
  const obstacle = whyNoPasskeys();
  if (obstacle) {
    return obstacle;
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
    return failure(error);
  }
};

/** What the setup API asks for: the JSON of `PublicKeyCredentialCreationOptions`. */
export interface PasskeyCreation
  extends Omit<PublicKeyCredentialCreationOptions, 'challenge' | 'user' | 'excludeCredentials'> {
  readonly challenge: string;
  readonly user: { readonly id: string; readonly name: string; readonly displayName: string };
  readonly excludeCredentials?: ReadonlyArray<Omit<PublicKeyCredentialDescriptor, 'id'> & { readonly id: string }>;
}

export interface NewPasskey {
  readonly id: string;
  readonly response: {
    readonly clientDataJSON: string;
    readonly attestationObject: string;
    readonly transports: readonly string[];
  };
  /** Whether it is on something else than this device: a security key, or a phone that scanned a code. */
  readonly elsewhere: boolean;
}

/**
 * `already_registered`: whatever the person chose holds one of the excluded passkeys. `not_for_login`: the passkey
 * only works where the login names it, and ours asks nobody who they are.
 */
export type NewPasskeyFailure = PasskeyFailure | 'already_registered' | 'not_for_login';

export type CreatePasskey = (request: PasskeyCreation) => Promise<NewPasskey | NewPasskeyFailure>;

export const createPasskey: CreatePasskey = async (request) => {
  const obstacle = whyNoPasskeys();
  if (obstacle) {
    return obstacle;
  }
  try {
    const credential = await navigator.credentials.create({
      publicKey: {
        ...request,
        challenge: fromBase64Url(request.challenge),
        user: { ...request.user, id: fromBase64Url(request.user.id) },
        excludeCredentials: request.excludeCredentials?.map((other) => ({ ...other, id: fromBase64Url(other.id) })),
        // The older name of the same demand, for browsers that know no other (WebAuthn Level 3 §5.4.4).
        authenticatorSelection: {
          ...request.authenticatorSelection,
          requireResidentKey: request.authenticatorSelection?.residentKey === 'required',
        },
        extensions: { credProps: true },
      },
    }) as PublicKeyCredential | null;
    if (!credential) {
      return 'cancelled';
    }
    if (credential.getClientExtensionResults?.().credProps?.rk === false) {
      return 'not_for_login';
    }
    const response = credential.response as AuthenticatorAttestationResponse;
    return {
      id: toBase64Url(credential.rawId),
      response: {
        clientDataJSON: toBase64Url(response.clientDataJSON),
        attestationObject: toBase64Url(response.attestationObject),
        transports: response.getTransports?.() ?? [],
      },
      elsewhere: credential.authenticatorAttachment === 'cross-platform',
    };
  } catch (error) {
    return (error as { name?: string } | null)?.name === 'InvalidStateError' ? 'already_registered' : failure(error);
  }
};

/** Gives a new passkey its name, once it is known what it is on. */
export type NameOf = (passkey: NewPasskey) => string;

const DEVICES = ['iPhone', 'iPad', 'Android', 'Windows', 'Macintosh', 'CrOS', 'Linux'];

/** What to call a passkey on this device, as far as the browser says what it runs on. */
export function deviceName(userAgent: string): string | undefined {
  const name = DEVICES.find((device) => userAgent.includes(device));
  return name === 'Macintosh' ? 'Mac' : name === 'CrOS' ? 'Chromebook' : name;
}

function whyNoPasskeys(): PasskeyFailure | null {
  if (window.isSecureContext === false) {
    // Without HTTPS no browser offers passkeys, however new it is.
    return 'wrong_address';
  }
  return typeof window.PublicKeyCredential === 'undefined' || !navigator.credentials ? 'unsupported' : null;
}

function failure(error: unknown): PasskeyFailure {
  // The site's passkeys belong to its domain; on any other address the browser refuses at once.
  return (error as { name?: string } | null)?.name === 'SecurityError' ? 'wrong_address' : 'cancelled';
}

export function toBase64Url(buffer: ArrayBuffer): string {
  const text = Array.from(new Uint8Array(buffer), (byte) => String.fromCharCode(byte)).join('');
  return btoa(text).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

export function fromBase64Url(text: string) {
  return Uint8Array.from(atob(text.replace(/-/g, '+').replace(/_/g, '/')), (char) => char.charCodeAt(0));
}
