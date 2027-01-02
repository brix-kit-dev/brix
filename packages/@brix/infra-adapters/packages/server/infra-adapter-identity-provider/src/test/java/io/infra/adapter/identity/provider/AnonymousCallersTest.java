package io.infra.adapter.identity.provider;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.apache.catalina.Context;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.tomcat.TomcatWebServer;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * What the host keeps for callers who have not signed in (root {@code BRX-RS-SECURITY-001}; standard-link plan §11.1,
 * point 45c-7, D292): nothing. Anybody can be one and begin any number of logins, so what a login needs before the
 * password was right stays with its browser.
 */
@SpringBootTest(classes = IdentityProviderFlowTest.TestApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.DEFINED_PORT)
@ExtendWith(OutputCaptureExtension.class)
class AnonymousCallersTest {

    private static final int PORT = IdentityProviderFlowTest.freePort();
    private static final String ISSUER = "http://localhost:" + PORT;
    private static final String CSRF = "__Host-brix-idp-csrf";
    private static final String REQUEST = "__Host-brix-idp-request";
    private static final String IDENTIFIER = "__Host-brix-idp-identifier";
    private static final int OPENINGS_OF_A_LINK = 20;
    private static final int GUESSES_OF_A_SOURCE = 20;
    private static final int LOGINS_OF_AN_IDENTITY = 20;
    /** The doubles take any code 1xxxxx for right, once. */
    private static final AtomicInteger CODES = new AtomicInteger(170_000);

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("server.port", () -> PORT);
        registry.add("brix.identity-provider.enabled", () -> "true");
        registry.add("brix.identity-provider.issuer", () -> ISSUER);
        // The browsers come through a proxy on this machine.
        registry.add("server.forward-headers-strategy", () -> "native");
    }

    @Autowired
    ServletWebServerApplicationContext host;

    @Test
    void theyTakeNoSessionUntilThePasswordIsRight() {
        long before = sessionsOpened();
        Browser browser = new Browser();
        String authorize = browser.get(ISSUER + "/bff/login").location();
        assertThat(browser.get(authorize, "Accept", "text/html").location()).isEqualTo(ISSUER + "/auth/login");
        browser.get(authorize, "Accept", "application/json");
        browser.get(authorize + "&prompt=none", "Accept", "text/html");
        browser.post(authorize, "{}", "Accept", "text/html");
        assertThat(browser.get(ISSUER + "/oauth2/nothing").status()).isEqualTo(403);
        assertThat(browser.get(ISSUER + "/.well-known/nothing").status()).isEqualTo(403);
        assertThat(browser.get(ISSUER + "/auth/login", "Accept", "text/html").status()).isEqualTo(200);
        assertThat(browser.get(ISSUER + "/bff/session").json().get("authenticated").asBoolean()).isFalse();
        assertThat(browser.get(ISSUER + "/bff/callback?code=a&state=guess").status()).isEqualTo(302);
        assertThat(browser.get(ISSUER + "/auth/nothing").status()).isEqualTo(404);
        assertThat(browser.post(ISSUER + "/auth/api/identify", "{}").status()).as("without the token").isEqualTo(403);

        assertThat(stepOf(browser, "")).isEqualTo("identify");
        assertThat(stepOf(browser, "setup/")).isEqualTo("setup-start");
        Browser another = new Browser();
        stepOf(another, "");
        assertThat(browser.post(ISSUER + "/auth/api/identify", "{}", "X-CSRF-TOKEN", another.csrf).status())
                .as("with the token of another browser").isEqualTo(403);
        for (String identifier : List.of("nobody@example.test", TestCapabilities.STAFF_EMAIL)) {
            assertThat(step(browser, "identify", "identifier", identifier)).isEqualTo(200);
            assertThat(step(browser, "password", "password", "a guess")).isEqualTo(401);
            assertThat(stepOf(browser, "")).as("after a reload").isEqualTo("password");
        }
        assertThat(step(browser, "totp", "code", "170000")).isEqualTo(409);
        assertThat(step(browser, "select", "ticket", "a guess")).isEqualTo(409);
        assertThat(step(browser, "invitation", "token", "a guess")).isEqualTo(404);
        assertThat(step(browser, "setup/start", "token", "a guess")).isEqualTo(404);
        assertThat(step(browser, "setup/password", "password", "violet kettle harbour")).isEqualTo(409);
        assertThat(step(browser, "setup/complete", "code", "170000")).isEqualTo(409);
        assertThat(step(browser, "restart", "nothing", "")).isEqualTo(200);
        assertThat(stepOf(browser, "")).isEqualTo("identify");
        assertThat(step(browser, "sign-out", "nothing", "")).isEqualTo(200);
        assertThat(sessionsOpened()).isEqualTo(before);

        assertThat(step(browser, "identify", "identifier", TestCapabilities.STAFF_EMAIL)).isEqualTo(200);
        assertThat(step(browser, "password", "password", TestCapabilities.STAFF_PASSWORD)).isEqualTo(200);
        assertThat(sessionsOpened()).isEqualTo(before + 1);
        assertThat(stepOf(browser, "")).isEqualTo("totp");
    }

    @Test
    void theBrowserKeepsWhatItsLoginGoesOnWith() {
        Browser browser = new Browser();
        String earlier = browser.get(ISSUER + "/bff/login").location();
        browser.get(earlier, "Accept", "text/html");
        String authorize = browser.get(ISSUER + "/bff/login").location();
        browser.get(authorize, "Accept", "text/html");
        stepOf(browser, "");
        step(browser, "identify", "identifier", TestCapabilities.STAFF_EMAIL);
        for (String name : List.of(CSRF, REQUEST, IDENTIFIER)) {
            assertThat(browser.setCookieLines.get(name)).as(name).contains("Path=/;").contains("Secure")
                    .contains("HttpOnly").contains("SameSite=Strict").doesNotContain("Domain");
        }
        assertThat(browser.setCookieLines.get(REQUEST)).contains("Max-Age=600;");
        assertThat(browser.setCookieLines.get(IDENTIFIER)).contains("Max-Age=600;");

        step(browser, "password", "password", TestCapabilities.STAFF_PASSWORD);
        assertThat(browser.cookies).as("the session has it now").doesNotContainKey(IDENTIFIER);
        Browser.Response done = browser.post(ISSUER + "/auth/api/totp",
                "{\"code\":\"" + CODES.incrementAndGet() + "\"}", "X-CSRF-TOKEN", browser.csrf);
        assertThat(done.json().get("continueUrl").asString()).isEqualTo(authorize);
        assertThat(browser.cookies).as("once").doesNotContainKey(REQUEST);
        browser.cookies.put(REQUEST, Base64.getUrlEncoder().encodeToString("@elsewhere.example/".getBytes(StandardCharsets.UTF_8)));
        assertThat(browser.get(ISSUER + "/auth/api/state").json().get("continueUrl").asString())
                .as("whatever a caller wrote into the cookie").startsWith(ISSUER + "/oauth2/authorize?");
        assertThat(browser.get(authorize, "Accept", "text/html").location()).startsWith(ISSUER + "/bff/callback?code=");
    }

    @Test
    void whoeverStartsOverGoesOnWithTheOtherAccount() {
        Browser browser = new Browser();
        for (String startOver : List.of("identify", "restart", "sign-out")) {
            step(browser, "identify", "identifier", TestCapabilities.STAFF_EMAIL);
            step(browser, "password", "password", TestCapabilities.STAFF_PASSWORD);
            if (!"identify".equals(startOver)) {
                assertThat(step(browser, startOver, "nothing", "")).isEqualTo(200);
            }
            assertThat(step(browser, "identify", "identifier", TestCapabilities.OWNER_EMAIL))
                    .as("after " + startOver + " the page has the token it had").isEqualTo(200);
            assertThat(step(browser, "totp", "code", "170000")).as("that was the other account's").isEqualTo(409);
            assertThat(stepOf(browser, "")).isEqualTo("password");
        }
    }

    /** Whoever has a link has not signed in either, and opening it begins a session. */
    @Test
    void oneLinkOpensOnlySoManySessions() {
        long before = sessionsOpened();
        for (int network = 1; network <= 2 * OPENINGS_OF_A_LINK; network++) {
            int answer = network <= OPENINGS_OF_A_LINK ? 200 : 429;
            assertThat(open("2001:db8:1:" + network + "::1", "invitation", TestCapabilities.INVITATION_TOKEN))
                    .as("invitation " + network).isEqualTo(answer);
            assertThat(open("2001:db8:2:" + network + "::1", "setup/start", TestCapabilities.SETUP_TOKEN))
                    .as("account setup " + network).isEqualTo(answer);
        }
        assertThat(sessionsOpened()).isEqualTo(before + 2 * OPENINGS_OF_A_LINK);
    }

    /** The people of an office have one address. Only what opens nothing counts against it. */
    @Test
    void everybodyInAnOfficeOpensTheirLink() {
        for (String[] page : List.of(new String[] {"invitation", TestCapabilities.INVITEE_INVITATION_TOKEN},
                new String[] {"setup/start", TestCapabilities.SETUP_TOKEN})) {
            String office = "2001:db8:4:" + page[0].length() + "::1";
            for (int person = 1; person <= 2 * GUESSES_OF_A_SOURCE; person++) {
                assertThat(open(office, page[0], page[1] + person)).as(page[0] + " " + person).isEqualTo(200);
            }
            for (int guess = 1; guess <= GUESSES_OF_A_SOURCE; guess++) {
                assertThat(open(office, page[0], "a guess " + guess)).as(page[0] + " " + guess).isEqualTo(404);
            }
            assertThat(open(office, page[0], "another guess")).as(page[0]).isEqualTo(429);
        }
    }

    /** Nor has somebody who knows the password of an account and has no code for it. */
    @Test
    void oneIdentityBeginsOnlySoManyLogins(CapturedOutput output) {
        long before = sessionsOpened();
        for (int network = 1; network <= 2 * LOGINS_OF_AN_IDENTITY; network++) {
            Browser browser = new Browser("2001:db8:3:" + network + "::1");
            step(browser, "identify", "identifier", TestCapabilities.MULTI_EMAIL);
            assertThat(step(browser, "password", "password", TestCapabilities.STAFF_PASSWORD)).as("login " + network)
                    .isEqualTo(network <= LOGINS_OF_AN_IDENTITY ? 200 : 429);
        }
        assertThat(sessionsOpened()).isEqualTo(before + LOGINS_OF_AN_IDENTITY);
        assertThat(output)
                .containsOnlyOnce("event=identity.login.logins_exhausted identity=" + TestCapabilities.MULTI_ID + " ");
    }

    private static int open(String address, String link, String token) {
        return step(new Browser(address), link, "token", token);
    }

    /** All that this host has opened since it started. */
    private long sessionsOpened() {
        TomcatWebServer server = (TomcatWebServer) host.getWebServer();
        return ((Context) server.getTomcat().getHost().findChildren()[0]).getManager().getSessionCounter();
    }

    /** Loads the page of the login or of the account setup, which says where it is, and takes its token. */
    private static String stepOf(Browser browser, String page) {
        var state = browser.get(ISSUER + "/auth/api/" + page + "state").json();
        browser.csrf = state.get("csrfToken").asString();
        return state.get("step").asString();
    }

    /** A database refuses the first of these, so the login would look broken; and no account has any of them. */
    @Test
    void anAddressWithAControlCharacterIsNoAddress() {
        Browser browser = new Browser();
        stepOf(browser, "");
        for (String character : List.of("\\u0000", "\\u0007", "\\u007f")) {
            Browser.Response answer = browser.post(ISSUER + "/auth/api/identify",
                    "{\"identifier\":\"staff" + character + "@example.test\"}", "X-CSRF-TOKEN", browser.csrf);
            assertThat(answer.status()).as(character).isEqualTo(400);
            assertThat(answer.json().get("error").asString()).as(character).isEqualTo("invalid_identifier");
        }
    }

    @Test
    void aBodyLongerThanASignInNeedsIsNotReadToItsEnd() {
        // Standard-link plan §11.1, point 4b of the 22, D400: Spring reads the body before the controller sees who calls.
        Browser browser = new Browser();
        stepOf(browser, "");
        String longest = "{\"nothing\":\"" + "x".repeat(16 * 1024 - 14) + "\"}";
        assertThat(longest).hasSize(16 * 1024);
        assertThat(browser.post(ISSUER + "/bff/switch", longest).status()).as("no session").isEqualTo(401);
        assertThat(browser.post(ISSUER + "/bff/switch", longest + " ").status()).isEqualTo(413);
        for (String step : List.of("invitation", "invitation/password", "invitation/totp", "identify", "password", "totp",
                "select", "setup/start", "setup/password", "setup/complete")) {
            assertThat(browser.post(ISSUER + "/auth/api/" + step, longest + " ", "X-CSRF-TOKEN", browser.csrf).status())
                    .as(step).isEqualTo(413);
        }
    }

    private static int step(Browser browser, String step, String name, String value) {
        if (browser.csrf == null) {
            stepOf(browser, "");
        }
        return browser.post(ISSUER + "/auth/api/" + step, "{\"" + name + "\":\"" + value + "\"}",
                "X-CSRF-TOKEN", browser.csrf).status();
    }
}
