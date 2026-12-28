package io.infra.adapter.identity.provider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import tools.jackson.databind.JsonNode;

import io.infra.adapter.identity.provider.authorization.HostedLoginAuthentication;
import io.infra.adapter.identity.provider.bff.BffCookies;
import io.infra.adapter.identity.provider.bff.BffSession;
import io.infra.adapter.identity.provider.bff.BffSessionStore;
import io.infra.adapter.identity.provider.support.LoginSessionRevocations;
import io.infra.adapter.identity.provider.support.Secrets;

/**
 * The platform console's session at the BFF (identity-auth §8 and §12, super-admin {@code BRX-SA-SEC-014}, root
 * S-20): a session of its own, whose tokens never reach the browser.
 */
@SpringBootTest(classes = PlatformConsoleSessionTest.TestApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.DEFINED_PORT)
class PlatformConsoleSessionTest {

    private static final int PORT = IdentityProviderFlowTest.freePort();
    private static final String ISSUER = "http://localhost:" + PORT;
    private static final String SESSION = "__Host-brix-platform-session";
    private static final String BINDING = "__Host-brix-platform-login";
    private static final String CSRF = "X-Brix-CSRF";
    private static final int LIMIT = 60;
    /** How a signed token begins; this provider signs only JWTs. */
    private static final Pattern JWT = Pattern.compile("eyJ[\\w-]+\\.[\\w-]*\\.");
    private static final AtomicInteger ADDRESSES = new AtomicInteger();
    /** The doubles take any code 1xxxxx for right, once. */
    private static final AtomicInteger CODES = new AtomicInteger(120_000);

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("server.port", () -> PORT);
        registry.add("brix.identity-provider.enabled", () -> "true");
        registry.add("brix.identity-provider.issuer", () -> ISSUER);
        registry.add("brix.identity-provider.login.max-requests-per-source-per-minute", () -> LIMIT);
        // The browsers come through a proxy on this machine, so that only the BFF and a stranger come from it.
        registry.add("server.forward-headers-strategy", () -> "native");
    }

    @Autowired
    TestCapabilities.FakeIdentities identities;

    @Autowired
    TestCapabilities.InMemoryStateStore stateStore;

    @Autowired
    PlatformConsoleClientTest.PasskeyStandIn passkey;

    @Autowired
    LoginSessionRevocations revocations;

    @Autowired
    OAuth2AuthorizationService authorizations;

    BffSessionStore sessions;

    @Autowired
    void sessionsOf(IdentityProviderAutoConfiguration.ConsoleBffs bffs) {
        sessions = bffs.platform().sessions();
    }

    @BeforeEach
    void reset() {
        identities.adminStatus = "ACTIVE";
        identities.administrators.clear();
        identities.administrators.add(TestCapabilities.ADMIN_ID);
        identities.unavailable = false;
        stateStore.failing = key -> false;
    }

    @Test
    void aLoginWithAPasskeyOpensASessionAndTheBrowserNeverHoldsAToken() {
        Browser browser = newBrowser();
        Browser.Response start = browser.get(ISSUER + "/bff/platform/login?returnTo=/platform/tenants");
        assertThat(start.status()).isEqualTo(302);
        assertThat(start.location()).startsWith(ISSUER + "/oauth2/authorize?").contains("client_id=platform-console");
        assertThat(browser.setCookieLines.get(BINDING))
                .contains("Secure").contains("HttpOnly").contains("SameSite=Lax").contains("Path=/");
        assertThat(browser.get(start.location(), "Accept", "text/html").location())
                .isEqualTo(ISSUER + "/auth/platform/login");

        usePasskey(browser);
        Browser.Response landed = browser.get(browser.get(start.location(), "Accept", "text/html").location());
        assertThat(landed.status()).isEqualTo(302);
        assertThat(landed.location()).isEqualTo(ISSUER + "/platform/tenants");
        assertThat(browser.setCookieLines.get(SESSION)).contains("Secure").contains("HttpOnly")
                .contains("SameSite=Strict").contains("Path=/").doesNotContain("Domain");
        assertThat(browser.cookies).doesNotContainKey(BINDING);

        JsonNode session = browser.get(ISSUER + "/bff/platform/session").json();
        assertThat(session.get("authenticated").asBoolean()).isTrue();
        assertThat(session.at("/identity/id").asString()).isEqualTo(String.valueOf(TestCapabilities.ADMIN_ID));
        assertThat(session.get("context").toString()).isEqualTo("{\"kind\":\"platform\"}");
        assertThat(session.get("permissions").toString())
                .isEqualTo("[\"platform:audit:read\",\"platform:tenant:read\"]");
        assertThat(session.at("/authentication/acr").asString()).isEqualTo("brix:aal2-phr");
        assertThat(callApi(browser)).containsEntry("sub", String.valueOf(TestCapabilities.ADMIN_ID))
                .containsEntry("scope", "PLATFORM");

        BffSession stored = stored(browser);
        assertThat(stateStore.dump()).doesNotContain(stored.accessToken()).doesNotContain(stored.refreshToken())
                .doesNotContain(browser.cookies.get(SESSION));
        assertThat(stored.accessToken()).as("the check below knows this provider's tokens").containsPattern(JWT);
        for (String response : browser.received) {
            assertThat(response).doesNotContain(stored.refreshToken()).doesNotContainPattern(JWT);
        }
    }

    /** Somebody who works for a tenant and administers the platform has two sessions, also in one browser. */
    @Test
    void neitherConsoleTakesTheOthersSession() {
        Browser browser = newBrowser();
        signInAsStaff(browser);
        signIn(browser);
        String staff = String.valueOf(TestCapabilities.STAFF_ID);
        String administrator = String.valueOf(TestCapabilities.ADMIN_ID);
        assertThat(whoami(browser)).containsEntry("sub", staff);
        assertThat(callApi(browser)).containsEntry("sub", administrator);
        assertThat(browser.get(ISSUER + "/bff/session").json().at("/identity/id").asString()).isEqualTo(staff);
        assertThat(browser.get(ISSUER + "/bff/platform/session").json().at("/identity/id").asString())
                .isEqualTo(administrator);

        String staffSession = browser.cookies.get(BffCookies.SESSION);
        browser.cookies.put(BffCookies.SESSION, browser.cookies.get(SESSION));
        browser.cookies.put(SESSION, staffSession);
        assertThat(whoami(browser)).isEmpty();
        assertThat(callApi(browser)).isEmpty();
        assertThat(browser.get(ISSUER + "/bff/session").json().get("authenticated").asBoolean()).isFalse();
        assertThat(browser.get(ISSUER + "/bff/platform/session").json().get("authenticated").asBoolean()).isFalse();
    }

    @Test
    void aWriteNeedsTheSessionsCsrfToken() {
        Browser browser = signedIn();
        String api = ISSUER + "/api/platform/probe";
        assertThat(browser.post(api, "{}").status()).isEqualTo(403);
        assertThat(browser.post(api, "{}", CSRF, "wrong").status()).isEqualTo(403);
        assertThat(IdentityProviderFlowTest.apiClaims(browser.post(api, "{}", CSRF, csrf(browser))))
                .containsEntry("scope", "PLATFORM");

        assertThat(IdentityProviderFlowTest.apiClaims(browser.post(ISSUER + "/api/platform/auth/login", "{}")))
                .as("the legacy login goes on in this browser, without the session").isEmpty();
    }

    @Test
    void aSessionEndsAfterHalfAnHourWithoutUseAndAfterTwelveHoursAnyway() {
        Browser browser = signedIn();
        String id = browser.cookies.get(SESSION);
        Instant now = Instant.now();
        assertThat(keptUntil(id)).isCloseTo(now.plus(Duration.ofMinutes(30)), within(10, ChronoUnit.SECONDS));
        assertThat(Instant.parse(browser.get(ISSUER + "/bff/platform/session").json().get("expiresAt").asString()))
                .isCloseTo(now.plus(Duration.ofHours(12)), within(10, ChronoUnit.SECONDS));

        Instant end = now.plus(Duration.ofMinutes(5));
        BffSession session = stored(browser);
        sessions.save(id, with(session, now.minusSeconds(120), end, session.accessTokenExpiresAt()));
        assertThat(callApi(browser)).as("its use is recorded").isNotEmpty();
        assertThat(stored(browser).lastSeenAt()).isGreaterThanOrEqualTo(now.getEpochSecond());
        assertThat(keptUntil(id)).as("which makes it no longer").isCloseTo(end, within(2, ChronoUnit.SECONDS));
    }

    @Test
    void aLogoutEndsTheSessionItsTokensAndItsLoginAndNothingOfTheStaffs() {
        Browser browser = newBrowser();
        signInAsStaff(browser);
        signIn(browser);
        BffSession session = stored(browser);
        String id = browser.cookies.get(SESSION);
        String staffCsrf = browser.get(ISSUER + "/bff/session").json().get("csrfToken").asString();
        String csrf = csrf(browser);

        assertThat(browser.post(ISSUER + "/bff/platform/logout", "{}").status()).isEqualTo(403);
        assertThat(browser.post(ISSUER + "/bff/platform/logout", "{}", CSRF, staffCsrf).status()).isEqualTo(403);
        assertThat(browser.post(ISSUER + "/bff/platform/logout", "{}", CSRF, csrf).status()).isEqualTo(200);

        assertThat(browser.cookies).doesNotContainKey(SESSION);
        assertThat(sessions.find(id)).isEmpty();
        OAuth2Authorization ended = authorizations.findByToken(session.refreshToken(), OAuth2TokenType.REFRESH_TOKEN);
        assertThat(ended == null || ended.getRefreshToken().isInvalidated()).isTrue();
        assertThat(revocations.isRevoked(session.sid())).isTrue();

        assertThat(browser.get(ISSUER + "/bff/session").json().get("authenticated").asBoolean()).isTrue();
        assertThat(browser.get(browser.get(ISSUER + "/bff/login").location(), "Accept", "text/html").location())
                .as("the staff login goes on").startsWith(ISSUER + "/bff/callback?code=");
    }

    /** The request has read the session, and the logout comes before it writes the session back. */
    @ParameterizedTest(name = "with new tokens: {0}")
    @ValueSource(booleans = {false, true})
    void aRequestUnderWayDoesNotBringALoggedOutSessionBack(boolean renewal) {
        Browser browser = signedIn();
        String id = browser.cookies.get(SESSION);
        String csrf = csrf(browser);
        BffSession session = stored(browser);
        Instant now = Instant.now();
        sessions.save(id, with(session, renewal ? now : now.minusSeconds(120),
                Instant.ofEpochSecond(session.absoluteExpiresAt()), renewal ? 0 : session.accessTokenExpiresAt()));
        Browser otherTab = newBrowser();
        otherTab.cookies.putAll(browser.cookies);
        AtomicBoolean loggedOut = new AtomicBoolean();
        stateStore.failing = key -> {
            if (key.contains("bff:platform:session:") && loggedOut.compareAndSet(false, true)) {
                assertThat(otherTab.post(ISSUER + "/bff/platform/logout", "{}", CSRF, csrf).status()).isEqualTo(200);
            }
            return false;
        };

        assertThat(callApi(browser)).isEmpty();
        assertThat(loggedOut).isTrue();
        assertThat(sessions.find(id)).isEmpty();
    }

    @Test
    void anAdministratorWhoseGrantHasEndedIsOutAtTheNextRenewal() {
        Browser browser = signedIn();
        String id = browser.cookies.get(SESSION);
        BffSession before = runOut(browser);
        assertThat(callApi(browser)).containsEntry("scope", "PLATFORM");
        assertThat(stored(browser).refreshToken()).isNotEqualTo(before.refreshToken());

        identities.administrators.clear();
        runOut(browser);
        assertThat(callApi(browser)).isEmpty();
        assertThat(browser.cookies).doesNotContainKey(SESSION);
        assertThat(sessions.find(id)).isEmpty();
    }

    @Test
    void aSessionThatCannotBeRenewedForNowIsNotOver() {
        Browser browser = signedIn();
        runOut(browser);
        identities.unavailable = true;
        for (String path : List.of("/bff/platform/session", "/api/platform/probe")) {
            Browser.Response later = browser.get(ISSUER + path);
            assertThat(later.status()).as(path).isEqualTo(503);
            assertThat(later.header("Retry-After")).as(path).isNotNull();
        }

        identities.unavailable = false;
        long until = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        while (System.nanoTime() < until && browser.get(ISSUER + "/api/platform/probe").status() != 200) {
            pause();
        }
        assertThat(callApi(browser)).containsEntry("scope", "PLATFORM");
    }

    /** They all come from this machine's address, as a stranger's do who came in through a proxy on it. */
    @Test
    void theBffsOwnRequestsCountForNobodysLimit() {
        Browser browser = signedIn();
        Browser stranger = new Browser();
        int status = 0;
        for (int attempt = 0; attempt <= LIMIT; attempt++) {
            status = stranger.get(ISSUER + "/bff/platform/session").status();
        }
        assertThat(status).isEqualTo(429);

        runOut(browser);
        assertThat(callApi(browser)).containsEntry("scope", "PLATFORM");
    }

    @ParameterizedTest
    @ValueSource(strings = {"/tenant/members", "/platform/../tenant", "/platformer", "//elsewhere.example/platform",
            "https://elsewhere.example/platform"})
    void aLoginLandsNowhereButInThePlatformConsole(String returnTo) {
        Browser browser = newBrowser();
        String authorize = browser.get(ISSUER + "/bff/platform/login?returnTo="
                + URLEncoder.encode(returnTo, StandardCharsets.UTF_8)).location();
        usePasskey(browser);
        assertThat(browser.get(browser.get(authorize, "Accept", "text/html").location()).location())
                .isEqualTo(ISSUER + "/platform");
    }

    @Test
    void aLoginIsFinishedByTheBrowserThatBeganItAndAtItsOwnConsole() {
        for (String callback : List.of("/bff/platform/callback", "/bff/callback")) {
            Browser browser = newBrowser();
            String authorize = browser.get(ISSUER + "/bff/platform/login").location();
            usePasskey(browser);
            String finish = browser.get(authorize, "Accept", "text/html").location()
                    .replace("/bff/platform/callback", callback);
            Browser who = callback.contains("platform") ? newBrowser() : browser;
            assertThat(who.get(finish).location()).isEqualTo(ISSUER
                    + (callback.contains("platform") ? "/auth/platform" : "/auth") + "/error?reason=login_expired");
            assertThat(who.cookies).doesNotContainKey(SESSION).doesNotContainKey(BffCookies.SESSION);
        }
    }

    private static Browser newBrowser() {
        return new Browser("198.51.100." + ADDRESSES.incrementAndGet());
    }

    private Browser signedIn() {
        Browser browser = newBrowser();
        signIn(browser);
        return browser;
    }

    private void signIn(Browser browser) {
        String authorize = browser.get(ISSUER + "/bff/platform/login").location();
        usePasskey(browser);
        browser.get(browser.get(authorize, "Accept", "text/html").location());
        assertThat(browser.cookies).containsKey(SESSION);
    }

    private void usePasskey(Browser browser) {
        passkey.login = HostedLoginAuthentication.platform(TestCapabilities.ADMIN_ID, "admin",
                TestCapabilities.ADMIN_EMAIL, "brix:aal2-phr", List.of("hwk", "user"), Instant.now(),
                UUID.randomUUID().toString());
        assertThat(browser.get(ISSUER + "/auth/platform/stand-in").status()).isEqualTo(200);
    }

    private static void signInAsStaff(Browser browser) {
        browser.get(browser.get(ISSUER + "/bff/login").location(), "Accept", "text/html");
        String csrf = browser.get(ISSUER + "/auth/api/state").json().get("csrfToken").asString();
        browser.post(ISSUER + "/auth/api/identify", "{\"identifier\":\"" + TestCapabilities.STAFF_EMAIL + "\"}",
                "X-CSRF-TOKEN", csrf);
        browser.post(ISSUER + "/auth/api/password", "{\"password\":\"" + TestCapabilities.STAFF_PASSWORD + "\"}",
                "X-CSRF-TOKEN", csrf);
        String next = browser.post(ISSUER + "/auth/api/totp", "{\"code\":\"" + CODES.incrementAndGet() + "\"}",
                "X-CSRF-TOKEN", csrf).json().get("continueUrl").asString();
        browser.get(browser.get(next, "Accept", "text/html").location());
        assertThat(browser.cookies).containsKey(BffCookies.SESSION);
    }

    private static String csrf(Browser browser) {
        return browser.get(ISSUER + "/bff/platform/session").json().get("csrfToken").asString();
    }

    /** The claims of the token that reaches the platform's API. */
    private static Map<String, Object> callApi(Browser browser) {
        return IdentityProviderFlowTest.apiClaims(browser.get(ISSUER + "/api/platform/probe"));
    }

    /** The claims of the token that reaches any other API. */
    private static Map<String, Object> whoami(Browser browser) {
        return IdentityProviderFlowTest.apiClaims(browser.get(ISSUER + "/api/test/whoami"));
    }

    private BffSession stored(Browser browser) {
        return sessions.find(browser.cookies.get(SESSION)).orElseThrow();
    }

    /** Until when the store keeps the session. */
    private Instant keptUntil(String id) {
        return stateStore.entries.entrySet().stream()
                .filter(entry -> entry.getKey().endsWith("bff:platform:session:" + Secrets.sha256(id)))
                .map(entry -> entry.getValue().expiresAt()).findFirst().orElseThrow();
    }

    /** The session's access token has run out. */
    private BffSession runOut(Browser browser) {
        BffSession session = stored(browser);
        sessions.save(browser.cookies.get(SESSION), IdentityProviderFlowTest.withAccessTokenUntil(session, 0L));
        return session;
    }

    /** The same session, used last and ending at these times. */
    private static BffSession with(BffSession s, Instant lastSeen, Instant end, long accessTokenExpiresAt) {
        return new BffSession(s.csrfToken(), s.createdAt(), end.getEpochSecond(), lastSeen.getEpochSecond(),
                s.accessToken(), accessTokenExpiresAt, s.refreshToken(), s.idToken(), s.subject(), s.email(),
                s.username(), s.contextKind(), s.contextId(), s.tenantId(), s.tenantName(), s.memberType(), s.acr(),
                s.amr(), s.authTime(), s.sid());
    }

    private static void pause() {
        try {
            Thread.sleep(200);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    @Import(TestCapabilities.class)
    static class TestApplication {

        @Bean
        PlatformConsoleClientTest.PasskeyStandIn passkeyStandIn() {
            return new PlatformConsoleClientTest.PasskeyStandIn();
        }

        @Bean
        IdentityProviderFlowTest.ApiProbe apiProbe(TestCapabilities.FakeTenants tenants) {
            return new IdentityProviderFlowTest.ApiProbe(tenants);
        }

        @Bean
        PlatformApi platformApi() {
            return new PlatformApi();
        }
    }

    /** Stands in for the Dispatcher below the platform's path: shows whose token reached it. */
    @RestController
    static class PlatformApi {

        @RequestMapping({"/api/platform/probe", "/api/platform/auth/login"})
        Map<String, Object> claims(@RequestHeader(value = "Authorization", required = false) String authorization) {
            return IdentityProviderFlowTest.ApiProbe.claims(authorization);
        }
    }
}
