package io.infra.adapter.identity.provider.login;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.web.webauthn.api.AttestationConveyancePreference;
import org.springframework.security.web.webauthn.api.AuthenticatorAttestationResponse;
import org.springframework.security.web.webauthn.api.AuthenticatorSelectionCriteria;
import org.springframework.security.web.webauthn.api.AuthenticatorTransport;
import org.springframework.security.web.webauthn.api.Bytes;
import org.springframework.security.web.webauthn.api.CredentialRecord;
import org.springframework.security.web.webauthn.api.ImmutablePublicKeyCredentialUserEntity;
import org.springframework.security.web.webauthn.api.PublicKeyCredential;
import org.springframework.security.web.webauthn.api.PublicKeyCredentialCreationOptions;
import org.springframework.security.web.webauthn.api.PublicKeyCredentialDescriptor;
import org.springframework.security.web.webauthn.api.PublicKeyCredentialParameters;
import org.springframework.security.web.webauthn.api.PublicKeyCredentialRpEntity;
import org.springframework.security.web.webauthn.api.ResidentKeyRequirement;
import org.springframework.security.web.webauthn.api.UserVerificationRequirement;
import org.springframework.security.web.webauthn.management.ImmutableRelyingPartyRegistrationRequest;
import org.springframework.security.web.webauthn.management.RelyingPartyPublicKey;
import org.springframework.security.web.webauthn.management.Webauthn4JRelyingPartyOperations;

import io.runtime.sdk.capability.IdentityAccountCapability.NewPlatformPasskey;
import tools.jackson.dataformat.cbor.CBORMapper;

/**
 * Asks for a new passkey and checks what the browser brings (WebAuthn Level 3 §7.1), with Spring Security's WebAuthn
 * support: that it was made for this challenge, at this origin and for this RP ID, by an authenticator that verified
 * the person. It has to be one that the browser can offer without knowing whose it is, because nobody says who they
 * are at the login. Which model of authenticator made it is not asked, so there is no attestation to check.
 *
 * <p>One step of the standard is taken here, because the library leaves it out: the name that the browser gives the
 * passkey is the one that the authenticator gave it. That a challenge is used once is left to the caller, and that no
 * passkey is registered twice to the identity Owner.</p>
 */
final class PasskeyRegistration {

    private static final Logger log = LoggerFactory.getLogger(PasskeyRegistration.class);
    private static final CBORMapper CBOR = CBORMapper.builder().build();
    // WebAuthn Level 3 §6.1 and §6.5.1: a hash of 32 bytes, the flags, the counter, the AAGUID, the length of the ID.
    private static final int ID_LENGTH = 32 + 1 + 4 + 16;
    /** The identity Owner takes at most seven, and none that is written in another way. */
    private static final Pattern TRANSPORT = Pattern.compile("[a-z0-9-]{1,32}");
    private static final int MAX_TRANSPORTS = 7;

    private final PublicKeyCredentialRpEntity relyingParty;
    private final Webauthn4JRelyingPartyOperations library;

    /**
     * Creates the registration.
     *
     * @param rpId   the domain that the passkeys are for
     * @param origin the origin of the pages that ask for them
     */
    PasskeyRegistration(String rpId, String origin) {
        this.relyingParty = PublicKeyCredentialRpEntity.builder().id(rpId).name(rpId).build();
        NoKeys keys = new NoKeys();
        this.library = new Webauthn4JRelyingPartyOperations(keys, keys, relyingParty, Set.of(origin));
    }

    /** What the browser gives the page for a new passkey, still encoded. */
    record Answer(String credentialId, String clientDataJson, String attestationObject, List<String> transports) {
    }

    /**
     * What the page asks the browser for.
     *
     * @param userHandle the random name that all passkeys of this person are registered under
     * @param email      what the browser shows the person beside the passkey
     * @param others     passkeys whose authenticators are not to make another one
     */
    PublicKeyCredentialCreationOptions ask(Bytes challenge, String userHandle, String email,
                                           List<NewPlatformPasskey> others) {
        return PublicKeyCredentialCreationOptions.builder()
                .rp(relyingParty)
                .user(ImmutablePublicKeyCredentialUserEntity.builder().id(Bytes.fromBase64(userHandle)).name(email)
                        .displayName(email).build())
                .challenge(challenge)
                .pubKeyCredParams(PublicKeyCredentialParameters.EdDSA, PublicKeyCredentialParameters.ES256,
                        PublicKeyCredentialParameters.RS256)
                .timeout(PlatformLoginController.TIME_TO_SIGN)
                .excludeCredentials(others.stream().map(PasskeyRegistration::descriptor).toList())
                .authenticatorSelection(AuthenticatorSelectionCriteria.builder()
                        .residentKey(ResidentKeyRequirement.REQUIRED)
                        .userVerification(UserVerificationRequirement.REQUIRED).build())
                .attestation(AttestationConveyancePreference.NONE)
                .build();
    }

    private static PublicKeyCredentialDescriptor descriptor(NewPlatformPasskey passkey) {
        return PublicKeyCredentialDescriptor.builder().id(Bytes.fromBase64(passkey.credentialId()))
                .transports(passkey.transports().stream().map(AuthenticatorTransport::valueOf)
                        .collect(Collectors.toUnmodifiableSet())).build();
    }

    /** The passkey under the name that the person gave it, or nothing when it is not good. */
    Optional<NewPlatformPasskey> check(PublicKeyCredentialCreationOptions asked, Answer answer, String label) {
        try {
            CredentialRecord made = library.registerCredential(new ImmutableRelyingPartyRegistrationRequest(asked,
                    new RelyingPartyPublicKey(credential(answer), label)));
            if (!nameIn(answer.attestationObject()).equals(answer.credentialId())) {
                return refused("another name than its own");
            }
            return Optional.of(new NewPlatformPasskey(answer.credentialId(), answer.attestationObject(),
                    transports(answer), made.getSignatureCount(), made.isBackupEligible(), made.isBackupState(),
                    label));
        } catch (RuntimeException e) {
            return refused(e.getClass().getSimpleName());
        }
    }

    private static Optional<NewPlatformPasskey> refused(String why) {
        log.info("[IdentityProvider] a new passkey is not good: {}", why);
        return Optional.empty();
    }

    private static PublicKeyCredential<AuthenticatorAttestationResponse> credential(Answer answer) {
        return PublicKeyCredential.<AuthenticatorAttestationResponse>builder()
                .id(answer.credentialId())
                .rawId(Bytes.fromBase64(answer.credentialId()))
                .response(AuthenticatorAttestationResponse.builder()
                        .clientDataJSON(Bytes.fromBase64(answer.clientDataJson()))
                        .attestationObject(Bytes.fromBase64(answer.attestationObject()))
                        .build())
                .build();
    }

    /** The credential ID in what the authenticator said. */
    private static String nameIn(String attestationObject) {
        ByteBuffer said = ByteBuffer.wrap(CBOR.readTree(Bytes.fromBase64(attestationObject).getBytes())
                .get("authData").binaryValue()).position(ID_LENGTH);
        byte[] id = new byte[said.getShort()];
        said.get(id);
        return new Bytes(id).toBase64UrlString();
    }

    /** They only help the browser to find the authenticator again; those that nobody knows yet are kept (§5.8.4). */
    private static List<String> transports(Answer answer) {
        return answer.transports() == null ? List.of() : answer.transports().stream()
                .filter(name -> name != null && TRANSPORT.matcher(name).matches()).distinct().limit(MAX_TRANSPORTS)
                .toList();
    }
}
