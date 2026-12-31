package io.infra.adapter.identity.provider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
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
import io.runtime.sdk.capability.IdentityAccountCapability.PlatformPasskeyRecord;

/**
 * The platform console's session at the BFF (identity-auth §8 and §12, super-admin {@code BRX-SA-SEC-014}, root
 * S-20): a session of its own, whose tokens never reach the browser.
 */
@SpringBootTest(classes = PlatformConsoleSessionTest.TestApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.DEFINED_PORT)
@ExtendWith(OutputCaptureExtension.class)
class PlatformConsoleSessionTest {

    private static final int PORT = IdentityProviderFlowTest.freePort();
    private static final String ISSUER = "http://localhost:" + PORT;
    private static final String SESSION = "__Host-brix-platform-session";
    private static final String BINDING = "__Host-brix-platform-login";
    private static final String CSRF = "X-Brix-CSRF";
    private static final int LIMIT = 60;
    private static final int THREADS = 8;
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
        registry.add("server.tomcat.threads.max", () -> THREADS);
    }

    @Autowired
    TestCapabilities.FakeIdentities identities;

    @Autowired
    TestCapabilities.SigningIssuer issuer;

    @Autowired
    TestCapabilities.InMemoryStateStore stateStore;

    @Autowired
    PlatformConsoleClientTest.PasskeyStandIn passkey;

    @Autowired
    LoginSessionRevocations revocations;

    @Autowired
    OAuth2AuthorizationService authorizations;

    BffSessionStore sessions;
    BffSessionStore staffSessions;

    @Autowired
    void sessionsOf(IdentityProviderAutoConfiguration.ConsoleBffs bffs) {
        sessions = bffs.platform().sessions();
        staffSessions = bffs.tenant().sessions();
    }

    @BeforeEach
    void reset() {
        identities.adminStatus = "ACTIVE";
        identities.platformAudit.clear();
        identities.administrators.clear();
        identities.administrators.add(TestCapabilities.ADMIN_ID);
        identities.unavailable = false;
        identities.loginStands = (identityId, authenticatedAt) -> true;
        identities.passkeys.putIfAbsent(TestCapabilities.ADMIN_PASSKEY, new PlatformPasskeyRecord(
                TestCapabilities.ADMIN_ID, TestCapabilities.ADMIN_USER_HANDLE, TestCapabilities.ADMIN_PASSKEY, "",
                List.of(), false));
        stateStore.failing = key -> false;
        issuer.platformPermissions = List.of("platform:tenant:read", "platform:audit:read");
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

    /** The Dispatcher leaves out empty segments and decodes the others before it looks for the endpoint. */
    @ParameterizedTest
    @ValueSource(strings = {"/api/%70latform/probe", "/%61pi/platform/probe", "/api//platform/probe",
            "//api/platform/probe"})
    void aPathOfThePlatformsNeverGetsTheStaffsTokenHoweverItIsSpelled(String path) {
        Browser browser = newBrowser();
        signInAsStaff(browser);
        signIn(browser);
        assertThat(IdentityProviderFlowTest.apiClaims(browser.get(ISSUER + path)))
                .containsEntry("sub", String.valueOf(TestCapabilities.ADMIN_ID));
    }

    @Test
    void aWriteNeedsTheSessionsCsrfToken() {
        Browser browser = signedIn();
        String api = ISSUER + "/api/platform/probe";
        assertThat(browser.post(api, "{}").status()).isEqualTo(403);
        assertThat(browser.post(api, "{}", CSRF, "wrong").status()).isEqualTo(403);
        assertThat(IdentityProviderFlowTest.apiClaims(browser.post(api, "{}", CSRF, csrf(browser))))
                .containsEntry("scope", "PLATFORM");

        assertThat(browser.post(ISSUER + "/api/platform/auth/login", "{}").status())
                .as("the address of the older login is like any other below /api/platform/").isEqualTo(403);
    }

    /** That creation has a session of its own, and nobody who is signed in stands in for it (super-admin BRX-SA-BOOT-004). */
    @Test
    void theCreationOfTheFirstAdministratorNeverGetsAnAdministratorsToken() {
        Browser browser = signedIn();
        assertThat(IdentityProviderFlowTest.apiClaims(browser.post(
                ISSUER + "/api/platform/bootstrap/create-first-admin", "{}", CSRF, csrf(browser)))).isEmpty();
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
        TestCapabilities.InMemoryStateStore.Entry before = entry(id);
        assertThat(callApi(browser)).isNotEmpty();
        assertThat(entry(id)).as("its use is recorded").isNotSameAs(before);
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

    /** The request has read the session, and the logout or the next login comes before it writes the session back. */
    @ParameterizedTest(name = "with new tokens: {0}, by a new login: {1}")
    @CsvSource({"false, false", "true, false", "false, true", "true, true"})
    void aRequestUnderWayDoesNotBringASessionBackThatHasEnded(boolean renewal, boolean newLogin) {
        Browser browser = signedIn();
        String id = browser.cookies.get(SESSION);
        String csrf = csrf(browser);
        BffSession session = stored(browser);
        Instant now = Instant.now();
        sessions.save(id, with(session, renewal ? now : now.minusSeconds(120),
                Instant.ofEpochSecond(session.absoluteExpiresAt()), renewal ? 0 : session.accessTokenExpiresAt()));
        Browser otherTab = newBrowser();
        otherTab.cookies.putAll(browser.cookies);
        AtomicBoolean ended = new AtomicBoolean();
        stateStore.failing = key -> {
            if (key.contains("bff:platform:session:") && ended.compareAndSet(false, true)) {
                if (newLogin) {
                    signIn(otherTab);
                } else {
                    assertThat(otherTab.post(ISSUER + "/bff/platform/logout", "{}", CSRF, csrf).status())
                            .isEqualTo(200);
                }
            }
            return false;
        };

        assertThat(callApi(browser)).isEmpty();
        assertThat(ended).isTrue();
        assertThat(sessions.find(id)).isEmpty();
        assertThat(callApi(otherTab).isEmpty()).as("the session of the new login goes on").isEqualTo(!newLogin);
        assertThat(String.join("\n", identities.platformAudit)).as("nobody else had its token")
                .doesNotContain("REFRESH_TOKEN_REPLAYED");
    }

    /**
     * An administrator confirms in a small window who they are, and the console's page stays open meanwhile (root
     * BRX-RS-SECURITY-015): whatever that page asks before the new cookie is there, somebody is signed in.
     */
    @Test
    void theSessionBeforeGoesOnUntilTheNewLoginIsDone() {
        Browser smallWindow = signedIn();
        Browser page = newBrowser();
        page.cookies.putAll(smallWindow.cookies);
        String authorize = smallWindow.get(ISSUER + "/bff/platform/login").location();
        usePasskey(smallWindow);
        String callback = smallWindow.get(authorize, "Accept", "text/html").location();
        List<Boolean> answers = new ArrayList<>();
        stateStore.failing = key -> {
            answers.add(page.get(ISSUER + "/bff/platform/session").json().get("authenticated").asBoolean());
            return false;
        };

        smallWindow.get(callback);

        stateStore.failing = key -> false;
        assertThat(answers).as("at each step of the login").hasSizeGreaterThan(3).doesNotContain(false);
        assertThat(callApi(smallWindow)).containsEntry("scope", "PLATFORM");
        assertThat(callApi(page)).as("and then it is over").isEmpty();
    }

    /** It may arrive after the cookie of the new login, and would take that one. */
    @Test
    void theAnswerToACallOfTheSessionBeforeTakesNoCookie() {
        Browser browser = signedIn();
        Browser late = newBrowser();
        late.cookies.putAll(browser.cookies);
        signIn(browser);

        assertThat(late.get(ISSUER + "/bff/platform/session").json().get("authenticated").asBoolean()).isFalse();
        assertThat(callApi(late)).isEmpty();
        assertThat(late.setCookieLines).isEmpty();
    }

    /** Its user has to see that, and signs out again. */
    @Test
    void aLogoutThatTheStoreDoesNotRecordChangesNothing() {
        Browser browser = signedIn();
        String csrf = csrf(browser);
        stateStore.failing = key -> key.contains("sid:revoked:");
        Browser.Response later = browser.post(ISSUER + "/bff/platform/logout", "{}", CSRF, csrf);
        assertThat(later.status()).isEqualTo(503);
        assertThat(later.header("Retry-After")).isEqualTo("5");
        runOut(browser);
        assertThat(callApi(browser)).containsEntry("scope", "PLATFORM");

        stateStore.failing = key -> false;
        assertThat(browser.post(ISSUER + "/bff/platform/logout", "{}", CSRF, csrf).status()).isEqualTo(200);
        assertThat(browser.cookies).doesNotContainKey(SESSION);
    }

    /**
     * Another administrator has reset or revoked them, or they have set up again (identity-auth
     * {@code BRX-IA-RECOVERY-001}): nobody waits for the next renewal. It is over for good, and what the same browser has
     * at the staff console is not.
     */
    @Test
    void aSessionIsOverAsSoonAsItsLoginCountsNoMore(CapturedOutput output) {
        Browser browser = newBrowser();
        signInAsStaff(browser);
        Instant used = Instant.now().minus(Duration.ofMinutes(4)).truncatedTo(ChronoUnit.SECONDS);
        String authorize = browser.get(ISSUER + "/bff/platform/login").location();
        usePasskey(browser, used);
        browser.get(browser.get(authorize, "Accept", "text/html").location());
        String id = browser.cookies.get(SESSION);
        BffSession session = stored(browser);
        List<String> asked = new CopyOnWriteArrayList<>();
        identities.loginStands = (identityId, authenticatedAt) -> {
            asked.add(identityId + " " + authenticatedAt);
            return asked.size() < 3;
        };

        assertThat(callApi(browser)).containsEntry("scope", "PLATFORM");
        assertThat(browser.get(ISSUER + "/bff/platform/session").json().get("authenticated").asBoolean()).isTrue();
        assertThat(callApi(browser)).as("its token would have been good for minutes").isEmpty();
        identities.loginStands = (identityId, authenticatedAt) -> true;
        assertThat(callApi(browser)).as("and it does not come back").isEmpty();

        assertThat(new HashSet<>(asked)).containsExactly(TestCapabilities.ADMIN_ID + " " + used);
        assertThat(sessions.find(id)).isEmpty();
        assertThat(revocations.isRevoked(session.sid())).isTrue();
        OAuth2Authorization ended = authorizations.findByToken(session.refreshToken(), OAuth2TokenType.REFRESH_TOKEN);
        assertThat(ended == null || ended.getRefreshToken().isInvalidated()).isTrue();
        assertThat(output).contains("event=identity.bff.login_over client=platform-console identity="
                + TestCapabilities.ADMIN_ID);
        assertThat(whoami(browser)).containsEntry("sub", String.valueOf(TestCapabilities.STAFF_ID));
    }

    @Test
    void anAdministratorWhoseGrantHasEndedIsOutAtOnce() {
        Browser browser = signedIn();
        assertThat(callApi(browser)).containsEntry("scope", "PLATFORM");

        identities.administrators.clear();

        assertThat(callApi(browser)).isEmpty();
        assertThat(browser.get(ISSUER + "/bff/platform/session").json().get("authenticated").asBoolean()).isFalse();
    }

    /** The owner's database does not answer: nobody can say whether the login still counts, so nobody says no. */
    @Test
    void aSessionWhoseLoginNobodyCanJudgeForNowIsNotOver() {
        Browser browser = signedIn();
        identities.unavailable = true;
        for (String path : List.of("/bff/platform/session", "/api/platform/probe")) {
            Browser.Response later = browser.get(ISSUER + path);
            assertThat(later.status()).as(path).isEqualTo(503);
            assertThat(later.header("Retry-After")).as(path).isNotNull();
        }

        identities.unavailable = false;
        assertThat(callApi(browser)).containsEntry("scope", "PLATFORM");
    }

    /** They have another passkey that is older than the login, and removed the one that it was made with. */
    @Test
    void anAdministratorWhosePasskeyIsGoneIsOutAtTheNextRenewal(CapturedOutput output) {
        Browser browser = signedIn();
        String id = browser.cookies.get(SESSION);
        BffSession before = runOut(browser);
        assertThat(callApi(browser)).containsEntry("scope", "PLATFORM");
        assertThat(stored(browser).refreshToken()).isNotEqualTo(before.refreshToken());

        identities.passkeys.remove(TestCapabilities.ADMIN_PASSKEY);
        runOut(browser);
        assertThat(callApi(browser)).isEmpty();
        assertThat(sessions.find(id)).isEmpty();
        assertThat(output).contains("event=identity.bff.refresh_failed client=platform-console identity="
                + TestCapabilities.ADMIN_ID);
    }

    /** An issuer of the host's own may leave the claim out: the Dispatcher then finds no permission either. */
    @Test
    void aTokenThatNamesNoPermissionsGivesNone() {
        issuer.platformPermissions = null;
        assertThat(signedIn().get(ISSUER + "/bff/platform/session").json().get("permissions").toString())
                .isEqualTo("[]");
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

    /** The token endpoint needs one of the threads that the requests of both consoles wait with. */
    @Test
    void asManySessionsOfBothConsolesAsTheHostHasThreadsComeBackAtOnce() throws Exception {
        List<Browser> staff = new ArrayList<>();
        List<Browser> administrators = new ArrayList<>();
        for (int i = 0; i < THREADS / 2; i++) {
            staff.add(newBrowser());
            signInAsStaff(staff.get(i));
            String id = staff.get(i).cookies.get(BffCookies.SESSION);
            staffSessions.save(id, IdentityProviderFlowTest.withAccessTokenUntil(
                    staffSessions.find(id).orElseThrow(), 0L));
            administrators.add(signedIn());
            runOut(administrators.get(i));
        }
        ExecutorService everybody = Executors.newFixedThreadPool(THREADS);
        try {
            CyclicBarrier gate = new CyclicBarrier(THREADS);
            List<Future<Integer>> answers = new ArrayList<>();
            for (int i = 0; i < THREADS; i++) {
                Browser browser = (i % 2 == 0 ? staff : administrators).get(i / 2);
                String path = i % 2 == 0 ? "/api/test/whoami" : "/api/platform/probe";
                answers.add(everybody.submit(() -> {
                    gate.await(10, TimeUnit.SECONDS);
                    return browser.get(ISSUER + path).status();
                }));
            }
            for (Future<Integer> answer : answers) {
                // The BFF gives up on the token endpoint after 10 seconds.
                assertThat(answer.get(8, TimeUnit.SECONDS)).isIn(200, 503);
            }
        } finally {
            everybody.shutdownNow();
        }
        for (int i = 0; i < THREADS / 2; i++) {
            assertThat(whoami(staff.get(i))).containsKey("sub");
            assertThat(callApi(administrators.get(i))).containsKey("sub");
        }
    }

    /** A number without a unit means milliseconds: a session would be over before its first request. */
    @ParameterizedTest
    @ValueSource(strings = {"session.idle-timeout", "session.absolute-timeout", "platform-console.idle-timeout",
            "platform-console.absolute-timeout"})
    void aHostWhoseSessionsEndAtOnceDoesNotStart(String setting) {
        new WebApplicationContextRunner().withUserConfiguration(TestApplication.class)
                .withPropertyValues("brix.identity-provider.enabled=true", "brix.identity-provider.issuer=" + ISSUER,
                        "brix.identity-provider." + setting + "=30")
                .run(host -> assertThat(host).getFailure().rootCause()
                        .hasMessageContaining("brix.identity-provider." + setting).hasMessageContaining("PT0.03S"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/tenant/members", "/platform/../tenant", "/platformer", "//elsewhere.example/platform",
            "https://elsewhere.example/platform", "/platform/%2e%2e/tenant", "/platform/.%2E", "/platform/%zz",
            "/platform/%2", "/auth/platform/login", "/auth/platform/verified?next=/platform",
            "/auth/platform/verified/", "/auth/platform/verified/../account", "/Auth/platform/verified"})
    void aLoginLandsNowhereButInThePlatformConsole(String returnTo) {
        Browser browser = newBrowser();
        String authorize = browser.get(ISSUER + "/bff/platform/login?returnTo="
                + URLEncoder.encode(returnTo, StandardCharsets.UTF_8)).location();
        usePasskey(browser);
        assertThat(browser.get(browser.get(authorize, "Accept", "text/html").location()).location())
                .isEqualTo(ISSUER + "/platform");
    }

    /**
     * A sensitive operation asks how long ago the passkey was used (root BRX-RS-SECURITY-015). A console that is in use
     * gets new tokens all the time: they say when its user signed in, not when they were made.
     */
    @Test
    void aRenewedSessionStillSaysWhenItsPasskeyWasUsed() {
        Instant used = Instant.now().minus(Duration.ofMinutes(4)).truncatedTo(ChronoUnit.SECONDS);
        Browser browser = newBrowser();
        String authorize = browser.get(ISSUER + "/bff/platform/login").location();
        usePasskey(browser, used);
        browser.get(browser.get(authorize, "Accept", "text/html").location());

        for (int renewals = 0; renewals < 3; renewals++) {
            assertThat(callApi(browser)).containsEntry("acr", "brix:aal2-phr").extractingByKey("auth_time").asString()
                    .as("after " + renewals + " renewals").isEqualTo(String.valueOf(used.getEpochSecond()));
            assertThat(browser.get(ISSUER + "/bff/platform/session").json().at("/authentication/authTime").asString())
                    .isEqualTo(used.toString());
            String token = runOut(browser).accessToken();
            callApi(browser);
            assertThat(stored(browser).accessToken()).as("it was renewed").isNotEqualTo(token);
        }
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
        usePasskey(browser, Instant.now());
    }

    private void usePasskey(Browser browser, Instant at) {
        passkey.login = HostedLoginAuthentication.platform(TestCapabilities.ADMIN_ID, "admin",
                TestCapabilities.ADMIN_EMAIL, "brix:aal2-phr", List.of("hwk", "user"), at,
                UUID.randomUUID().toString(), TestCapabilities.ADMIN_PASSKEY);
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
        return entry(id).expiresAt();
    }

    /** What the store keeps of the session: a new entry each time that somebody has written it. */
    private TestCapabilities.InMemoryStateStore.Entry entry(String id) {
        return stateStore.entries.get("idp:bff:platform:session:" + Secrets.sha256(id));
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

    /** Stands in for the Dispatcher: shows whose token reached it, however the path is spelled. */
    @RestController
    static class PlatformApi {

        @RequestMapping("/**")
        Map<String, Object> claims(@RequestHeader(value = "Authorization", required = false) String authorization) {
            return IdentityProviderFlowTest.ApiProbe.claims(authorization);
        }
    }
}
