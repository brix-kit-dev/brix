package io.infra.adapter.identity.provider;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import io.runtime.sdk.capability.IdentityAccountCapability.PlatformPasskeyRecord;
import tools.jackson.databind.json.JsonMapper;

/**
 * A passkey with its browser, written from the standard and not with the library that checks it (WebAuthn Level 3 §6;
 * ES256, attestation {@code none}). The fields are what it does when it signs; a test changes them for an answer that
 * must not be taken.
 */
final class TestPasskey {

    static final int PRESENT = 0x01;
    static final int VERIFIED = 0x04;
    /** Kept by software on all of a person's devices, for example by the browser's password manager. */
    static final int SYNCHRONIZED = 0x08 | 0x10;
    private static final int WITH_KEY = 0x40;
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final SecureRandom RANDOM = new SecureRandom();

    final String credentialId = base64(random(32));
    final String userHandle = base64(random(64));
    private final KeyPair keys;
    private final byte[] attestationObject;

    String rpId;
    String origin;
    String type = "webauthn.get";
    String typeWhenMade = "webauthn.create";
    List<String> transports = List.of("internal", "hybrid");
    int flags;
    int counter;
    String namedOwner = userHandle;

    /** Makes a passkey for the pages of that origin; {@code kind} is 0 or {@link #SYNCHRONIZED}. */
    TestPasskey(String rpId, String origin, int kind) {
        this.rpId = rpId;
        this.origin = origin;
        this.flags = PRESENT | VERIFIED | kind;
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
            generator.initialize(new ECGenParameterSpec("secp256r1"));
            keys = generator.generateKeyPair();
            attestationObject = attestationObject();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The passkey as the identity Owner keeps it. */
    PlatformPasskeyRecord registeredFor(long identityId) {
        return new PlatformPasskeyRecord(identityId, userHandle, credentialId, base64(attestationObject),
                transports, (flags & SYNCHRONIZED) != 0);
    }

    /** What the page has when the person has made this passkey for that challenge and account. */
    Map<String, Object> madeFor(String challenge, String account) {
        namedOwner = account;
        try {
            return Map.of("id", credentialId, "response", Map.of(
                    "clientDataJSON", base64(clientData(typeWhenMade, challenge)),
                    "attestationObject", base64(attestationObject()), "transports", transports));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** What the page sends when the person has used the passkey for that challenge. */
    String sign(String challenge) {
        try {
            byte[] clientData = clientData(type, challenge);
            byte[] said = authenticatorData(flags);
            Signature signer = Signature.getInstance("SHA256withECDSA");
            signer.initSign(keys.getPrivate());
            signer.update(said);
            signer.update(sha256(clientData));
            return JSON.writeValueAsString(Map.of("id", credentialId, "response", Map.of(
                    "clientDataJSON", base64(clientData), "authenticatorData", base64(said),
                    "signature", base64(signer.sign()), "userHandle", namedOwner)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private byte[] clientData(String doing, String challenge) {
        return JSON.writeValueAsBytes(Map.of("type", doing, "challenge", challenge, "origin", origin,
                "crossOrigin", false));
    }

    private byte[] authenticatorData(int saying) throws GeneralSecurityException {
        return ByteBuffer.allocate(37).put(sha256(rpId.getBytes(StandardCharsets.UTF_8))).put((byte) saying)
                .putInt(counter).array();
    }

    /** {@code {"fmt": "none", "attStmt": {}, "authData": …}} in CBOR, with the public key as a COSE key. */
    private byte[] attestationObject() throws GeneralSecurityException {
        ECPublicKey key = (ECPublicKey) keys.getPublic();
        byte[] id = Base64.getUrlDecoder().decode(credentialId);
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        data.writeBytes(authenticatorData(flags | WITH_KEY));
        data.writeBytes(new byte[16]);
        data.writeBytes(new byte[] {0, (byte) id.length});
        data.writeBytes(id);
        data.writeBytes(new byte[] {(byte) 0xA5, 0x01, 0x02, 0x03, 0x26, 0x20, 0x01, 0x21, 0x58, 0x20});
        data.writeBytes(coordinate(key.getW().getAffineX()));
        data.writeBytes(new byte[] {0x22, 0x58, 0x20});
        data.writeBytes(coordinate(key.getW().getAffineY()));
        ByteArrayOutputStream object = new ByteArrayOutputStream();
        object.write(0xA3);
        text(object, "fmt");
        text(object, "none");
        text(object, "attStmt");
        object.write(0xA0);
        text(object, "authData");
        object.writeBytes(new byte[] {0x58, (byte) data.size()});
        object.writeBytes(data.toByteArray());
        return object.toByteArray();
    }

    private static void text(ByteArrayOutputStream cbor, String text) {
        cbor.write(0x60 + text.length());
        cbor.writeBytes(text.getBytes(StandardCharsets.US_ASCII));
    }

    private static byte[] coordinate(BigInteger number) {
        byte[] bytes = number.toByteArray();
        byte[] coordinate = new byte[32];
        int length = Math.min(bytes.length, coordinate.length);
        System.arraycopy(bytes, bytes.length - length, coordinate, coordinate.length - length, length);
        return coordinate;
    }

    private static byte[] sha256(byte[] bytes) throws GeneralSecurityException {
        return MessageDigest.getInstance("SHA-256").digest(bytes);
    }

    private static byte[] random(int length) {
        byte[] bytes = new byte[length];
        RANDOM.nextBytes(bytes);
        return bytes;
    }

    static String base64(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(Arrays.copyOf(bytes, bytes.length));
    }
}
