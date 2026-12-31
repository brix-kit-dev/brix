package io.infra.adapter.identity.provider;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import io.infra.adapter.identity.provider.support.LoginSessionRevocations;
import io.infra.adapter.identity.provider.support.Secrets;
import tools.jackson.databind.JsonNode;

/**
 * The login of the platform's administrators with a passkey (identity-auth {@code BRX-IA-FLOW-001},
 * {@code BRX-IA-CRED-002}; M1 slice 4, point 6), over real HTTP from the console's first page to its session.
 */
@SpringBootTest(classes = PlatformPasskeyLoginTest.TestApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.DEFINED_PORT)
@ExtendWith(OutputCaptureExtension.class)
class PlatformPasskeyLoginTest {

    private static final int PORT = IdentityProviderFlowTest.freePort();
    private static final String ISSUER = "http://localhost:" + PORT;
    private static final String LOGIN = ISSUER + "/auth/api/platform/login";
    private static final String SESSION = "__Host-brix-platform-session";
    private static final String CHALLENGE = "__Host-brix-idp-platform-challenge";
    private static final int REFUSALS = 20;
    private static final AtomicInteger ADDRESSES = new AtomicInteger();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("server.port", () -> PORT);
        registry.add("brix.identity-provider.enabled", () -> "true");
        registry.add("brix.identity-provider.issuer", () -> ISSUER);
        // Each browser comes through a proxy on this machine from an address of its own.
        registry.add("server.forward-headers-strategy", () -> "native");
    }

    @Autowired
    TestCapabilities.FakeIdentities identities;

    @Autowired
    TestCapabilities.InMemoryStateStore store;

    @Autowired
    IdentityProviderAutoConfiguration.ConsoleBffs bffs;

    @Autowired
    LoginSessionRevocations revocations;

    private TestPasskey passkey;

    @BeforeEach
    void anAdministratorWithAPasskey() {
        identities.adminStatus = "ACTIVE";
        identities.administrators.clear();
        identities.administrators.add(TestCapabilities.ADMIN_ID);
        identities.unavailable = false;
        identities.loginStands = (identityId, authenticatedAt) -> true;
        identities.platformAuditFails = false;
        identities.platformAudit.clear();
        store.failing = key -> false;
        store.unreadable = key -> false;
        passkey = registered(TestPasskey.SYNCHRONIZED);
    }

    @Test
    void aPasskeyOpensTheConsole() {
        Browser browser = newBrowser();
        String toLogin = browser.get(browser.get(ISSUER + "/bff/platform/login?returnTo=/platform/tenants").location(),
                "Accept", "text/html").location();
        assertThat(toLogin).isEqualTo(ISSUER + "/auth/platform/login");

        JsonNode asked = browser.get(LOGIN).json();
        JsonNode request = asked.get("publicKey");
        assertThat(request.get("rpId").asString()).isEqualTo("localhost");
        assertThat(request.get("userVerification").asString()).isEqualTo("required");
        assertThat(request.get("timeout").asLong()).isEqualTo(300_000);
        assertThat(request.has("allowCredentials")).as("the browser lists the passkeys that it has").isFalse();
        assertThat(browser.setCookieLines.get(CHALLENGE)).contains("Secure").contains("HttpOnly")
                .contains("SameSite=Strict").contains("Path=/").contains("Max-Age=360");

        Browser.Response signedIn = answer(browser, asked, passkey);
        assertThat(signedIn.status()).as(signedIn.body()).isEqualTo(200);
        assertThat(browser.cookies).doesNotContainKey(CHALLENGE);
        String next = signedIn.json().get("continueUrl").asString();
        assertThat(next).startsWith(ISSUER + "/oauth2/authorize?").contains("client_id=platform-console");
        assertThat(browser.get(browser.get(next, "Accept", "text/html").location()).location())
                .isEqualTo(ISSUER + "/platform/tenants");

        JsonNode session = browser.get(ISSUER + "/bff/platform/session").json();
        assertThat(session.at("/identity/id").asString()).isEqualTo(String.valueOf(TestCapabilities.ADMIN_ID));
        assertThat(session.at("/authentication/acr").asString()).isEqualTo("brix:aal2-phr");
        assertThat(session.at("/authentication/amr").toString()).as("software keeps it on all devices")
                .isEqualTo("[\"swk\",\"user\"]");
        assertThat(identities.platformAudit).containsExactly("login " + passkey.credentialId
                + " count=0 backed-up=true " + browser.address);
    }

    @Test
    void aKeyThatNeverLeavesItsDeviceIsCalledSo() {
        TestPasskey securityKey = registered(0);
        securityKey.counter = 41;
        Browser browser = newBrowser();

        signIn(browser, securityKey);

        assertThat(browser.get(ISSUER + "/bff/platform/session").json().at("/authentication/amr").toString())
                .isEqualTo("[\"hwk\",\"user\"]");
        assertThat(identities.platformAudit).containsExactly("login " + securityKey.credentialId
                + " count=41 backed-up=false " + browser.address);
    }

    /**
     * A sensitive operation asks an administrator to use their passkey once more (root BRX-RS-SECURITY-015). They do it
     * in a small window, which ends at a page that says so, and the console has a session of now.
     */
    @Test
    void whoIsSignedInHereOnlyConfirmsWhoTheyAre() throws Exception {
        Browser browser = newBrowser();
        signIn(browser, passkey);
        JsonNode before = browser.get(ISSUER + "/bff/platform/session").json();
        Instant signedIn = Instant.parse(before.at("/authentication/authTime").asString());
        String id = browser.cookies.get(SESSION);
        // The tokens name whole seconds.
        while (Instant.now().isBefore(signedIn.plusSeconds(1))) {
            Thread.sleep(50);
        }

        assertThat(answer(browser, browser.get(LOGIN).json(), passkey).status()).isEqualTo(200);
        Browser.Response landed = browser.get(browser.get(browser.get(
                ISSUER + "/bff/platform/login?returnTo=/auth/platform/verified").location(), "Accept", "text/html")
                .location());

        assertThat(landed.location()).isEqualTo(ISSUER + "/auth/platform/verified");
        JsonNode after = browser.get(ISSUER + "/bff/platform/session").json();
        assertThat(after.get("identity")).isEqualTo(before.get("identity"));
        assertThat(after.get("csrfToken")).as("it is another session").isNotEqualTo(before.get("csrfToken"));
        assertThat(Instant.parse(after.at("/authentication/authTime").asString())).isAfter(signedIn);
        browser.cookies.put(SESSION, id);
        assertThat(browser.get(ISSUER + "/bff/platform/session").json().get("authenticated").asBoolean())
                .as("the one before is over").isFalse();
        assertThat(identities.platformAudit).containsExactly(
                "login " + passkey.credentialId + " count=0 backed-up=true " + browser.address,
                "confirmation " + passkey.credentialId + " count=0 backed-up=true " + browser.address);
    }

    /** Only a session that this browser has now, and of the same person, makes a confirmation of it. */
    @Test
    void whoIsNotSignedInHereSignsInHoweverTheyGotToThePage() {
        Browser signedOut = newBrowser();
        signIn(signedOut, passkey);
        String session = signedOut.cookies.get(SESSION);
        signOut(signedOut);
        signedOut.cookies.put(SESSION, session);
        Browser unknown = newBrowser();
        unknown.cookies.put(SESSION, "no-session-of-ours");
        Browser revoked = newBrowser();
        signIn(revoked, passkey);
        revocations.revoke(bffs.platform().sessions().find(revoked.cookies.get(SESSION)).orElseThrow().sid());
        TestPasskey anothers = new TestPasskey("localhost", ISSUER, TestPasskey.SYNCHRONIZED);
        identities.passkeys.put(anothers.credentialId, anothers.registeredFor(TestCapabilities.STAFF_ID));
        identities.administrators.add(TestCapabilities.STAFF_ID);
        Browser anotherPersons = newBrowser();
        signIn(anotherPersons, passkey);
        identities.platformAudit.clear();

        for (Browser browser : List.of(newBrowser(), signedOut, unknown, revoked)) {
            assertThat(answer(browser, browser.get(LOGIN).json(), passkey).status()).isEqualTo(200);
            assertThat(identities.platformAudit).last().asString().startsWith("login " + passkey.credentialId);
        }
        assertThat(answer(anotherPersons, anotherPersons.get(LOGIN).json(), anothers).status()).isEqualTo(200);
        assertThat(identities.platformAudit).last().asString().startsWith("login " + anothers.credentialId);

        // Reset by another administrator, they have a new passkey; the session of the old one is no session any more.
        Browser reset = newBrowser();
        signIn(reset, passkey);
        identities.loginStands = (identityId, authenticatedAt) -> false;
        assertThat(answer(reset, reset.get(LOGIN).json(), passkey).status()).isEqualTo(200);
        assertThat(identities.platformAudit).last().asString().startsWith("login " + passkey.credentialId);
    }

    /** Whoever opens the login page by itself gets to the console all the same. */
    @Test
    void aLoginThatNoConsoleAskedForGoesOnToTheConsole() {
        Browser browser = newBrowser();
        Browser.Response signedIn = answer(browser, browser.get(LOGIN).json(), passkey);

        assertThat(signedIn.json().get("continueUrl").asString()).isEqualTo(ISSUER + "/bff/platform/login");
        assertThat(browser.navigate(ISSUER + "/bff/platform/login").status()).isNotEqualTo(500);
        assertThat(browser.cookies).containsKey(SESSION);
    }

    /** Whatever is wrong, the caller is told the same; the audit knows what it was. */
    @Test
    void whatIsNotGoodIsRefusedAndAlwaysWithTheSameAnswer() {
        Map<String, Consumer<TestPasskey>> wrong = new LinkedHashMap<>();
        wrong.put("another site's page", key -> key.origin = "https://console.example.org");
        wrong.put("a passkey for another domain", key -> key.rpId = "example.org");
        wrong.put("nobody was verified", key -> key.flags &= ~TestPasskey.VERIFIED);
        wrong.put("nobody was there", key -> key.flags &= ~TestPasskey.PRESENT);
        wrong.put("another owner", key -> key.namedOwner = registered(0).userHandle);
        wrong.put("a passkey that was no synchronized one", key -> key.flags &= ~TestPasskey.SYNCHRONIZED);
        wrong.put("a registration", key -> key.type = "webauthn.create");
        List<String> answers = new ArrayList<>();
        wrong.forEach((what, change) -> {
            TestPasskey key = registered(TestPasskey.SYNCHRONIZED);
            change.accept(key);
            Browser browser = newBrowser();
            Browser.Response refused = answer(browser, browser.get(LOGIN).json(), key);
            assertThat(refused.status()).as(what).isEqualTo(401);
            answers.add(refused.body());
            assertThat(identities.platformAudit).as(what).endsWith("refused " + key.credentialId
                    + " SIGNATURE_INVALID " + browser.address);
            assertNotSignedIn(browser);
        });

        Browser forger = newBrowser();
        TestPasskey forged = new TestPasskey("localhost", ISSUER, TestPasskey.SYNCHRONIZED);
        answers.add(answer(forger, forger.get(LOGIN).json(), forged).body());
        assertThat(identities.platformAudit).endsWith("refused " + forged.credentialId + " PASSKEY_UNKNOWN "
                + forger.address);

        identities.administrators.clear();
        Browser former = newBrowser();
        answers.add(answer(former, former.get(LOGIN).json(), passkey).body());
        assertNotSignedIn(former);

        assertThat(answers).hasSize(9).containsOnly("{\"error\":\"login_refused\"}");
    }

    /** Whatever it was made of when it was registered, also what no page asks for today. */
    @ParameterizedTest
    @EnumSource(TestPasskey.Algorithm.class)
    void aPasskeySignsInWithItsOwnKeyOnly(TestPasskey.Algorithm algorithm) {
        TestPasskey own = registered(TestPasskey.SYNCHRONIZED, algorithm);
        TestPasskey other = new TestPasskey("localhost", ISSUER, TestPasskey.SYNCHRONIZED, algorithm);
        other.namedOwner = own.userHandle;
        Browser browser = newBrowser();
        JsonNode asked = browser.get(LOGIN).json();
        String forged = other.sign(asked.at("/publicKey/challenge").asString())
                .replace(other.credentialId, own.credentialId);

        assertThat(post(browser, asked, forged).status()).isEqualTo(401);
        assertThat(identities.platformAudit).endsWith("refused " + own.credentialId + " SIGNATURE_INVALID "
                + browser.address);
        signIn(browser, own);
    }

    /** A synchronized passkey counts nothing, so only the challenge tells a second answer from the first. */
    @Test
    void anAnswerWorksOnceAndOnlyInItsBrowser() {
        Browser browser = newBrowser();
        JsonNode asked = browser.get(LOGIN).json();
        String challenge = browser.cookies.get(CHALLENGE);
        String answer = passkey.sign(asked.at("/publicKey/challenge").asString());

        Browser thief = newBrowser();
        assertThat(post(thief, thief.get(LOGIN).json(), answer).status()).as("for another challenge").isEqualTo(401);

        assertThat(post(browser, asked, answer).status()).isEqualTo(200);
        assertThat(post(browser, asked, answer).status()).as("without the cookie").isEqualTo(401);
        browser.cookies.put(CHALLENGE, challenge);
        assertThat(post(browser, asked, answer).status()).as("with the cookie").isEqualTo(401);
        assertThat(identities.platformAudit).endsWith("refused " + passkey.credentialId + " CHALLENGE_SPENT "
                + browser.address);
    }

    @Test
    void anAnswerThatArrivesTwiceAtTheSameTimeSignsInOnce() throws Exception {
        Browser browser = newBrowser();
        JsonNode asked = browser.get(LOGIN).json();
        String answer = passkey.sign(asked.at("/publicKey/challenge").asString());
        Browser again = newBrowser();
        again.cookies.putAll(browser.cookies);
        CyclicBarrier together = new CyclicBarrier(2);
        ExecutorService two = Executors.newFixedThreadPool(2);
        try {
            List<Callable<Integer>> both = List.of(browser, again).stream().<Callable<Integer>>map(from -> () -> {
                together.await();
                return post(from, asked, answer).status();
            }).toList();
            List<Integer> statuses = new ArrayList<>();
            for (Future<Integer> status : two.invokeAll(both)) {
                statuses.add(status.get());
            }
            assertThat(statuses).containsExactlyInAnyOrder(200, 401);
        } finally {
            two.shutdownNow();
        }
    }

    @Test
    void aChallengeRunsOutAndIsSpentByAWrongAnswerToo() {
        Browser late = newBrowser();
        JsonNode asked = late.get(LOGIN).json();
        String key = "idp:platform-login:challenge:"
                + Secrets.sha256(asked.at("/publicKey/challenge").asString());
        TestCapabilities.InMemoryStateStore.Entry kept = store.entries.get(key);
        assertThat(kept.expiresAt()).isBetween(Instant.now().plus(Duration.ofMinutes(5)),
                Instant.now().plus(Duration.ofMinutes(6)));
        store.entries.put(key, new TestCapabilities.InMemoryStateStore.Entry(kept.json(), Instant.now()));
        assertThat(answer(late, asked, passkey).status()).isEqualTo(401);

        Browser wrong = newBrowser();
        JsonNode first = wrong.get(LOGIN).json();
        String challenge = wrong.cookies.get(CHALLENGE);
        passkey.flags &= ~TestPasskey.VERIFIED;
        assertThat(answer(wrong, first, passkey).status()).isEqualTo(401);
        passkey.flags |= TestPasskey.VERIFIED;
        wrong.cookies.put(CHALLENGE, challenge);
        assertThat(answer(wrong, first, passkey).status()).isEqualTo(401);
        assertThat(answer(wrong, wrong.get(LOGIN).json(), passkey).status()).as("with a new one").isEqualTo(200);
    }

    /** Nobody signs in while the audit does not take it or the store does not answer, and that is no refusal. */
    @Test
    void whatCannotBeRecordedDoesNotHappen() {
        Browser browser = newBrowser();
        identities.platformAuditFails = true;
        Browser.Response unrecorded = answer(browser, browser.get(LOGIN).json(), passkey);
        assertThat(unrecorded.status()).isEqualTo(503);
        assertThat(unrecorded.header("Retry-After")).isEqualTo("5");
        assertThat(unrecorded.body()).isEqualTo("{\"error\":\"temporarily_unavailable\"}");
        assertNotSignedIn(browser);
        TestPasskey unknown = new TestPasskey("localhost", ISSUER, 0);
        assertThat(answer(browser, browser.get(LOGIN).json(), unknown).status()).isEqualTo(503);
        identities.platformAuditFails = false;

        identities.unavailable = true;
        assertThat(answer(browser, browser.get(LOGIN).json(), passkey).status()).isEqualTo(503);
        identities.unavailable = false;

        JsonNode asked = browser.get(LOGIN).json();
        store.failing = key -> key.contains("platform-login");
        assertThat(answer(browser, asked, passkey).status()).isEqualTo(503);
        assertThat(browser.get(LOGIN).status()).isEqualTo(503);
        store.failing = key -> false;

        signIn(browser, passkey);
        JsonNode again = browser.get(LOGIN).json();
        store.unreadable = key -> key.contains("bff:platform:session:");
        assertThat(answer(browser, again, passkey).status()).as("nobody knows whether they are signed in")
                .isEqualTo(503);
        store.unreadable = key -> false;

        assertThat(answer(browser, browser.get(LOGIN).json(), passkey).status()).isEqualTo(200);
    }

    @Test
    void onlyTheLoginPagesOwnAnswersAreRead() {
        Browser browser = newBrowser();
        JsonNode asked = browser.get(LOGIN).json();
        String answer = passkey.sign(asked.at("/publicKey/challenge").asString());

        assertThat(browser.post(LOGIN, answer).status()).as("without the CSRF token").isEqualTo(403);
        for (String nothing : List.of("{}", "null", "{\"id\":\"AAAA\"}", "{\"id\":\"AAAA\",\"response\":{}}",
                answer.replace("\"id\":\"", "\"id\":\"*"), answer.replace(passkey.credentialId, ""))) {
            Browser.Response malformed = post(browser, asked, nothing);
            assertThat(malformed.status()).as(nothing).isEqualTo(400);
        }
        assertThat(identities.platformAudit).as("none of this was a login").isEmpty();
        assertThat(post(browser, asked, answer).status()).as("and it cost no challenge").isEqualTo(200);
    }

    /** Refusals are counted for a source, right answers are not, and nobody is locked out by somebody else's. */
    @Test
    void aSourceThatIsRefusedTooOftenWaits(CapturedOutput output) {
        Browser stranger = newBrowser();
        for (int i = 0; i < 3; i++) {
            assertThat(answer(stranger, stranger.get(LOGIN).json(), passkey).status()).isEqualTo(200);
        }
        TestPasskey unknown = new TestPasskey("localhost", ISSUER, 0);
        for (int i = 0; i < REFUSALS; i++) {
            assertThat(answer(stranger, stranger.get(LOGIN).json(), unknown).status()).isEqualTo(401);
        }
        Browser.Response tooMany = answer(stranger, stranger.get(LOGIN).json(), passkey);
        assertThat(tooMany.status()).isEqualTo(429);
        assertThat(tooMany.body()).isEqualTo("{\"error\":\"too_many_attempts\"}");
        assertThat(output.getAll().split("event=identity.platform_login.refusals_exhausted source=" + stranger.address,
                -1)).as("whoever asks why finds it").hasSize(2);

        Browser administrator = newBrowser();
        assertThat(answer(administrator, administrator.get(LOGIN).json(), passkey).status()).isEqualTo(200);
    }

    @Test
    void theLoginEndsWithItsPasskey() {
        Browser browser = newBrowser();
        signIn(browser, passkey);
        identities.passkeys.remove(passkey.credentialId);
        renewAtNextUse(browser);

        assertThat(browser.get(ISSUER + "/bff/platform/session").json().get("authenticated").asBoolean()).isFalse();
    }

    @Test
    void theAuditKnowsWhoSignedOut() {
        Browser browser = newBrowser();
        signIn(browser, passkey);
        assertThat(signOut(browser).status()).isEqualTo(200);
        assertThat(identities.platformAudit).endsWith("session-end " + TestCapabilities.ADMIN_ID + " SIGNED_OUT "
                + browser.address);

        signIn(browser, passkey);
        String session = browser.cookies.get(SESSION);
        identities.platformAuditFails = true;
        assertThat(signOut(browser).status()).as("not in the audit").isEqualTo(503);
        browser.cookies.put(SESSION, session);
        assertThat(browser.get(ISSUER + "/bff/platform/session").json().get("authenticated").asBoolean())
                .as("over all the same").isFalse();
    }

    /** A browser offers passkeys only for the page's own host name or a domain above it. */
    @ParameterizedTest
    @CsvSource({"https://console.example.com,, console.example.com",
            "https://Console.Example.com:8443, ' ', console.example.com",
            "https://console.example.com, Example.com, example.com",
            "https://console.example.com, console.example.com, console.example.com"})
    void thePasskeysAreForTheIssuersNameOrTheDomainThatTheHostNames(String issuer, String setting, String rpId) {
        IdentityProviderProperties.PlatformConsole console = new IdentityProviderProperties.PlatformConsole();
        console.setRpId(setting);
        assertThat(console.requireRpId(issuer)).isEqualTo(rpId);
    }

    @ParameterizedTest
    @ValueSource(strings = {"example.com", "ocalhost", "app.localhost", "http://localhost"})
    void aHostWhosePasskeysNoBrowserWouldOfferDoesNotStart(String rpId) {
        host("brix.identity-provider.issuer=" + ISSUER, "brix.identity-provider.platform-console.rp-id=" + rpId)
                .run(host -> assertThat(host).getFailure().rootCause()
                        .hasMessageContaining("brix.identity-provider.platform-console.rp-id")
                        .hasMessageContaining("localhost"));
    }

    @ParameterizedTest
    @CsvSource({"https://192.0.2.7, true", "'https://[2001:db8::7]:8443', true", "https://10.example.com, false",
            "http://console.example.com, true", "http://localhost:8080, false", "http://console.localhost, false"})
    void theLogSaysThatAnAddressHasNoPasskeys(String issuer, boolean none, CapturedOutput output) {
        host("brix.identity-provider.issuer=" + issuer).run(host -> assertThat(host).hasNotFailed());
        assertThat(output.getAll().contains("no browser uses a passkey at " + issuer)).isEqualTo(none);
    }

    private static WebApplicationContextRunner host(String... settings) {
        return new WebApplicationContextRunner().withUserConfiguration(TestApplication.class)
                .withPropertyValues("brix.identity-provider.enabled=true").withPropertyValues(settings);
    }

    @Test
    void theLoginPagesAreThePlatformsOwn() {
        for (String page : List.of("/auth/platform/login", "/auth/platform/error", "/auth/platform/verify",
                "/auth/platform/verified")) {
            Browser.Response response = newBrowser().get(ISSUER + page, "Accept", "text/html");
            assertThat(response.status()).as(page).isIn(200, 503);
            assertThat(response.header("content-type")).as(page).startsWith("text/");
        }
    }

    private TestPasskey registered(int kind) {
        return registered(kind, TestPasskey.Algorithm.ES256);
    }

    private TestPasskey registered(int kind, TestPasskey.Algorithm algorithm) {
        TestPasskey made = new TestPasskey("localhost", ISSUER, kind, algorithm);
        identities.passkeys.put(made.credentialId, made.registeredFor(TestCapabilities.ADMIN_ID));
        return made;
    }

    private static Browser newBrowser() {
        return new Browser("198.51.100." + ADDRESSES.incrementAndGet());
    }

    /** From the console to its session. */
    private static void signIn(Browser browser, TestPasskey key) {
        browser.get(browser.get(ISSUER + "/bff/platform/login").location(), "Accept", "text/html");
        Browser.Response signedIn = answer(browser, browser.get(LOGIN).json(), key);
        assertThat(signedIn.status()).as(signedIn.body()).isEqualTo(200);
        browser.get(browser.get(signedIn.json().get("continueUrl").asString(), "Accept", "text/html").location());
        assertThat(browser.cookies).containsKey(SESSION);
    }

    /** The page's request with what the passkey signs for the challenge that the page was given. */
    private static Browser.Response answer(Browser browser, JsonNode asked, TestPasskey key) {
        return post(browser, asked, key.sign(asked.at("/publicKey/challenge").asString()));
    }

    private static Browser.Response post(Browser browser, JsonNode asked, String body) {
        return browser.post(LOGIN, body, "X-CSRF-TOKEN", asked.get("csrfToken").asString());
    }

    private static void assertNotSignedIn(Browser browser) {
        String authorize = browser.get(ISSUER + "/bff/platform/login").location();
        assertThat(browser.get(authorize, "Accept", "text/html").location()).isEqualTo(ISSUER + "/auth/platform/login");
    }

    private static Browser.Response signOut(Browser browser) {
        String csrf = browser.get(ISSUER + "/bff/platform/session").json().get("csrfToken").asString();
        return browser.post(ISSUER + "/bff/platform/logout", "{}", "X-Brix-CSRF", csrf);
    }

    /** The session's access token has run out. */
    private void renewAtNextUse(Browser browser) {
        String id = browser.cookies.get(SESSION);
        bffs.platform().sessions().save(id, IdentityProviderFlowTest.withAccessTokenUntil(
                bffs.platform().sessions().find(id).orElseThrow(), 0L));
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    @Import(TestCapabilities.class)
    static class TestApplication {
    }
}
