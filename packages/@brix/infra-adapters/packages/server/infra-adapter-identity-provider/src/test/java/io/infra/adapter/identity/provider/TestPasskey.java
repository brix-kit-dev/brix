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
import java.security.interfaces.RSAPublicKey;
import java.security.spec.AlgorithmParameterSpec;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.NamedParameterSpec;
import java.security.spec.RSAKeyGenParameterSpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import io.runtime.sdk.capability.IdentityAccountCapability.PlatformPasskeyRecord;
import tools.jackson.databind.json.JsonMapper;

/**
 * A passkey with its browser, written from the standard and not with the library that checks it (WebAuthn Level 3 §6;
 * attestation {@code none}). The fields are what it does when it signs; a test changes them for an answer that must not
 * be taken.
 */
final class TestPasskey {

    static final int PRESENT = 0x01;
    static final int VERIFIED = 0x04;
    /** Kept by software on all of a person's devices, for example by the browser's password manager. */
    static final int SYNCHRONIZED = 0x08 | 0x10;
    private static final int WITH_KEY = 0x40;

    /**
     * What a passkey can be made of: the number that a page asks for, the key and the signature in Java's words, and
     * how the public key begins as a COSE key (RFC 9053 §2 and §7, RFC 8230 §4, RFC 8812 §2).
     */
    enum Algorithm {
        ES256(-7, "EC", new ECGenParameterSpec("secp256r1"), "SHA256withECDSA", "a5010203262001"),
        ES384(-35, "EC", new ECGenParameterSpec("secp384r1"), "SHA384withECDSA", "a501020338222002"),
        ES512(-36, "EC", new ECGenParameterSpec("secp521r1"), "SHA512withECDSA", "a501020338232003"),
        EDDSA(-8, "EdDSA", NamedParameterSpec.ED25519, "EdDSA", "a4010103272006"),
        RS256(-257, "RSA", new RSAKeyGenParameterSpec(2048, RSAKeyGenParameterSpec.F4), "SHA256withRSA",
                "a4010303390100");

        private final int number;
        private final String key;
        private final AlgorithmParameterSpec size;
        private final String signature;
        private final String cose;

        Algorithm(int number, String key, AlgorithmParameterSpec size, String signature, String cose) {
            this.number = number;
            this.key = key;
            this.size = size;
            this.signature = signature;
            this.cose = cose;
        }

        static Algorithm of(int number) {
            return Arrays.stream(values()).filter(one -> one.number == number).findFirst().orElseThrow();
        }
    }

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final SecureRandom RANDOM = new SecureRandom();

    final String credentialId = base64(random(32));
    final String userHandle = base64(random(64));
    private final Algorithm algorithm;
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
        this(rpId, origin, kind, Algorithm.ES256);
    }

    TestPasskey(String rpId, String origin, int kind, Algorithm algorithm) {
        this.algorithm = algorithm;
        this.rpId = rpId;
        this.origin = origin;
        this.flags = PRESENT | VERIFIED | kind;
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance(algorithm.key);
            generator.initialize(algorithm.size);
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
            Signature signer = Signature.getInstance(algorithm.signature);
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

    /** {@code {"fmt": "none", "attStmt": {}, "authData": …}} in CBOR. */
    private byte[] attestationObject() throws GeneralSecurityException {
        byte[] id = Base64.getUrlDecoder().decode(credentialId);
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        data.writeBytes(authenticatorData(flags | WITH_KEY));
        data.writeBytes(new byte[16]);
        data.writeBytes(new byte[] {0, (byte) id.length});
        data.writeBytes(id);
        data.writeBytes(HexFormat.of().parseHex(algorithm.cose));
        int label = algorithm == Algorithm.RS256 ? 0x20 : 0x21;
        for (byte[] number : publicKey()) {
            data.write(label++);
            bytes(data, number);
        }
        ByteArrayOutputStream object = new ByteArrayOutputStream();
        object.write(0xA3);
        text(object, "fmt");
        text(object, "none");
        text(object, "attStmt");
        object.write(0xA0);
        text(object, "authData");
        bytes(object, data.toByteArray());
        return object.toByteArray();
    }

    /** The numbers of the public key, in the order in which a COSE key has them. */
    private List<byte[]> publicKey() {
        if (keys.getPublic() instanceof RSAPublicKey key) {
            return List.of(number(key.getModulus(), 256), number(key.getPublicExponent(), 3));
        }
        if (keys.getPublic() instanceof ECPublicKey key) {
            int length = (key.getParams().getCurve().getField().getFieldSize() + 7) / 8;
            return List.of(number(key.getW().getAffineX(), length), number(key.getW().getAffineY(), length));
        }
        byte[] encoded = keys.getPublic().getEncoded();
        return List.of(Arrays.copyOfRange(encoded, encoded.length - 32, encoded.length));
    }

    private static void text(ByteArrayOutputStream cbor, String text) {
        cbor.write(0x60 + text.length());
        cbor.writeBytes(text.getBytes(StandardCharsets.US_ASCII));
    }

    private static void bytes(ByteArrayOutputStream cbor, byte[] bytes) {
        int length = bytes.length;
        cbor.writeBytes(length < 24 ? new byte[] {(byte) (0x40 + length)}
                : length < 256 ? new byte[] {0x58, (byte) length}
                : new byte[] {0x59, (byte) (length >> 8), (byte) length});
        cbor.writeBytes(bytes);
    }

    private static byte[] number(BigInteger number, int length) {
        byte[] bytes = number.toByteArray();
        byte[] padded = new byte[length];
        int used = Math.min(bytes.length, length);
        System.arraycopy(bytes, bytes.length - used, padded, length - used, used);
        return padded;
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
