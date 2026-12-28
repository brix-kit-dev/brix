import { afterEach, describe, expect, it, vi } from 'vitest';
import { askPasskey, fromBase64Url, toBase64Url, type PasskeyRequest } from './passkey';

const REQUEST: PasskeyRequest = {
  challenge: toBase64Url(Uint8Array.of(251, 255, 0, 1).buffer),
  rpId: 'platform.example.test',
  timeout: 300_000,
  userVerification: 'required',
};

function bytes(...values: number[]): ArrayBuffer {
  return Uint8Array.from(values).buffer;
}

/** A browser whose passkeys answer like this. */
function browser(get: (options: CredentialRequestOptions) => Promise<unknown>) {
  const asked = vi.fn(get);
  vi.stubGlobal('PublicKeyCredential', class {});
  vi.stubGlobal('navigator', { credentials: { get: asked } });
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
