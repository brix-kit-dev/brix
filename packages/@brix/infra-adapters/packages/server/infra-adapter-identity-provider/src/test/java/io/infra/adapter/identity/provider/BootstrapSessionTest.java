package io.infra.adapter.identity.provider;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import io.infra.adapter.identity.provider.bff.BootstrapBffController;
import io.infra.adapter.identity.provider.bff.BootstrapSessionStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The session in which the first platform administrator is created (identity-auth {@code BRX-IA-ONBOARD-004},
 * super-admin {@code BRX-SA-BOOT-004}): the browser never sees its token, and it opens nothing else.
 */
@SpringBootTest(classes = PlatformConsoleSessionTest.TestApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.DEFINED_PORT)
@ExtendWith(OutputCaptureExtension.class)
class BootstrapSessionTest {

    private static final int PORT = IdentityProviderFlowTest.freePort();
    private static final String ISSUER = "http://localhost:" + PORT;
    private static final String OPEN = ISSUER + "/bff/bootstrap/session";
    private static final String CREATE = ISSUER + "/api/platform/bootstrap/create-first-admin";
    private static final String COOKIE = "__Host-brix-bootstrap-session";
    private static final String CSRF = "X-Brix-CSRF";
    private static final int WRONG_CODES = 20;
    private static final AtomicInteger ADDRESSES = new AtomicInteger();

    @DynamicPropertySource
    static void provider(DynamicPropertyRegistry registry) {
        registry.add("server.port", () -> PORT);
        registry.add("brix.identity-provider.enabled", () -> "true");
        registry.add("brix.identity-provider.issuer", () -> ISSUER);
        // The browsers come through a proxy on this machine.
        registry.add("server.forward-headers-strategy", () -> "native");
    }

    @Autowired
    TestCapabilities.FakeBootstrap bootstrap;

    @Autowired
    TestCapabilities.InMemoryStateStore store;

    @Autowired
    BootstrapSessionStore sessions;

    @BeforeEach
    @AfterEach
    void nothingIsRefusedAndNothingIsKept() {
        bootstrap.clear();
        store.down = false;
        store.entries.keySet().removeIf(key -> key.contains("bff:bootstrap:"));
    }

    @Test
    void theBrowserGetsACookieAndNeverTheToken(CapturedOutput output) {
        Browser browser = newBrowser();
        Browser.Response opened = open(browser, TestCapabilities.FakeBootstrap.SETUP_CODE);
        assertThat(opened.status()).isEqualTo(200);
        assertThat(opened.header("Cache-Control")).contains("no-store");
        assertThat(opened.json().propertyNames()).containsExactlyInAnyOrder("csrfToken", "expiresIn");
        assertThat(opened.json().get("expiresIn").asLong()).isEqualTo(300);
        assertThat(bootstrap.clientIp).isEqualTo(browser.address);
        assertThat(browser.setCookieLines).containsOnlyKeys(COOKIE);
        assertThat(browser.setCookieLines.get(COOKIE)).contains("Path=/;").contains("Max-Age=300;").contains("Secure")
                .contains("HttpOnly").contains("SameSite=Strict").doesNotContain("Domain");

        assertThat(IdentityProviderFlowTest.apiClaims(create(browser, opened)))
                .isEqualTo(Map.of("bootstrap", bootstrap.asked.get()));
        assertThat(browser.received).noneMatch(answer -> answer.contains(bootstrap.token));
        assertThat(store.entries.keySet()).noneMatch(key -> key.contains(browser.cookies.get(COOKIE)));
        var kept = store.entries.entrySet().stream().filter(entry -> entry.getKey().contains("bff:bootstrap:")).toList();
        assertThat(kept).hasSize(1);
        assertThat(kept.get(0).getValue().json()).doesNotContain(bootstrap.token);
        assertThat(kept.get(0).getValue().expiresAt()).isBetween(Instant.now().plusSeconds(290),
                Instant.now().plusSeconds(300));
        assertThat(output).doesNotContain(bootstrap.token).doesNotContain(TestCapabilities.FakeBootstrap.SETUP_CODE)
                .doesNotContain(opened.json().get("csrfToken").asString());
    }

