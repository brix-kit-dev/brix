package io.infra.adapter.identity.provider.login;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.web.webauthn.api.AuthenticatorAssertionResponse;
import org.springframework.security.web.webauthn.api.AuthenticatorTransport;
import org.springframework.security.web.webauthn.api.Bytes;
import org.springframework.security.web.webauthn.api.CredentialRecord;
import org.springframework.security.web.webauthn.api.ImmutableCredentialRecord;
import org.springframework.security.web.webauthn.api.ImmutablePublicKeyCredentialUserEntity;
import org.springframework.security.web.webauthn.api.PublicKeyCredential;
import org.springframework.security.web.webauthn.api.PublicKeyCredentialRequestOptions;
import org.springframework.security.web.webauthn.api.PublicKeyCredentialRpEntity;
import org.springframework.security.web.webauthn.api.PublicKeyCredentialUserEntity;
import org.springframework.security.web.webauthn.api.UserVerificationRequirement;
import org.springframework.security.web.webauthn.management.PublicKeyCredentialUserEntityRepository;
import org.springframework.security.web.webauthn.management.RelyingPartyAuthenticationRequest;
import org.springframework.security.web.webauthn.management.UserCredentialRepository;
import org.springframework.security.web.webauthn.management.Webauthn4JRelyingPartyOperations;

import io.runtime.sdk.capability.IdentityAccountCapability.PlatformPasskeyRecord;

/**
 * Checks what a passkey has signed (WebAuthn Level 3 §7.2) with Spring Security's WebAuthn support: that the key is the
 * registered one and signed the challenge of this login, at this origin and for this RP ID, after it had verified the
 * person. One step of the standard is taken here, because the library leaves it out: the answer names the key's owner.
 *
 * <p>The library wants repositories to find the key in. It gets the one key that the identity Owner has found, so
 * nothing is read or written while it works, and whatever it throws means that the signature is not good. Two steps
 * are left to the caller: a challenge is used once, and the signature counter is compared with that of the last login,
 * for which the library only knows the registration.</p>
 */
final class PasskeySignature {

    private static final Logger log = LoggerFactory.getLogger(PasskeySignature.class);

    // WebAuthn Level 3 §6.1: a hash of 32 bytes, one byte of flags, the signature counter in four bytes.
    private static final int FLAGS = 32;
    private static final int COUNTER = 33;
    private static final int BACKED_UP = 0x10;

    private final PublicKeyCredentialRpEntity relyingParty;
    private final Set<String> origins;

    /**
     * Creates the check.
     *
     * @param rpId   the domain that the passkeys are for
     * @param origin the origin of the pages that ask for them
     */
    PasskeySignature(String rpId, String origin) {
        this.relyingParty = PublicKeyCredentialRpEntity.builder().id(rpId).name(rpId).build();
        this.origins = Set.of(origin);
    }

    /** What a passkey says of itself in an answer that is good. */
    record Good(long counter, boolean backedUp) {
    }

    /** The answer of the browser, still encoded; {@code userHandle} is the owner that the passkey names. */
    record Answer(String credentialId, String clientDataJson, String authenticatorData, String signature,
                  String userHandle) {
    }

    /** What the passkey says of itself, or nothing when the signature is not good. */
    Optional<Good> check(Bytes challenge, PlatformPasskeyRecord passkey, Answer answer) {
        try {
            byte[] said = Bytes.fromBase64(answer.authenticatorData()).getBytes();
            if (!passkey.userHandle().equals(answer.userHandle())) {
                return refused("another user handle");
            }
            OneKey key = new OneKey(passkey);
            new Webauthn4JRelyingPartyOperations(key, key, relyingParty, origins).authenticate(
                    new RelyingPartyAuthenticationRequest(request(challenge), credential(answer)));
            return Optional.of(new Good(Integer.toUnsignedLong(ByteBuffer.wrap(said).getInt(COUNTER)),
                    (said[FLAGS] & BACKED_UP) != 0));
        } catch (RuntimeException e) {
            return refused(e.getClass().getSimpleName());
        }
    }

    private static Optional<Good> refused(String why) {
        log.info("[IdentityProvider] what a passkey signed is not good: {}", why);
        return Optional.empty();
    }

    private PublicKeyCredentialRequestOptions request(Bytes challenge) {
        return PublicKeyCredentialRequestOptions.builder().challenge(challenge).rpId(relyingParty.getId())
                .userVerification(UserVerificationRequirement.REQUIRED).build();
    }

    private static PublicKeyCredential<AuthenticatorAssertionResponse> credential(Answer answer) {
        return PublicKeyCredential.<AuthenticatorAssertionResponse>builder()
                .id(answer.credentialId())
                .rawId(Bytes.fromBase64(answer.credentialId()))
                .response(AuthenticatorAssertionResponse.builder()
                        .clientDataJSON(Bytes.fromBase64(answer.clientDataJson()))
                        .authenticatorData(Bytes.fromBase64(answer.authenticatorData()))
                        .signature(Bytes.fromBase64(answer.signature()))
                        .userHandle(Bytes.fromBase64(answer.userHandle()))
                        .build())
                .build();
    }

    /** The key that the identity Owner found, and whose it is, for the library to find. */
    private static final class OneKey implements UserCredentialRepository, PublicKeyCredentialUserEntityRepository {

        private final CredentialRecord key;
        private final PublicKeyCredentialUserEntity owner;

        OneKey(PlatformPasskeyRecord passkey) {
            Bytes userHandle = Bytes.fromBase64(passkey.userHandle());
            this.key = ImmutableCredentialRecord.builder()
                    .credentialId(Bytes.fromBase64(passkey.credentialId()))
                    .userEntityUserId(userHandle)
                    .attestationObject(Bytes.fromBase64(passkey.attestationObject()))
                    .transports(passkey.transports().stream().map(AuthenticatorTransport::valueOf)
                            .collect(Collectors.toUnmodifiableSet()))
                    .build();
            this.owner = ImmutablePublicKeyCredentialUserEntity.builder().id(userHandle)
                    .name(String.valueOf(passkey.identityId())).build();
        }

        @Override
        public CredentialRecord findByCredentialId(Bytes credentialId) {
            return key.getCredentialId().equals(credentialId) ? key : null;
        }

        @Override
        public PublicKeyCredentialUserEntity findById(Bytes id) {
            return owner.getId().equals(id) ? owner : null;
        }

        /** The identity Owner keeps the counter, together with the login. */
        @Override
        public void save(CredentialRecord used) {
            Objects.requireNonNull(used, "used must not be null");
        }

        @Override
        public List<CredentialRecord> findByUserId(Bytes userId) {
            throw new UnsupportedOperationException("Not needed to check a signature");
        }

        @Override
        public PublicKeyCredentialUserEntity findByUsername(String username) {
            throw new UnsupportedOperationException("Not needed to check a signature");
        }

        @Override
        public void save(PublicKeyCredentialUserEntity userEntity) {
            throw new UnsupportedOperationException("Not needed to check a signature");
        }

        @Override
        public void delete(Bytes id) {
            throw new UnsupportedOperationException("Not needed to check a signature");
        }
    }
}
