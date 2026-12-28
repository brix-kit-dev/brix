package io.infra.adapter.identity.provider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import jakarta.servlet.http.HttpServletRequest;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.token.DefaultOAuth2TokenContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.UriComponentsBuilder;

import io.infra.adapter.identity.provider.authorization.ConsoleClient;
import io.infra.adapter.identity.provider.authorization.ConsoleTokenGenerator;
import io.infra.adapter.identity.provider.authorization.HostedLoginAuthentication;
import io.infra.adapter.identity.provider.authorization.PlatformLogin;
import io.infra.adapter.identity.provider.support.LoginSessionRevocations;
import io.infra.adapter.identity.provider.support.Secrets;
import io.runtime.sdk.capability.JwtIssuerCapability;
import io.runtime.sdk.capability.TenantAccessCapability;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The platform console as a client of its own (identity-auth {@code BRX-IA-CLIENT-001}, {@code BRX-IA-CLIENT-002},
 * super-admin {@code BRX-SA-AUTH-003}), over real HTTP. {@link PasskeyStandIn} opens the logins, also those that no
 * passkey gives; the login page itself is in {@link PlatformPasskeyLoginTest}.
 */
@SpringBootTest(classes = PlatformConsoleClientTest.TestApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.DEFINED_PORT)
@ExtendWith(OutputCaptureExtension.class)
class PlatformConsoleClientTest {

