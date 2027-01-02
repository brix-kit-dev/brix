package io.infra.adapter.identity.provider.authorization;

import java.util.Arrays;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

import io.runtime.sdk.capability.JwtIssuerCapability.AuthenticationContext;

/**
 * The consoles whose users sign in at the hosted login. Each is a client of its own, and its policy
 * says which login it takes (identity-auth {@code BRX-IA-CLIENT-001}, {@code BRX-IA-CLIENT-002}).
 *
 * @since 3.4.0
 */
public enum ConsoleClient {

    /** Staff of the tenants, in the tenant that the login selected, always with two factors. */
    TENANT("tenant-console", "/bff", "/auth/login", "/auth/error", null, HostedLoginAuthentication.CONTEXT_ACTOR,
            Set.of(AuthenticationContext.TWO_FACTORS, AuthenticationContext.PHISHING_RESISTANT)),
    /** The platform's administrators, in no tenant, every time with a phishing-resistant authenticator. */
    PLATFORM("platform-console", "/bff/platform", "/auth/platform/login", "/auth/platform/error",
            "/auth/platform/verified", HostedLoginAuthentication.CONTEXT_PLATFORM, Set.of(AuthenticationContext.PHISHING_RESISTANT));

    private static final String AUTHORIZATION = "/oauth2/authorize";

    private final String clientId;
    private final String bffPath;
    private final String loginPath;
    private final String errorPath;
    private final String verifiedPath;
    private final String contextKind;
    private final Set<String> levels;

    ConsoleClient(String clientId, String bffPath, String loginPath, String errorPath, String verifiedPath,
                  String contextKind, Set<String> levels) {
        this.clientId = clientId;
        this.bffPath = bffPath;
        this.loginPath = loginPath;
        this.errorPath = errorPath;
        this.verifiedPath = verifiedPath;
        this.contextKind = contextKind;
        this.levels = levels;
    }

    static Optional<ConsoleClient> of(String clientId) {
        return Arrays.stream(values()).filter(client -> client.clientId.equals(clientId)).findFirst();
    }

    /** The console that a browser is on its way to with a request of the identity protocol surface, if to any. */
    public static Optional<ConsoleClient> soughtBy(String path, String clientId) {
        if (AUTHORIZATION.equals(path)) {
            return of(clientId);
        }
        // The one console's paths lie below the other's.
        return Stream.of(PLATFORM, TENANT).filter(client -> path.startsWith(client.bffPath + "/")).findFirst();
    }

    public String clientId() {
        return clientId;
    }

    /** Where the console's BFF answers. */
    public String bffPath() {
        return bffPath;
    }

    /** Where the console's BFF takes the authorization code. */
    public String callbackPath() {
        return bffPath + "/callback";
    }

    /** The console's own login page: neither leads to the other's ({@code BRX-IA-FLOW-005}). */
    public String loginPath() {
        return loginPath;
    }

    /** The page that tells why the console's login did not succeed and starts it again. */
    public String errorPath() {
        return errorPath;
    }

    /**
     * The page at which a login ends that only confirmed who is signed in, as before a sensitive operation (root
     * {@code BRX-RS-SECURITY-015}), so that the console's page stays as it is; {@code null} when no operation of the
     * console asks for that.
     */
    public String verifiedPath() {
        return verifiedPath;
    }

    /** Whether the login is for this console and was strong enough for it. */
    boolean takes(HostedLoginAuthentication login) {
        return takes(login.getContextKind(), login.getAcr());
    }

    /** Whether a login for that context at that level is for this console and strong enough for it. */
    public boolean takes(String kind, String level) {
        return kind != null && contextKind.equals(kind) && level != null && levels.contains(level);
    }
}
