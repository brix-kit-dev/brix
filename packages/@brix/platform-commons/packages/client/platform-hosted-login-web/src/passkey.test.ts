import { afterEach, describe, expect, it, vi } from 'vitest';
import {
  askPasskey, createPasskey, deviceName, fromBase64Url, toBase64Url, type PasskeyCreation, type PasskeyRequest,
} from './passkey';

const REQUEST: PasskeyRequest = {
  challenge: toBase64Url(Uint8Array.of(251, 255, 0, 1).buffer),
  rpId: 'platform.example.test',
  timeout: 300_000,
  userVerification: 'required',
};

function bytes(...values: number[]): ArrayBuffer {
  return Uint8Array.from(values).buffer;
}

/** A browser whose passkeys answer like this, those that it has and a new one. */
function browser(answer: (options: CredentialRequestOptions | CredentialCreationOptions) => Promise<unknown>) {
  const asked = vi.fn(answer);
  vi.stubGlobal('PublicKeyCredential', class {});
  vi.stubGlobal('navigator', { credentials: { get: asked, create: asked } });
  return asked;
}

afterEach(() => vi.unstubAllGlobals());

describe('askPasskey', () => {
  it('hands the request to the browser and its answer to the login API', async () => {
    const asked = browser(async () => ({
      rawId: bytes(250, 251, 252),
      response: {
        clientDataJSON: bytes(123, 125), authenticatorData: bytes(1), signature: bytes(48, 69), userHandle: bytes(255),
      },
    }));

    expect(await askPasskey(REQUEST)).toEqual({
      id: '-vv8', response: { clientDataJSON: 'e30', authenticatorData: 'AQ', signature: 'MEU', userHandle: '_w' },
    });
    const { publicKey } = asked.mock.calls[0][0] as { publicKey: PublicKeyCredentialRequestOptions };
    expect(Array.from(publicKey.challenge as Uint8Array)).toEqual([251, 255, 0, 1]);
    expect(publicKey).toMatchObject({ rpId: 'platform.example.test', timeout: 300_000, userVerification: 'required' });
  });

  it.each([
    ['NotAllowedError', 'cancelled'],
    ['AbortError', 'cancelled'],
    ['SecurityError', 'wrong_address'],
  ])('tells a %s apart as %s', async (name, failure) => {
    browser(async () => {
      throw Object.assign(new Error('refused'), { name });
    });

    expect(await askPasskey(REQUEST)).toBe(failure);
  });

  it('counts no answer as a cancelled one', async () => {
    browser(async () => null);

    expect(await askPasskey(REQUEST)).toBe('cancelled');
  });

  it('knows a browser without passkeys', async () => {
    expect(await askPasskey(REQUEST)).toBe('unsupported');
  });

  it('knows an address without HTTPS, where every browser has none', async () => {
    vi.stubGlobal('isSecureContext', false);

    expect(await askPasskey(REQUEST)).toBe('wrong_address');
  });
});

it('writes and reads base64url of every length', () => {
  for (let length = 0; length < 70; length += 1) {
    const random = crypto.getRandomValues(new Uint8Array(length));
    const text = toBase64Url(random.buffer);
    expect(text).toMatch(/^[A-Za-z0-9_-]*$/);
    expect(Array.from(fromBase64Url(text))).toEqual(Array.from(random));
  }
});

const CREATION: PasskeyCreation = {
  rp: { id: 'platform.example.test', name: 'platform.example.test' },
  user: { id: 'AQI', name: 'admin@example.test', displayName: 'admin@example.test' },
  challenge: toBase64Url(Uint8Array.of(251, 255, 0, 1).buffer),
  pubKeyCredParams: [{ type: 'public-key', alg: -35 }, { type: 'public-key', alg: -7 }],
  timeout: 300_000,
  excludeCredentials: [{ type: 'public-key', id: '-vv8', transports: ['usb'] }],
  authenticatorSelection: { residentKey: 'required', userVerification: 'required' },
  attestation: 'none',
};