    private static final int PORT = IdentityProviderFlowTest.freePort();
    private static final String ISSUER = "http://localhost:" + PORT;
    private static final String CALLBACK = ISSUER + "/bff/platform/callback";
    private static final String PASSKEY = "brix:aal2-phr";
    /** The example of RFC 7636, appendix B. */
    private static final String VERIFIER = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk";
    private static final String CHALLENGE = "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    /** The doubles take any code 1xxxxx for right, once. */
    private static final AtomicInteger CODES = new AtomicInteger(180_000);

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("server.port", () -> PORT);
        registry.add("brix.identity-provider.enabled", () -> "true");
        registry.add("brix.identity-provider.issuer", () -> ISSUER);
        registry.add("brix.identity-provider.login.max-requests-per-source-per-minute", () -> 1000);
        registry.add("brix.identity-provider.session.absolute-timeout", () -> "1h");
        registry.add("brix.identity-provider.platform-console.absolute-timeout", () -> "8h");
    }

    @Autowired
    IdentityProviderAutoConfiguration.ConsoleSecrets secrets;

    @Autowired
    TestCapabilities.FakeIdentities identities;

    @Autowired
    TestCapabilities.InMemoryStateStore store;

    @Autowired
    LoginSessionRevocations revocations;

    @Autowired
    PasskeyStandIn passkey;

    @Autowired
    JwtIssuerCapability issuer;

    @Autowired
    TenantAccessCapability tenants;

    @Autowired
    RegisteredClientRepository clients;

    @BeforeEach
    void reset() {
        identities.adminStatus = "ACTIVE";
        identities.administrators.clear();
        identities.administrators.add(TestCapabilities.ADMIN_ID);
        identities.platformAudit.clear();
    }

    @Test
    void whoIsNotSignedInGoesToThePlatformsOwnLoginPage() {
        Browser browser = new Browser();
        Browser.Response toLogin = browser.get(authorize(ConsoleClient.PLATFORM), "Accept", "text/html");

        assertThat(toLogin.status()).isEqualTo(302);
        assertThat(toLogin.location()).isEqualTo(ISSUER + "/auth/platform/login");
        assertThat(browser.cookies).as("what this login continues with, apart from a staff login's")
                .containsKey("__Host-brix-idp-platform-request").doesNotContainKey("__Host-brix-idp-request");
        assertThat(browser.get(authorize(ConsoleClient.PLATFORM) + "&prompt=none", "Accept", "text/html").location())
                .isEqualTo(CALLBACK + "?error=login_required&state=s1");
    }

    @Test
    void aLoginWithAPasskeyGetsTokensThatNameNoTenant() {
        Instant used = Instant.now().minusSeconds(3);
        Browser browser = usedPasskey(login(PASSKEY, used));
        Browser.Response code = browser.get(authorize(ConsoleClient.PLATFORM), "Accept", "text/html");
        assertThat(code.location()).startsWith(CALLBACK + "?code=").endsWith("&state=s1");

        HttpResponse<String> answer = exchange(ConsoleClient.PLATFORM, codeOf(code));

        assertThat(answer.statusCode()).as(answer.body()).isEqualTo(200);
        JsonNode tokens = JSON.readTree(answer.body());
        JsonNode access = claims(tokens.get("access_token").asString());
        assertThat(access.get("sub").asString()).isEqualTo(String.valueOf(TestCapabilities.ADMIN_ID));
        assertThat(access.get("scope").asString()).isEqualTo("PLATFORM");
        assertThat(access.get("platform_role").asString()).isEqualTo("PLATFORM_SUPER_ADMIN");
        assertThat(access.get("tv").asLong()).isEqualTo(TestCapabilities.ADMIN_TOKEN_VERSION);
        JsonNode id = claims(tokens.get("id_token").asString());
        assertThat(id.get("aud").asString()).isEqualTo("platform-console");
        assertThat(id.get("nonce").asString()).isEqualTo("n1");
        assertThat(id.get("ctx").asString()).isEqualTo("platform");
        for (JsonNode token : List.of(access, id)) {
            assertThat(token.get("acr").asString()).isEqualTo(PASSKEY);
            assertThat(token.get("amr").toString()).isEqualTo("[\"hwk\",\"user\"]");
            assertThat(token.get("auth_time").asLong()).isEqualTo(used.getEpochSecond());
            assertThat(token.has("sid")).isTrue();
            for (String tenantClaim : List.of("tid", "cid", "mid", "mtype", "pid", "ptype")) {
                assertThat(token.has(tenantClaim)).as(tenantClaim).isFalse();
            }
        }
    }

    @Test
    void everyLoginTakesThePasskeyAgain() {
        Browser browser = usedPasskey(login(PASSKEY, Instant.now()));
        assertThat(codeOf(browser.get(authorize(ConsoleClient.PLATFORM), "Accept", "text/html"))).isNotNull();

        assertThat(browser.get(authorize(ConsoleClient.PLATFORM), "Accept", "text/html").location())
                .isEqualTo(ISSUER + "/auth/platform/login");
    }

    /** What the authorization endpoint does not answer to leaves the login alone, however the path is written. */
    @Test
    void onlyAnAuthorizationRequestTakesTheLogin() throws Exception {
        Browser browser = usedPasskey(login(PASSKEY, Instant.now()));
        HttpRequest head = HttpRequest.newBuilder(URI.create(authorize(ConsoleClient.PLATFORM)))
                .method("HEAD", HttpRequest.BodyPublishers.noBody())
                .header("Cookie", IdentityProviderAutoConfiguration.LOGIN_SESSION_COOKIE + "="
                        + browser.cookies.get(IdentityProviderAutoConfiguration.LOGIN_SESSION_COOKIE)).build();
        assertThat(HttpClient.newHttpClient().send(head, HttpResponse.BodyHandlers.discarding())
                .headers().firstValue("Location").orElse("")).doesNotContain("code=");
        assertThat(codeOf(browser.get(authorize(ConsoleClient.PLATFORM), "Accept", "text/html"))).isNotNull();

        assertThat(browser.get(authorize(ConsoleClient.PLATFORM).replace("/authorize", "/%61uthorize"),
                "Accept", "text/html").location()).as("the platform's own login page (BRX-IA-FLOW-005)")
                .isEqualTo(ISSUER + "/auth/platform/login");
    }

    @Test
    void aPasskeyThatWasUsedFiveMinutesAgoIsAskedForAgain() {
        Browser inTime = usedPasskey(login(PASSKEY, Instant.now().minus(Duration.ofMinutes(4))));
        assertThat(codeOf(inTime.get(authorize(ConsoleClient.PLATFORM), "Accept", "text/html"))).isNotNull();

        Browser late = usedPasskey(login(PASSKEY, Instant.now().minus(Duration.ofMinutes(5))));
        assertThat(late.get(authorize(ConsoleClient.PLATFORM), "Accept", "text/html").location())
                .isEqualTo(ISSUER + "/auth/platform/login");
    }

    @Test
    void aLoginThatIsNotForThePlatformOrWithoutAPasskeyGetsNoCode() {
        HostedLoginAuthentication staff = new HostedLoginAuthentication(TestCapabilities.STAFF_ID, "staff",
                TestCapabilities.STAFF_EMAIL, PASSKEY, List.of("hwk", "user"), Instant.now(), "sid-staff",
                HostedLoginAuthentication.CONTEXT_ACTOR, TestCapabilities.CONTEXT_ID, TestCapabilities.TENANT_ID);
        for (HostedLoginAuthentication login : List.of(login("brix:aal2", Instant.now()), staff)) {
            assertThat(usedPasskey(login).get(authorize(ConsoleClient.PLATFORM), "Accept", "text/html").location())
                    .as(login.toString()).startsWith(CALLBACK + "?error=access_denied");
        }

        assertThatIllegalArgumentException().as("a passkey's level without its key").isThrownBy(() ->
                HostedLoginAuthentication.platform(TestCapabilities.ADMIN_ID, "admin", TestCapabilities.ADMIN_EMAIL,
                        PASSKEY, List.of("pwd", "otp"), Instant.now(), "sid", TestCapabilities.ADMIN_PASSKEY));

        Browser administrator = usedPasskey(login(PASSKEY, Instant.now()));
        assertThat(administrator.get(authorize(ConsoleClient.PLATFORM) + "&brix_context=" + TestCapabilities.CONTEXT_ID,
                "Accept", "text/html").location()).as("the platform has no tenant to switch to")
                .startsWith(CALLBACK + "?error=access_denied");
    }

    /** Somebody who works for a tenant and administers the platform has two logins, also in one browser. */
    @Test
    void neitherLoginOfAPersonOpensTheOtherConsole() {
        identities.administrators.add(TestCapabilities.STAFF_ID);
        Browser browser = new Browser();
        signInAsStaff(browser);
        assertThat(browser.get(authorize(ConsoleClient.PLATFORM), "Accept", "text/html").location())
                .isEqualTo(ISSUER + "/auth/platform/login");
        assertThat(codeOf(browser.get(authorize(ConsoleClient.TENANT), "Accept", "text/html")))
                .as("the staff login goes on").isNotNull();

        String session = browser.cookies.get(IdentityProviderAutoConfiguration.LOGIN_SESSION_COOKIE);
        use(browser, login(PASSKEY, Instant.now()));
        assertThat(browser.cookies.get(IdentityProviderAutoConfiguration.LOGIN_SESSION_COOKIE))
                .as("a new ID for the authenticated session").isNotEqualTo(session);
        assertThat(codeOf(browser.get(authorize(ConsoleClient.PLATFORM), "Accept", "text/html"))).isNotNull();
        assertThat(codeOf(browser.get(authorize(ConsoleClient.TENANT), "Accept", "text/html")))
                .as("and next to the platform's").isNotNull();

        Browser administrator = usedPasskey(login(PASSKEY, Instant.now()));
        assertThat(administrator.get(authorize(ConsoleClient.TENANT), "Accept", "text/html").location())
                .isEqualTo(ISSUER + "/auth/login");
    }

    @Test
    void noClientUsesTheOthersCodeOrRefreshToken() {
        String platforms = codeOf(usedPasskey(login(PASSKEY, Instant.now()))
                .get(authorize(ConsoleClient.PLATFORM), "Accept", "text/html"));
        assertRefused(exchange(ConsoleClient.TENANT, platforms), "the staff client");
        assertRefused(exchange(ConsoleClient.PLATFORM, platforms), "a code that was tried by another client");

        Browser staff = new Browser();
        signInAsStaff(staff);
        String staffs = codeOf(staff.get(authorize(ConsoleClient.TENANT), "Accept", "text/html"));
        assertRefused(exchange(ConsoleClient.PLATFORM, staffs), "the platform's client");

        assertRefused(renew(ConsoleClient.TENANT, refreshToken(signedIn("sid-4"))),
                "the staff client, a refresh token");
        assertRefused(renew(ConsoleClient.PLATFORM, refreshToken(exchange(ConsoleClient.TENANT,
                codeOf(staff.get(authorize(ConsoleClient.TENANT), "Accept", "text/html"))))),
                "the platform's client, a refresh token");

        assertThat(new Browser().get(authorize(ConsoleClient.TENANT).replace("/bff/callback", "/bff/platform/callback"),
                "Accept", "text/html").status()).as("each client has its own redirect URI").isEqualTo(400);
    }

    /** After the platform console's absolute timeout no renewal helps, so an administrator uses the passkey again. */
    @Test
    void aLoginGivesNoTokensAfterItsLongestTime() {
        Instant now = Instant.now();
        ConsoleTokenGenerator tokens = new ConsoleTokenGenerator(issuer, identities, tenants, revocations, ISSUER, JSON,
                Duration.ofHours(8), Clock.fixed(now, ZoneOffset.UTC));

        assertThat(tokens.generate(accessTokenFor(login(PASSKEY, now.minus(Duration.ofHours(8)).plusSeconds(1)))))
                .as("a second before").isNotNull();
        assertThatExceptionOfType(OAuth2AuthenticationException.class).isThrownBy(() ->
                        tokens.generate(accessTokenFor(login(PASSKEY, now.minus(Duration.ofHours(8))))))
                .satisfies(refused -> assertThat(refused.getError().getErrorCode()).isEqualTo("invalid_grant"));
    }

    private OAuth2TokenContext accessTokenFor(HostedLoginAuthentication login) {
        return DefaultOAuth2TokenContext.builder().principal(login).tokenType(OAuth2TokenType.ACCESS_TOKEN)
                .registeredClient(clients.findByClientId(ConsoleClient.PLATFORM.clientId())).build();
    }

    /** Which of the reasons it was is in the log, with who: the client is only told that it is over. */
    @Test
    void theLogSaysWhyALoginGetsNothing(CapturedOutput log) {
        String line = "client=platform-console identity=" + TestCapabilities.ADMIN_ID + " reason=";
        usedPasskey(login("brix:aal2", Instant.now())).get(authorize(ConsoleClient.PLATFORM), "Accept", "text/html");
        assertThat(log).contains("event=identity.authorization.refused " + line + "login_not_taken");

        String token = refreshToken(signedIn("sid-5"));
        identities.administrators.clear();
        renew(token);
        assertThat(log).contains("event=identity.token.refused " + line + "grant_ended");
        reset();
        identities.adminStatus = "DISABLED";
        renew(token);
        assertThat(log).contains("event=identity.token.refused " + line + "identity_not_active");
        reset();
        revocations.revoke("sid-5");
        renew(token);
        assertThat(log).contains("event=identity.token.refused " + line + "login_ended")
                .doesNotContain("sid-5").doesNotContain(token);
    }

    @Test
    void anAdministratorWhoseGrantOrIdentityEndsGetsNoTokens() {
        String code = codeOf(usedPasskey(login(PASSKEY, Instant.now()))
                .get(authorize(ConsoleClient.PLATFORM), "Accept", "text/html"));
        identities.administrators.clear();
        assertRefused(exchange(ConsoleClient.PLATFORM, code), "the grant ended before the code was used");
        reset();

        String renewed = refreshToken(renew(refreshToken(signedIn("sid-1"))));
        assertThat(renewed).as("as long as nothing has changed").isNotNull();
        identities.administrators.clear();
        assertRefused(renew(renewed), "the grant ended");
        reset();

        String next = refreshToken(signedIn("sid-2"));
        for (String status : List.of("DISABLED", "PENDING_SETUP", "LOCKED")) {
            identities.adminStatus = status;
            assertRefused(renew(next), status);
        }
        reset();

        String ended = refreshToken(signedIn("sid-3"));
        revocations.revoke("sid-3");
        assertRefused(renew(ended), "the login session ended");
        assertThat(store.entries.entrySet()).as("remembered as long as a console's tokens can be renewed")
                .anySatisfy(entry -> {
                    assertThat(entry.getKey()).endsWith("sid:revoked:" + Secrets.sha256("sid-3"));
                    assertThat(entry.getValue().expiresAt()).isAfter(Instant.now().plus(Duration.ofHours(7)));
                });
    }

    /** Somebody else may have the token, so whoever holds it is out, and the administrator is told (AUDIT-001). */
    @Test
    void aRefreshTokenThatComesTwiceEndsTheLoginAndIsInThePlatformAudit() {
        String first = refreshToken(signedIn("sid-7"));
        String second = refreshToken(renew(first));
        assertThat(identities.platformAudit).isEmpty();

        assertRefused(renew(first), "it was used before");
        assertRefused(renew(second), "the login is over for everybody");
        assertThat(identities.platformAudit)
                .containsExactly("session-end " + TestCapabilities.ADMIN_ID + " REFRESH_TOKEN_REPLAYED null");

        String unrecorded = refreshToken(signedIn("sid-8"));
        String renewed = refreshToken(renew(unrecorded));
        identities.platformAuditFails = true;
        assertThat(renew(unrecorded).statusCode()).as("the audit takes nothing").isGreaterThanOrEqualTo(500);
        identities.platformAuditFails = false;
        assertRefused(renew(renewed), "the login is over all the same");
        assertThat(identities.platformAudit).hasSize(1);
        assertRefused(renew(unrecorded), "the console asks again");
        assertThat(identities.platformAudit).as("and nobody misses it").hasSize(2);
        assertRefused(renew(unrecorded), "once more");
        assertThat(identities.platformAudit).as("which is told once").hasSize(2);
    }

    @Test
    void aRequestNeedsPkce() {
        String without = authorize(ConsoleClient.PLATFORM).replaceAll("&code_challenge[^&]*", "");
        String plain = authorize(ConsoleClient.PLATFORM).replace("=S256", "=plain");
        for (String request : List.of(without, plain)) {
            assertThat(usedPasskey(login(PASSKEY, Instant.now())).get(request, "Accept", "text/html").location())
                    .startsWith(CALLBACK + "?error=invalid_request");
        }
    }

    private static HostedLoginAuthentication login(String acr, Instant used) {
        return login(acr, used, UUID.randomUUID().toString());
    }

    private static HostedLoginAuthentication login(String acr, Instant used, String sid) {
        return HostedLoginAuthentication.platform(TestCapabilities.ADMIN_ID, "admin", TestCapabilities.ADMIN_EMAIL, acr,
                List.of("hwk", "user"), used, sid, TestCapabilities.ADMIN_PASSKEY);
    }

    /** A browser whose user has just used a passkey, which opened that login. */
    private Browser usedPasskey(HostedLoginAuthentication login) {
        Browser browser = new Browser();
        use(browser, login);
        return browser;
    }

    private void use(Browser browser, HostedLoginAuthentication login) {
        passkey.login = login;
        assertThat(browser.get(ISSUER + "/auth/platform/stand-in").status()).isEqualTo(200);
    }

    private static void signInAsStaff(Browser browser) {
        browser.get(authorize(ConsoleClient.TENANT), "Accept", "text/html");
        String csrf = browser.get(ISSUER + "/auth/api/state").json().get("csrfToken").asString();
        browser.post(ISSUER + "/auth/api/identify", "{\"identifier\":\"" + TestCapabilities.STAFF_EMAIL + "\"}",
                "X-CSRF-TOKEN", csrf);
        browser.post(ISSUER + "/auth/api/password", "{\"password\":\"" + TestCapabilities.STAFF_PASSWORD + "\"}",
                "X-CSRF-TOKEN", csrf);
        assertThat(browser.post(ISSUER + "/auth/api/totp", "{\"code\":\"" + CODES.incrementAndGet() + "\"}",
                "X-CSRF-TOKEN", csrf).json().get("step").asString()).isEqualTo("done");
    }

    private static String authorize(ConsoleClient client) {
        return ISSUER + "/oauth2/authorize?response_type=code&client_id=" + client.clientId()
                + "&scope=openid%20profile%20email&state=s1&nonce=n1&code_challenge=" + CHALLENGE
                + "&code_challenge_method=S256&redirect_uri=" + ISSUER + client.callbackPath();
    }

    private static String codeOf(Browser.Response redirect) {
        return UriComponentsBuilder.fromUriString(redirect.location()).build().getQueryParams().getFirst("code");
    }

    private HttpResponse<String> signedIn(String sid) {
        return exchange(ConsoleClient.PLATFORM, codeOf(usedPasskey(login(PASSKEY, Instant.now(), sid))
                .get(authorize(ConsoleClient.PLATFORM), "Accept", "text/html")));
    }

    private HttpResponse<String> exchange(ConsoleClient client, String code) {
        return tokenRequest(client, "grant_type=authorization_code&code=" + code + "&code_verifier=" + VERIFIER
                + "&redirect_uri=" + ISSUER + client.callbackPath());
    }

    private HttpResponse<String> renew(String refreshToken) {
        return renew(ConsoleClient.PLATFORM, refreshToken);
    }

    private HttpResponse<String> renew(ConsoleClient client, String refreshToken) {
        return tokenRequest(client, "grant_type=refresh_token&refresh_token=" + refreshToken);
    }

    private HttpResponse<String> tokenRequest(ConsoleClient client, String form) {
        try {
            return HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(ISSUER + "/oauth2/token"))
                    .header("Authorization", Secrets.basicAuthorization(client.clientId(), secrets.of(client)))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(form)).build(), HttpResponse.BodyHandlers.ofString());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String refreshToken(HttpResponse<String> answer) {
        assertThat(answer.statusCode()).as(answer.body()).isEqualTo(200);
        return JSON.readTree(answer.body()).get("refresh_token").asString();
    }

    private static void assertRefused(HttpResponse<String> answer, String why) {
        assertThat(answer.statusCode()).as(why).isEqualTo(400);
        assertThat(JSON.readTree(answer.body()).get("error").asString()).as(why).isEqualTo("invalid_grant");
    }

    private static JsonNode claims(String token) {
        return JSON.readTree(new String(Base64.getUrlDecoder().decode(token.split("\\.")[1]), StandardCharsets.UTF_8));
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    @Import(TestCapabilities.class)
    static class TestApplication {

        @Bean
        PasskeyStandIn passkeyStandIn() {
            return new PasskeyStandIn();
        }
    }

    /** Opens the login that the test has prepared, as the page does after a passkey. */
    @RestController
    static class PasskeyStandIn {

        volatile HostedLoginAuthentication login;

        @GetMapping("/auth/platform/stand-in")
        void use(HttpServletRequest request) {
            PlatformLogin.open(request, login);
        }
    }
}