    @Test
    void onlyTheCreationOfTheFirstAdministratorHasTheSession() {
        Browser browser = newBrowser();
        Browser.Response opened = open(browser, TestCapabilities.FakeBootstrap.SETUP_CODE);
        String csrf = opened.json().get("csrfToken").asString();
        for (String path : List.of("/api/platform/probe", "/api/test/whoami", "/api/platform/bootstrap/status",
                "/api/platform/bootstrap/create-first-admin/more", "/api/platform/bootstrap/create-first-administrator")) {
            assertThat(IdentityProviderFlowTest.apiClaims(browser.get(ISSUER + path, CSRF, csrf))).as(path).isEmpty();
        }
        for (String session : List.of("/bff/session", "/bff/platform/session")) {
            assertThat(browser.get(ISSUER + session).json().get("authenticated").asBoolean()).as(session).isFalse();
        }
        // However it is spelled, as the Dispatcher reads it.
        assertThat(IdentityProviderFlowTest.apiClaims(browser.post(
                ISSUER + "/api//platform/bootstrap/create-first-%61dmin", "{}", CSRF, csrf))).isNotEmpty();

        assertThat(browser.post(CREATE, "{}").status()).as("without the CSRF token").isEqualTo(403);
        Browser.Response wrong = browser.post(CREATE, "{}", CSRF, "a guess");
        assertThat(wrong.status()).as("with another CSRF token").isEqualTo(403);
        assertThat(wrong.json().get("errorCode").asString()).isEqualTo("BFF_CSRF_REJECTED");
        assertThat(IdentityProviderFlowTest.apiClaims(newBrowser().post(CREATE, "{}", CSRF, csrf)))
                .as("from another browser").isEmpty();
    }

    /** Whoever asks once more, because the answer did not arrive, still has the session; the Owner judges that. */
    @Test
    void theSessionIsThereUntilItsTokenEnds() throws InterruptedException {
        bootstrap.lastsSeconds = 2;
        Browser browser = newBrowser();
        Browser.Response opened = open(browser, TestCapabilities.FakeBootstrap.SETUP_CODE);
        Instant end = Instant.now().plusSeconds(2);
        assertThat(IdentityProviderFlowTest.apiClaims(create(browser, opened))).isNotEmpty();
        assertThat(IdentityProviderFlowTest.apiClaims(create(browser, opened))).isNotEmpty();
        Thread.sleep(Math.max(0, Duration.between(Instant.now(), end).toMillis()) + 100);
        assertThat(IdentityProviderFlowTest.apiClaims(create(browser, opened))).as("the Dispatcher answers 401").isEmpty();
    }

    @ParameterizedTest
    @CsvSource({"WRONG_CODE,400", "OVER,409", "NO_ISSUER,503"})
    void theOwnersRefusalIsAnsweredWithItsCode(TestCapabilities.FakeBootstrap.Refusal refusal, int status,
                                               CapturedOutput output) {
        bootstrap.refusal = refusal;
        Browser browser = newBrowser();
        Browser.Response refused = open(browser, TestCapabilities.FakeBootstrap.SETUP_CODE);
        assertThat(refused.status()).isEqualTo(status);
        assertThat(refused.body()).isEqualTo("{\"error\":\"" + refusal.wireCode() + "\"}");
        assertThat(browser.cookies).isEmpty();
        assertThat(output).contains(status == 503 ? "a session of the bootstrap could not be opened"
                : "event=identity.bff.bootstrap_refused error=" + refusal.wireCode() + " source=" + browser.address);
    }

