package io.infra.adapter.identity.provider.authorization;

import java.util.Arrays;
import java.util.Optional;
import java.util.Set;

import io.runtime.sdk.capability.JwtIssuerCapability.AuthenticationContext;

/**
 * The consoles whose users sign in at the hosted login. Each is a client of its own, and its policy
 * says which login it takes (identity-auth {@code BRX-IA-CLIENT-001}, {@code BRX-IA-CLIENT-002}).
 *
 * @since 3.4.0
 */
public enum ConsoleClient {

    /** Staff of the tenants, in the tenant that the login selected, always with two factors. */
    TENANT("tenant-console", "/bff/callback", "/auth/login", HostedLoginAuthentication.CONTEXT_ACTOR,
            Set.of("brix:aal2", AuthenticationContext.PHISHING_RESISTANT)),
    /** The platform's administrators, in no tenant, every time with a phishing-resistant authenticator. */
    PLATFORM("platform-console", "/bff/platform/callback", "/auth/platform/login",
            HostedLoginAuthentication.CONTEXT_PLATFORM, Set.of(AuthenticationContext.PHISHING_RESISTANT));

    private final String clientId;
    private final String callbackPath;
    private final String loginPath;
    private final String contextKind;
    private final Set<String> levels;

    ConsoleClient(String clientId, String callbackPath, String loginPath, String contextKind, Set<String> levels) {
        this.clientId = clientId;
        this.callbackPath = callbackPath;
        this.loginPath = loginPath;
        this.contextKind = contextKind;
        this.levels = levels;
    }

    static Optional<ConsoleClient> of(String clientId) {
        return Arrays.stream(values()).filter(client -> client.clientId.equals(clientId)).findFirst();
    }

    public String clientId() {
        return clientId;
    }

    /** Where the console's BFF takes the authorization code. */
    public String callbackPath() {
        return callbackPath;
    }

    /** The console's own login page: neither leads to the other's ({@code BRX-IA-FLOW-005}). */
    public String loginPath() {
        return loginPath;
    }

    /** Whether the login is for this console and was strong enough for it. */
    boolean takes(HostedLoginAuthentication login) {
        return contextKind.equals(login.getContextKind()) && levels.contains(login.getAcr());
    }
}
