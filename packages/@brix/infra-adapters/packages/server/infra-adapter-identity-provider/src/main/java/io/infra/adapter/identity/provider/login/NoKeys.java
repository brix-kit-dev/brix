package io.infra.adapter.identity.provider.login;

import java.util.List;

import org.springframework.security.web.webauthn.api.Bytes;
import org.springframework.security.web.webauthn.api.CredentialRecord;
import org.springframework.security.web.webauthn.api.PublicKeyCredentialUserEntity;
import org.springframework.security.web.webauthn.management.PublicKeyCredentialUserEntityRepository;
import org.springframework.security.web.webauthn.management.UserCredentialRepository;

/**
 * The repositories that Spring Security's WebAuthn support works with, without anything in them: passkeys are kept by
 * the identity Owner. Whoever uses a part of that support overrides what this part asks for.
 */
class NoKeys implements UserCredentialRepository, PublicKeyCredentialUserEntityRepository {

    @Override
    public CredentialRecord findByCredentialId(Bytes credentialId) {
        return null;
    }

    @Override
    public void save(CredentialRecord credentialRecord) {
        // What is kept is up to the identity Owner.
    }

    @Override
    public PublicKeyCredentialUserEntity findById(Bytes id) {
        return null;
    }

    @Override
    public List<CredentialRecord> findByUserId(Bytes userId) {
        throw new UnsupportedOperationException("Not asked for");
    }

    @Override
    public PublicKeyCredentialUserEntity findByUsername(String username) {
        throw new UnsupportedOperationException("Not asked for");
    }

    @Override
    public void save(PublicKeyCredentialUserEntity userEntity) {
        throw new UnsupportedOperationException("Not asked for");
    }

    @Override
    public void delete(Bytes id) {
        throw new UnsupportedOperationException("Not asked for");
    }
}