    @Test
    void whatIsNoRefusalIsAnOutage() {
        Browser browser = newBrowser();
        bootstrap.refusal = TestCapabilities.FakeBootstrap.Refusal.LATE;
        assertOutage(open(browser, TestCapabilities.FakeBootstrap.SETUP_CODE));
        bootstrap.refusal = null;
        store.down = true;
        assertOutage(open(browser, TestCapabilities.FakeBootstrap.SETUP_CODE));
        assertThat(browser.cookies).isEmpty();

        store.down = false;
        Browser.Response opened = open(browser, TestCapabilities.FakeBootstrap.SETUP_CODE);
        store.down = true;
        Browser.Response later = create(browser, opened);
        assertThat(later.status()).isEqualTo(503);
        assertThat(later.json().get("errorCode").asString()).isEqualTo("BFF_SESSION_UNAVAILABLE");
    }

    private static void assertOutage(Browser.Response answer) {
        assertThat(answer.status()).isEqualTo(503);
        assertThat(answer.header("Retry-After")).isNotNull();
        assertThat(answer.body()).isEqualTo("{\"error\":\"temporarily_unavailable\"}");
    }

    @Test
    void aSourcePresentsOnlySoManyWrongCodes(CapturedOutput output) {
        Browser browser = newBrowser();
        for (int right = 0; right <= WRONG_CODES; right++) {
            assertThat(open(browser, TestCapabilities.FakeBootstrap.SETUP_CODE).status()).isEqualTo(200);
        }
        for (int wrong = 1; wrong <= WRONG_CODES; wrong++) {
            assertThat(open(browser, "a guess").status()).as("guess " + wrong).isEqualTo(400);
        }
        int asked = bootstrap.asked.get();
        for (String code : List.of("a guess", TestCapabilities.FakeBootstrap.SETUP_CODE)) {
            Browser.Response refused = open(browser, code);
            assertThat(refused.status()).isEqualTo(429);
            assertThat(refused.body()).isEqualTo("{\"error\":\"too_many_attempts\"}");
        }
        assertThat(bootstrap.asked).as("nobody asked the Owner").hasValue(asked);
        assertThat(output).containsOnlyOnce("event=identity.bff.bootstrap_attempts_exhausted source=" + browser.address);
        assertThat(open(newBrowser(), TestCapabilities.FakeBootstrap.SETUP_CODE).status()).isEqualTo(200);
    }

