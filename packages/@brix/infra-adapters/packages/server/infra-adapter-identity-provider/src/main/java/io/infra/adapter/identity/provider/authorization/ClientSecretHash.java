package io.infra.adapter.identity.provider.authorization;

import java.util.List;
import java.util.function.Consumer;

import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.server.authorization.authentication.ClientSecretAuthenticationProvider;

import io.infra.adapter.identity.provider.support.Secrets;

/**
 * Compares the secret of the tenant console's client by its SHA-256. By default Spring Security
 * makes a BCrypt hash of it at the first token request and computes that at every further one,
 * which was more than half of the work of a renewal, and takes no secret of more than 72 bytes.
 * Such a hash slows down whoever guesses the passwords of a stolen database. This secret is a
 * random value unless the operator sets one, is kept nowhere but in this process, which has it in
 * plain text too, and wrong ones count for the request limit (standard-link plan point 45c-5,
 * D290).
 *
 * @since 3.4.0
 */
public final class ClientSecretHash implements PasswordEncoder {

    @Override
    public String encode(CharSequence secret) {
        return Secrets.sha256(secret.toString());
    }

    @Override
    public boolean matches(CharSequence presented, String expected) {
        return Secrets.matches(expected, encode(presented));
    }

    /** Has the authorization server compare the secrets of its clients this way. */
    public Consumer<List<AuthenticationProvider>> install() {
        return providers -> providers.forEach(provider -> {
            if (provider instanceof ClientSecretAuthenticationProvider clientSecrets) {
                clientSecrets.setPasswordEncoder(this);
            }
        });
    }
}
