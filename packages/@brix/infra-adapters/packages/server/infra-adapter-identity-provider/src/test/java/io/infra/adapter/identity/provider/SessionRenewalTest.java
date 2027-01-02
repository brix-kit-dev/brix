package io.infra.adapter.identity.provider;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import tools.jackson.databind.JsonNode;

import io.infra.adapter.identity.provider.bff.BffCookies;
import io.infra.adapter.identity.provider.bff.BffSession;
import io.infra.adapter.identity.provider.bff.BffSessionStore;
import io.infra.adapter.identity.provider.support.Secrets;

/**
 * Renewing the tokens of a console's session (standard-link plan §11.1, point 45c-5, D290). The BFF asks its own
 * process's token endpoint, so all its requests come from one address: they count for nobody's limit, and a token
 * endpoint that cannot answer for now ends nobody's session.
 */
@SpringBootTest(classes = IdentityProviderFlowTest.TestApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.DEFINED_PORT)
class SessionRenewalTest {

    private static final int PORT = IdentityProviderFlowTest.freePort();
    private static final String ISSUER = "http://localhost:" + PORT;
    private static final int LIMIT = 60;
    private static final int THREADS = 8;
    /** RFC 6749 §2.3.1 has a client form-encode its secret, and BCrypt takes no more than 72 bytes. */
    private static final String SECRET = "a+b/c%20d=e&f:g h".repeat(5);
    private static final AtomicInteger ADDRESSES = new AtomicInteger();
    private static final AtomicInteger CODES = new AtomicInteger(150_000);

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("server.port", () -> PORT);
        registry.add("brix.identity-provider.enabled", () -> "true");
        registry.add("brix.identity-provider.issuer", () -> ISSUER);
        registry.add("brix.identity-provider.login.max-requests-per-source-per-minute", () -> LIMIT);
        // The browsers come through a proxy on this machine, so that only the BFF and a stranger come from it.
        registry.add("server.forward-headers-strategy", () -> "native");
        registry.add("server.tomcat.threads.max", () -> THREADS);
        registry.add("brix.identity-provider.tenant-console.client-secret", () -> SECRET);
    }

    BffSessionStore sessions;

    @Autowired
    void sessionsOf(IdentityProviderAutoConfiguration.ConsoleBffs bffs) {
        sessions = bffs.tenant().sessions();
    }

    @Autowired
    OAuth2AuthorizationService authorizations;

    @Autowired
    RegisteredClientRepository clients;

    @Autowired
    TestCapabilities.FakeIdentities identities;

    @Autowired
    TestCapabilities.FakeTenants tenants;

    @Autowired
    TestCapabilities.InMemoryStateStore store;

    @BeforeEach
    void reset() {
        identities.status = "ACTIVE";
        identities.unavailable = false;
        tenants.staffRole = "MEMBER";
        tenants.staffVersion = 3;
        store.failing = key -> false;
    }

    @Test
    void theBffsOwnRequestsCountForNobodysLimit() {
        Browser browser = loggedIn();
        String id = browser.cookies.get(BffCookies.SESSION);

        for (int renewal = 1; renewal <= LIMIT + 5; renewal++) {
            BffSession before = runOut(id);
            assertThat(whoami(browser)).as("renewal " + renewal).containsKey("sub");
            assertThat(sessions.find(id).orElseThrow().refreshToken()).isNotEqualTo(before.refreshToken());
        }

        // Whoever does not know the BFF's secret is limited like any other caller, also from this machine.
        Browser stranger = new Browser();
        int refused = 0;
        for (int attempt = 0; attempt <= LIMIT; attempt++) {
            refused += stranger.post(ISSUER + "/oauth2/token", "{}", "Authorization", "Basic dGVuYW50LWNvbnNvbGU6eA==")
                    .status() == 429 ? 1 : 0;
        }
        assertThat(refused).isPositive();
        runOut(id);
        assertThat(whoami(browser)).as("the address is over its limit now, the session is not").containsKey("sub");
    }

    @Test
    void aTokenEndpointThatCannotAnswerForNowEndsNoSession() {
        Browser browser = loggedIn();
        String id = browser.cookies.get(BffCookies.SESSION);
        identities.unavailable = true;

        // A token that has not run out goes on working while it lasts.
        BffSession session = sessions.find(id).orElseThrow();
        sessions.save(id, IdentityProviderFlowTest.withAccessTokenUntil(session, System.currentTimeMillis() / 1000 + 20));
        assertThat(whoami(browser)).containsKey("sub");

        runOut(id);
        for (String path : new String[] {"/api/test/whoami", "/bff/session"}) {
            Browser.Response later = browser.get(ISSUER + path);
            assertThat(later.status()).as(path).isEqualTo(503);
            assertThat(later.header("Retry-After")).as(path).isNotNull();
        }
        assertThat(browser.cookies).containsKey(BffCookies.SESSION);
        assertThat(sessions.find(id)).isPresent();

        identities.unavailable = false;
        assertThat(eventually(browser)).containsKey("sub");
        // An identity that may not sign in any more is another matter.
        identities.status = "DISABLED";
        runOut(id);
        assertThat(whoami(browser)).isEmpty();
        assertThat(sessions.find(id)).isEmpty();
    }

    /** The state store answers again once the BFF has given up, when the new tokens are about to be stored. */
    @Test
    void aRenewalThatIsReadyTooLateUsesNoTokenUp() {
        Browser browser = loggedIn();
        runOut(browser.cookies.get(BffCookies.SESSION));
        AtomicInteger written = new AtomicInteger();
        store.failing = key -> {
            if (key.startsWith("idp:authz:token:") && written.getAndIncrement() == 0) {
                sleep(11_000);
            }
            return false;
        };

        assertThat(browser.get(ISSUER + "/api/test/whoami").status()).isEqualTo(503);
        assertThat(eventually(browser)).containsKey("sub");
    }

    /** Spring Security makes a BCrypt hash of a client's secret when it is first used, and computes it at every request. */
    @Test
    void aRenewalComputesNoPasswordHash() {
        loggedIn();
        assertThat(clients.findByClientId("tenant-console").getClientSecret()).doesNotContain("bcrypt");
    }

    /** A request that waits for a thread of the host is still carried out after the BFF has given up. */
    @Test
    void aRenewalThatTheBffHasGivenUpIsNoStolenToken() throws Exception {
        Browser browser = loggedIn();
        String id = browser.cookies.get(BffCookies.SESSION);
        String usedUp = runOut(id).refreshToken();
        assertThat(whoami(browser)).containsKey("sub");

        assertThat(renewal(usedUp, System.currentTimeMillis() - 1).statusCode()).isEqualTo(503);
        runOut(id);
        assertThat(whoami(browser)).containsKey("sub");

        assertThat(renewal(usedUp, System.currentTimeMillis() + 8_000).body()).contains("invalid_grant");
        runOut(id);
        assertThat(whoami(browser)).as("a token that is used twice ends the login").isEmpty();
    }

    @Test
    void newTokensThatTheStoreDoesNotTakeUseNoTokenUp() {
        Browser browser = loggedIn();
        runOut(browser.cookies.get(BffCookies.SESSION));
        for (String part : new String[] {"idp:authz:token:", "idp:authz:id:"}) {
            store.failing = key -> key.startsWith(part);
            assertThat(browser.get(ISSUER + "/api/test/whoami").status()).as(part).isEqualTo(503);
            store.failing = key -> false;
            assertThat(eventually(browser)).as(part).containsKey("sub");
            runOut(browser.cookies.get(BffCookies.SESSION));
        }
    }

    /** The token endpoint needs one of the threads that the requests of those sessions wait with. */
    @Test
    void asManySessionsAsTheHostHasThreadsComeBackAtOnce() throws Exception {
        List<Browser> browsers = new ArrayList<>();
        for (int i = 0; i < THREADS; i++) {
            browsers.add(loggedIn());
        }
        browsers.forEach(browser -> runOut(browser.cookies.get(BffCookies.SESSION)));
        ExecutorService staff = Executors.newFixedThreadPool(THREADS);
        try {
            CyclicBarrier gate = new CyclicBarrier(THREADS);
            List<Future<Integer>> answers = new ArrayList<>();
            for (Browser browser : browsers) {
                answers.add(staff.submit(() -> {
                    gate.await(10, TimeUnit.SECONDS);
                    return browser.get(ISSUER + "/api/test/whoami").status();
                }));
            }
            for (Future<Integer> answer : answers) {
                // The BFF gives up on the token endpoint after 10 seconds.
                assertThat(answer.get(8, TimeUnit.SECONDS)).isIn(200, 503);
            }
        } finally {
            staff.shutdownNow();
        }
        for (Browser browser : browsers) {
            assertThat(sessions.find(browser.cookies.get(BffCookies.SESSION))).isPresent();
            assertThat(whoami(browser)).containsKey("sub");
        }
    }

    /** Multi-tenant §8.2: the tokens of the former role are refused, and the session gets those of the new one. */
    @Test
    void whoHasAnotherRoleGoesOnWithoutSigningInAgain() {
        Browser browser = loggedIn();
        String id = browser.cookies.get(BffCookies.SESSION);
        JsonNode before = browser.get(ISSUER + "/bff/session").json();
        String tokenId = (String) whoami(browser).get("jti");
        assertThat(before.at("/context/memberType").asString()).isEqualTo("MEMBER");

        tenants.staffRole = "ADMIN";
        tenants.staffVersion = 4;
        JsonNode after = browser.get(ISSUER + "/bff/session").json();

        assertThat(after.at("/context/memberType").asString()).isEqualTo("ADMIN");
        assertThat(after.get("permissions").toString()).contains("tenant:member:invite");
        assertThat(after.get("csrfToken")).as("it is the same session").isEqualTo(before.get("csrfToken"));
        assertThat(after.get("authentication")).isEqualTo(before.get("authentication"));
        assertThat(browser.cookies.get(BffCookies.SESSION)).isEqualTo(id);
        Map<String, Object> renewed = whoami(browser);
        assertThat(renewed).containsEntry("mtype", "ADMIN").containsEntry("mver", 4);
        assertThat(renewed.get("jti")).isNotEqualTo(tokenId);

        browser.get(ISSUER + "/bff/session");
        assertThat(whoami(browser).get("jti")).as("once is enough").isEqualTo(renewed.get("jti"));
    }

    /** The console keeps the permissions that it has then: it must not take nobody's answer for "none". */
    @Test
    void permissionsThatCannotBeReadAreMissingInTheAnswer() {
        Browser browser = loggedIn();
        IdentityProviderFlowTest.ApiProbe.permissionsUnreadable = true;
        try {
            JsonNode session = browser.get(ISSUER + "/bff/session").json();
            assertThat(session.get("authenticated").asBoolean()).isTrue();
            assertThat(session.has("permissions")).isFalse();
        } finally {
            IdentityProviderFlowTest.ApiProbe.permissionsUnreadable = false;
        }
        assertThat(browser.get(ISSUER + "/bff/session").json().get("permissions").toString()).contains("tenant:");
    }

    /** The page asks as often as it had calls under way, and a refresh token that is used twice would end the login. */
    @Test
    void severalCallsAtOnceRenewTheTokensOfANewRoleOnce() throws Exception {
        Browser browser = loggedIn();
        AtomicInteger stored = new AtomicInteger();
        store.failing = key -> {
            if (key.startsWith("idp:authz:")) {
                stored.incrementAndGet();
            }
            return false;
        };
        tenants.staffVersion = 4;
        browser.get(ISSUER + "/bff/session");
        int once = stored.getAndSet(0);
        assertThat(once).isPositive();
        tenants.staffRole = "ADMIN";
        tenants.staffVersion = 5;
        ExecutorService page = Executors.newFixedThreadPool(4);
        try {
            CyclicBarrier gate = new CyclicBarrier(4);
            List<Future<String>> answers = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                answers.add(page.submit(() -> {
                    gate.await(10, TimeUnit.SECONDS);
                    return browser.get(ISSUER + "/bff/session").json().get("permissions").toString();
                }));
            }
            for (Future<String> answer : answers) {
                assertThat(answer.get(20, TimeUnit.SECONDS)).contains("tenant:member:invite");
            }
        } finally {
            page.shutdownNow();
        }
        assertThat(stored).as("the four have one renewal").hasValue(once);
        runOut(browser.cookies.get(BffCookies.SESSION));
        assertThat(whoami(browser)).as("the login stands").containsEntry("mver", 5);
    }

    @Test
    void aNewRoleWaitsForATokenEndpointThatCannotAnswerForNow() {
        Browser browser = loggedIn();
        tenants.staffRole = "ADMIN";
        tenants.staffVersion = 4;
        identities.unavailable = true;
        Browser.Response later = browser.get(ISSUER + "/bff/session");
        assertThat(later.status()).as("the token that is left is refused everywhere").isEqualTo(503);
        assertThat(later.header("Retry-After")).isNotNull();

        identities.unavailable = false;
        assertThat(eventually(browser)).containsKey("sub");
        for (int i = 0; i < 50 && browser.get(ISSUER + "/bff/session").status() != 200; i++) {
            sleep(200);
        }
        assertThat(whoami(browser)).containsEntry("mver", 4);
    }

    /** The BFF signs in to the token endpoint and to the revocation endpoint with the same secret. */
    @Test
    void aLogoutRevokesTheRefreshToken() {
        Browser browser = loggedIn();
        String refreshToken = sessions.find(browser.cookies.get(BffCookies.SESSION)).orElseThrow().refreshToken();
        String csrf = browser.get(ISSUER + "/bff/session").json().get("csrfToken").asString();

        assertThat(browser.post(ISSUER + "/bff/logout", "{}", "X-Brix-CSRF", csrf).status()).isEqualTo(200);
        OAuth2Authorization ended = authorizations.findByToken(refreshToken, OAuth2TokenType.REFRESH_TOKEN);
        assertThat(ended == null || ended.getRefreshToken().isInvalidated()).isTrue();
    }

    /** The session's access token has run out. */
    private BffSession runOut(String id) {
        BffSession session = sessions.find(id).orElseThrow();
        sessions.save(id, IdentityProviderFlowTest.withAccessTokenUntil(session, 0L));
        return session;
    }

    private static Map<String, Object> whoami(Browser browser) {
        return IdentityProviderFlowTest.apiClaims(browser.get(ISSUER + "/api/test/whoami"));
    }

    /** The answer once the BFF asks again, which it does a few seconds after the token endpoint failed. */
    private static Map<String, Object> eventually(Browser browser) {
        long until = System.nanoTime() + 20_000_000_000L;
        while (System.nanoTime() < until && browser.get(ISSUER + "/api/test/whoami").status() != 200) {
            sleep(200);
        }
        return whoami(browser);
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Asks for new tokens as the BFF does, which waits for the answer until {@code answerBy}. */
    private static HttpResponse<String> renewal(String refreshToken, long answerBy) throws Exception {
        return HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(ISSUER + "/oauth2/token"))
                .header("Authorization", Secrets.basicAuthorization("tenant-console", SECRET))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("grant_type=refresh_token&refresh_token=" + refreshToken
                        + "&brix_answer_by=" + answerBy)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static Browser loggedIn() {
        Browser browser = new Browser("203.0.113." + ADDRESSES.incrementAndGet());
        browser.get(browser.get(ISSUER + "/bff/login").location(), "Accept", "text/html");
        String csrf = browser.get(ISSUER + "/auth/api/state").json().get("csrfToken").asString();
        browser.post(ISSUER + "/auth/api/identify", "{\"identifier\":\"" + TestCapabilities.STAFF_EMAIL + "\"}",
                "X-CSRF-TOKEN", csrf);
        browser.post(ISSUER + "/auth/api/password", "{\"password\":\"" + TestCapabilities.STAFF_PASSWORD + "\"}",
                "X-CSRF-TOKEN", csrf);
        String next = browser.post(ISSUER + "/auth/api/totp", "{\"code\":\"" + CODES.incrementAndGet() + "\"}",
                "X-CSRF-TOKEN", csrf).json().get("continueUrl").asString();
        assertThat(URI.create(next).getPath()).isEqualTo("/oauth2/authorize");
        browser.get(browser.get(next, "Accept", "text/html").location());
        assertThat(browser.cookies).containsKey(BffCookies.SESSION);
        return browser;
    }
}