    @Test
    void codesThatArriveTogetherGetNoMoreTries() throws Exception {
        int together = WRONG_CODES + 5;
        CountDownLatch all = new CountDownLatch(together);
        // Those that are judged wait for each other, for two seconds at most when fewer are.
        bootstrap.beforeAnswer = () -> {
            all.countDown();
            try {
                all.await(2, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        };
        Browser browser = newBrowser();
        Callable<Integer> attempt = () -> open(browser, "a guess").status();
        ExecutorService threads = Executors.newFixedThreadPool(together);
        try {
            List<Integer> answers = new ArrayList<>();
            for (Future<Integer> answer : threads.invokeAll(Collections.nCopies(together, attempt), 20,
                    TimeUnit.SECONDS)) {
                answers.add(answer.get());
            }
            assertThat(Collections.frequency(answers, 400)).isEqualTo(WRONG_CODES);
            assertThat(Collections.frequency(answers, 429)).isEqualTo(together - WRONG_CODES);
        } finally {
            threads.shutdownNow();
        }
        assertThat(bootstrap.asked).hasValue(WRONG_CODES);
    }

    /** The issuer is an address that a person wrote; the browser writes it its own way. */
    @ParameterizedTest
    @CsvSource({"https://console.example.com,https://console.example.com",
        "https://Console.Example.com/,https://console.example.com",
        "https://console.example.com:443,https://console.example.com",
        "http://localhost:80,http://localhost", "http://localhost:3001,http://localhost:3001",
        "https://console.example.com:80,https://console.example.com:80"})
    void theOriginIsWrittenAsBrowsersWriteIt(String issuer, String origin) {
        IdentityProviderProperties properties = new IdentityProviderProperties();
        properties.setIssuer(issuer);
        assertThat(properties.requireBrowserOrigin()).isEqualTo(origin);

        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Origin", origin);
        assertThat(new IdentityProviderAutoConfiguration().identityProviderBootstrapBff(bootstrap, sessions, properties)
                .open(new BootstrapBffController.SetupCode(TestCapabilities.FakeBootstrap.SETUP_CODE), request,
                        new MockHttpServletResponse()).getStatusCode().value()).isEqualTo(200);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "null", "https://elsewhere.example", "http://localhost:1", "http://localhost"})
    void onlyThisOriginsPagesOpenOne(String origin, CapturedOutput output) {
        Browser browser = newBrowser();
        String[] headers = origin.isEmpty() ? new String[0] : new String[] {"Origin", origin};
        Browser.Response refused = browser.post(OPEN, body(TestCapabilities.FakeBootstrap.SETUP_CODE), headers);
        assertThat(refused.status()).isEqualTo(403);
        assertThat(refused.body()).isEqualTo("{\"error\":\"origin_not_allowed\"}");
        assertThat(output).contains("event=identity.bff.bootstrap_refused error=origin_not_allowed expected=" + ISSUER
                + " source=" + browser.address);
        assertThat(browser.cookies).isEmpty();
        assertThat(bootstrap.asked).hasValue(0);
    }

    /**
     * A form of another site's can send these types without asking this origin first. They are not for this endpoint:
     * the Dispatcher gets them, which has nothing at this path.
     */
    @ParameterizedTest
    @ValueSource(strings = {"text/plain", "application/x-www-form-urlencoded", "multipart/form-data; boundary=x"})
    void onlyJsonOpensOne(String type) throws Exception {
        HttpResponse<String> answer = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(OPEN))
                .header("Origin", ISSUER).header("Content-Type", type)
                .POST(HttpRequest.BodyPublishers.ofString(body(TestCapabilities.FakeBootstrap.SETUP_CODE))).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(answer.body()).as("what stands in for the Dispatcher says of a caller without a token").isEqualTo("{}");
        assertThat(answer.headers().allValues("set-cookie")).isEmpty();
        assertThat(bootstrap.asked).hasValue(0);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"{}|400", "{\"setupCode\":null}|400", "{\"setupCode\":\"  \"}|400",
        "{\"setupCode\":|400", "null|400"})
    void aRequestWithoutACodeOpensNone(String body, int status) {
        Browser browser = newBrowser();
        assertThat(browser.post(OPEN, body, "Origin", ISSUER).status()).isEqualTo(status);
        assertThat(browser.cookies).isEmpty();
    }

    @Test
    void anotherSessionTakesThePlaceOfTheOneBefore() {
        Browser browser = newBrowser();
        Browser.Response first = open(browser, TestCapabilities.FakeBootstrap.SETUP_CODE);
        Browser.Response second = open(browser, TestCapabilities.FakeBootstrap.SETUP_CODE);
        assertThat(create(browser, first).status()).isEqualTo(403);
        assertThat(IdentityProviderFlowTest.apiClaims(create(browser, second))).isEqualTo(Map.of("bootstrap", 2));
    }

    private static Browser newBrowser() {
        return new Browser("203.0.113." + ADDRESSES.incrementAndGet());
    }

    private static Browser.Response open(Browser browser, String setupCode) {
        return browser.post(OPEN, body(setupCode), "Origin", ISSUER);
    }

    private static String body(String setupCode) {
        return "{\"setupCode\":\"" + setupCode + "\"}";
    }

    private static Browser.Response create(Browser browser, Browser.Response opened) {
        return browser.post(CREATE, "{}", CSRF, opened.json().get("csrfToken").asString());
    }
}
