package io.infra.adapter.identity.provider;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import io.infra.adapter.identity.provider.authorization.HostedLoginAuthentication;

/**
 * The host runs, and what it needs does not answer. Nobody may take that for "not signed in": a console would send
 * its user to the login, which cannot work either.
 */
@SpringBootTest(classes = PlatformConsoleSessionTest.TestApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.DEFINED_PORT)
@ExtendWith(OutputCaptureExtension.class)
class OutagesTest {

    private static final int PORT = IdentityProviderFlowTest.freePort();
    private static final String ISSUER = "http://localhost:" + PORT;
    private static final AtomicInteger ADDRESSES = new AtomicInteger();
    /** The doubles take any code 1xxxxx for right, once. */
    private static final AtomicInteger CODES = new AtomicInteger(170_000);

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("server.port", () -> PORT);
        registry.add("brix.identity-provider.enabled", () -> "true");
        registry.add("brix.identity-provider.issuer", () -> ISSUER);
        registry.add("server.forward-headers-strategy", () -> "native");
    }

    @Autowired
    TestCapabilities.InMemoryStateStore store;

    @Autowired
    TestCapabilities.FakeTenants tenants;

    @Autowired
    TestCapabilities.FakeIdentities identities;

    @Autowired
    PlatformConsoleClientTest.PasskeyStandIn passkey;

    @BeforeEach
    @AfterEach
    void everythingAnswers() {
        store.down = false;
        tenants.unavailable = false;
        identities.administrators.clear();
        identities.administrators.add(TestCapabilities.ADMIN_ID);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/bff/session", "/bff/platform/session", "/api/test/whoami", "/api/platform/probe"})
    void aSessionThatCannotBeLookedUpIsNotOver(String path) {
        Browser browser = signedInAtBothConsoles();
        List<String> cookies = List.copyOf(browser.cookies.values());

        store.down = true;
        Browser.Response later = browser.get(ISSUER + path);
        assertThat(later.status()).isEqualTo(503);
        assertThat(later.header("Retry-After")).isNotNull();
        assertThat(later.header("Content-Type")).startsWith("application/json");
        assertThat(later.body()).contains(path.startsWith("/bff") ? "\"error\":\"temporarily_unavailable\""
                : "\"errorCode\":\"BFF_SESSION_UNAVAILABLE\"").doesNotContain("The store");
        assertThat(browser.cookies.values()).containsExactlyElementsOf(cookies);

        store.down = false;
        assertThat(browser.get(ISSUER + path).body()).contains(
                path.contains("platform") ? String.valueOf(TestCapabilities.ADMIN_ID)
                        : String.valueOf(TestCapabilities.STAFF_ID));
    }

    @Test
    void whoHasNoSessionNeedsNoStoreToHearSo() {
        store.down = true;
        assertThat(newBrowser().get(ISSUER + "/bff/session").body()).contains("\"authenticated\":false");
        assertThat(newBrowser().get(ISSUER + "/api/test/whoami").status()).isEqualTo(200);
    }

    @Test
    void aStaffSessionWhoseTenantsCannotBeReadIsNotOver(CapturedOutput output) {
        Browser browser = signedInAtBothConsoles();
        tenants.unavailable = true;
        assertThat(browser.get(ISSUER + "/bff/session").status()).isEqualTo(503);
        assertThat(output).contains("event=identity.request_failed method=GET path=/bff/session")
                .contains("The tenants do not answer for now");

        String way = browser.get(ISSUER + "/bff/login").location();
        assertThat(browser.get(way, "Accept", "text/html").location())
                .isEqualTo(ISSUER + "/auth/error?reason=temporarily_unavailable");

        tenants.unavailable = false;
        assertThat(browser.get(ISSUER + "/bff/session").json().get("authenticated").asBoolean()).isTrue();
        assertThat(browser.get(browser.get(ISSUER + "/bff/login").location(), "Accept", "text/html").location())
                .as("the login is the one that it was").startsWith(ISSUER + "/bff/callback?code=");
    }

    /** The code is used up, the step is not: the next code finishes the login. */
    @Test
    void aStaffLoginWhoseTenantsCannotBeReadGoesOnLater() {
        Browser browser = newBrowser();
        browser.get(browser.get(ISSUER + "/bff/login").location(), "Accept", "text/html");
        String csrf = password(browser);
        tenants.unavailable = true;
        Browser.Response later = code(browser, csrf);
        assertThat(later.status()).isEqualTo(503);
        assertThat(later.body()).isEqualTo("{\"error\":\"temporarily_unavailable\"}");

        tenants.unavailable = false;
        assertThat(browser.get(ISSUER + "/auth/api/state").json().get("step").asString()).isEqualTo("totp");
        assertThat(code(browser, csrf).json().get("continueUrl").asString()).isNotBlank();
    }

    /** The page that says so needs nothing that might not answer: a browser would be sent there again and again. */
    @ParameterizedTest
    @CsvSource({
            "/bff/login, /auth/error",
            "/bff/callback?code=c&state=s, /auth/error",
            "/oauth2/authorize?client_id=tenant-console, /auth/error",
            "/bff/platform/login, /auth/platform/error",
            "/bff/platform/callback?code=c&state=s, /auth/platform/error"})
    void aBrowserOnItsWayToAConsoleIsToldSoOnAPage(String way, String page) {
        Browser browser = signedInAtBothConsoles();
        store.down = true;
        Browser.Response answer = browser.get(ISSUER + way, "Accept", "text/html,application/xhtml+xml,*/*;q=0.8");
        assertThat(answer.status()).isEqualTo(302);
        assertThat(answer.location()).isEqualTo(ISSUER + page + "?reason=temporarily_unavailable");
        assertThat(browser.get(answer.location(), "Accept", "text/html").status()).isEqualTo(200);
    }

    /** Nobody can say whether the login of this browser still counts, and the pages do not ask. */
    @ParameterizedTest
    @ValueSource(strings = {"/auth", "/auth/login", "/auth/platform/login", "/auth/platform/signed-out"})
    void thePagesNeedNoStore(String page) {
        Browser browser = signedInAtBothConsoles();
        store.down = true;
        assertThat(browser.get(ISSUER + page, "Accept", "text/html").status()).isEqualTo(200);
    }

    /** Nobody looks up the login of a browser that has none, so there it is the controller that fails first. */
    @ParameterizedTest
    @CsvSource({"/bff/login, /auth/error", "/bff/platform/login, /auth/platform/error"})
    void aBrowserThatHasNoLoginYetIsToldSoToo(String way, String page, CapturedOutput output) {
        store.down = true;
        Browser.Response answer = newBrowser().get(ISSUER + way, "Accept", "text/html,application/xhtml+xml,*/*;q=0.8");
        assertThat(answer.status()).isEqualTo(302);
        assertThat(answer.location()).isEqualTo(ISSUER + page + "?reason=temporarily_unavailable");
        assertThat(output).contains("event=identity.request_failed method=GET path=" + way);
    }

    @Test
    void anAdministratorWhoseLoginCannotGoOnIsToldSoOnTheirOwnPage() {
        Browser browser = newBrowser();
        String authorize = browser.get(ISSUER + "/bff/platform/login").location();
        usePasskey(browser);
        store.down = true;
        assertThat(browser.get(authorize, "Accept", "text/html").location())
                .isEqualTo(ISSUER + "/auth/platform/error?reason=temporarily_unavailable");
    }

    /** What the caller did wrong stays the caller's. */
    @Test
    void aRequestThatIsWrongIsNotAnOutage() {
        Browser browser = newBrowser();
        String csrf = browser.get(ISSUER + "/auth/api/state").json().get("csrfToken").asString();
        assertThat(browser.post(ISSUER + "/auth/api/identify", "{", "X-CSRF-TOKEN", csrf).status()).isEqualTo(400);
        assertThat(browser.post(ISSUER + "/auth/api/identify", "{}").status()).isEqualTo(403);
        assertThat(browser.get(ISSUER + "/bff//session").status()).isEqualTo(400);
    }

    /** Read by a filter in the one case and by a controller in the other; anybody can send such a request. */
    @ParameterizedTest
    @ValueSource(strings = {"/oauth2/authorize?client_id=%ZZ", "/bff/login?returnTo=%ZZ"})
    void parametersThatCannotBeReadAreNotAnOutage(String target, CapturedOutput output) throws IOException {
        assertThat(statusLine("GET " + target + " HTTP/1.1\r\nAccept: text/html", "")).startsWith("HTTP/1.1 400");
        assertThat(output).doesNotContain("event=identity.request_failed");
    }

    /** One that is broken, one that is too long, and one that breaks off, which leaves nobody to answer. */
    @ParameterizedTest
    @CsvSource({"client_id=%ZZ, 13, HTTP/1.1 400", "client_id=a, 3000000, HTTP/1.1 413", "client_id=a, 100, null"})
    void aFormThatCannotBeReadIsNotAnOutage(String form, int length, String answer, CapturedOutput output)
            throws IOException {
        assertThat(String.valueOf(statusLine("POST /oauth2/token HTTP/1.1\r\n"
                + "Content-Type: application/x-www-form-urlencoded\r\nContent-Length: " + length, form)))
                .startsWith(answer);
        assertThat(output).doesNotContain("event=identity.request_failed");
    }

    private static String statusLine(String head, String body) throws IOException {
        try (Socket socket = new Socket("localhost", PORT)) {
            socket.setSoTimeout(10_000);
            socket.getOutputStream().write((head + "\r\nHost: localhost:" + PORT + "\r\nConnection: close\r\n\r\n"
                    + body).getBytes(StandardCharsets.US_ASCII));
            socket.shutdownOutput();
            return new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII))
                    .readLine();
        }
    }

    private Browser signedInAtBothConsoles() {
        Browser browser = newBrowser();
        String staff = browser.get(ISSUER + "/bff/login").location();
        browser.get(staff, "Accept", "text/html");
        String next = code(browser, password(browser)).json().get("continueUrl").asString();
        browser.get(browser.get(next, "Accept", "text/html").location());
        String authorize = browser.get(ISSUER + "/bff/platform/login").location();
        usePasskey(browser);
        browser.get(browser.get(authorize, "Accept", "text/html").location());
        assertThat(browser.cookies).containsKeys("__Host-brix-session", "__Host-brix-platform-session");
        return browser;
    }

    private static String password(Browser browser) {
        String csrf = browser.get(ISSUER + "/auth/api/state").json().get("csrfToken").asString();
        browser.post(ISSUER + "/auth/api/identify", "{\"identifier\":\"" + TestCapabilities.STAFF_EMAIL + "\"}",
                "X-CSRF-TOKEN", csrf);
        browser.post(ISSUER + "/auth/api/password", "{\"password\":\"" + TestCapabilities.STAFF_PASSWORD + "\"}",
                "X-CSRF-TOKEN", csrf);
        return csrf;
    }

    private static Browser.Response code(Browser browser, String csrf) {
        return browser.post(ISSUER + "/auth/api/totp", "{\"code\":\"" + CODES.incrementAndGet() + "\"}",
                "X-CSRF-TOKEN", csrf);
    }

    private void usePasskey(Browser browser) {
        passkey.login = HostedLoginAuthentication.platform(TestCapabilities.ADMIN_ID, "admin",
                TestCapabilities.ADMIN_EMAIL, "brix:aal2-phr", List.of("hwk", "user"), Instant.now(),
                UUID.randomUUID().toString(), TestCapabilities.ADMIN_PASSKEY);
        assertThat(browser.get(ISSUER + "/auth/platform/stand-in").status()).isEqualTo(200);
    }

    private static Browser newBrowser() {
        return new Browser("203.0.113." + ADDRESSES.incrementAndGet());
    }
}