describe('createPasskey', () => {
  const made = {
    rawId: bytes(250, 251, 252),
    authenticatorAttachment: 'platform',
    response: { clientDataJSON: bytes(123, 125), attestationObject: bytes(1), getTransports: () => ['internal'] },
  };

  it('hands the request to the browser and the new passkey to the setup API', async () => {
    const asked = browser(async () => made);

    expect(await createPasskey(CREATION)).toEqual({
      id: '-vv8', response: { clientDataJSON: 'e30', attestationObject: 'AQ', transports: ['internal'] }, elsewhere: false,
    });
    const { publicKey } = asked.mock.calls[0][0] as { publicKey: PublicKeyCredentialCreationOptions };
    expect(Array.from(publicKey.challenge as Uint8Array)).toEqual([251, 255, 0, 1]);
    expect(Array.from(publicKey.user.id as Uint8Array)).toEqual([1, 2]);
    expect(Array.from(publicKey.excludeCredentials![0].id as Uint8Array)).toEqual([250, 251, 252]);
    expect(publicKey).toMatchObject({
      rp: CREATION.rp, user: { name: 'admin@example.test' }, pubKeyCredParams: CREATION.pubKeyCredParams, timeout: 300_000,
      excludeCredentials: [{ type: 'public-key', transports: ['usb'] }],
      authenticatorSelection: { residentKey: 'required', userVerification: 'required' }, attestation: 'none',
    });
  });

  it('takes no passkey that the login, which asks nobody who they are, would not find', async () => {
    const asked = browser(async () => ({ ...made, getClientExtensionResults: () => ({ credProps: { rk: false } }) }));

    expect(await createPasskey(CREATION)).toBe('not_for_login');

    expect((asked.mock.calls[0][0] as { publicKey: PublicKeyCredentialCreationOptions }).publicKey).toMatchObject({
      authenticatorSelection: { requireResidentKey: true }, extensions: { credProps: true },
    });
    for (const said of [{}, { credProps: {} }, { credProps: { rk: true } }]) {
      browser(async () => ({ ...made, getClientExtensionResults: () => said }));
      expect(await createPasskey(CREATION)).toMatchObject({ id: '-vv8' });
    }
  });

  it('says that a passkey is on something else than this device', async () => {
    browser(async () => ({ ...made, authenticatorAttachment: 'cross-platform' }));

    expect(await createPasskey(CREATION)).toMatchObject({ elsewhere: true });
  });

  it('gets by without what an older browser does not say', async () => {
    browser(async () => ({ rawId: bytes(1), response: { clientDataJSON: bytes(1), attestationObject: bytes(1) } }));

    expect(await createPasskey(CREATION)).toMatchObject({ response: { transports: [] }, elsewhere: false });
  });

  it.each([
    ['InvalidStateError', 'already_registered'],
    ['NotAllowedError', 'cancelled'],
    ['ConstraintError', 'cancelled'],
    ['NotSupportedError', 'cancelled'],
    ['SecurityError', 'wrong_address'],
  ])('tells a %s apart as %s', async (name, failure) => {
    browser(async () => {
      throw Object.assign(new Error('refused'), { name });
    });

    expect(await createPasskey(CREATION)).toBe(failure);
  });

  it('counts no answer as a cancelled one, and knows a browser without passkeys', async () => {
    browser(async () => null);
    expect(await createPasskey(CREATION)).toBe('cancelled');

    vi.stubGlobal('PublicKeyCredential', undefined);
    expect(await createPasskey(CREATION)).toBe('unsupported');
  });

  it('knows an address without HTTPS, where nobody can make one', async () => {
    vi.stubGlobal('isSecureContext', false);

    expect(await createPasskey(CREATION)).toBe('wrong_address');
  });
});

describe('deviceName', () => {
  it.each([
    ['Mozilla/5.0 (iPhone; CPU iPhone OS 19_0 like Mac OS X) AppleWebKit/605.1.15 Mobile/15E148 Safari/604.1', 'iPhone'],
    ['Mozilla/5.0 (Linux; Android 16; Pixel 9) AppleWebKit/537.36 Chrome/143.0.0.0 Mobile Safari/537.36', 'Android'],
    ['Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/143.0.0.0 Safari/537.36', 'Windows'],
    ['Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 Version/19.0 Safari/605.1.15', 'Mac'],
    ['Mozilla/5.0 (X11; CrOS x86_64 14541.0.0) AppleWebKit/537.36 Chrome/143.0.0.0 Safari/537.36', 'Chromebook'],
    ['Mozilla/5.0 (X11; Linux x86_64; rv:140.0) Gecko/20100101 Firefox/140.0', 'Linux'],
    ['', undefined],
  ])('calls a device by its name: %s', (userAgent, name) => {
    expect(deviceName(userAgent)).toBe(name);
  });
});
