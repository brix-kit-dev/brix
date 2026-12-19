package io.infra.adapter.identity.provider;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.function.IntSupplier;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Whom the limits per caller count a request for (root {@code BRX-RS-SECURITY-011}, {@code BRX-RS-SECURITY-014};
 * standard-link plan §11.1, point 45c-5, D290): a single line has an IPv6 network of 2^64 addresses, and whoever goes
 * from one to the next is still one caller.
 */
@SpringBootTest(classes = IdentityProviderFlowTest.TestApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.DEFINED_PORT)
class LoginLimitsTest {

    private static final int PORT = IdentityProviderFlowTest.freePort();
    private static final String ISSUER = "http://localhost:" + PORT;
    private static final int REQUESTS = 100;

    @DynamicPropertySource
    static void provider(DynamicPropertyRegistry registry) {
        registry.add("server.port", () -> PORT);
        registry.add("brix.identity-provider.enabled", () -> "true");
        registry.add("brix.identity-provider.issuer", () -> ISSUER);
        registry.add("brix.identity-provider.login.max-requests-per-source-per-minute", () -> REQUESTS);
        // The browsers come through a proxy on this machine.
        registry.add("server.forward-headers-strategy", () -> "native");
    }

    @Test
    void requests() {
        Browser browser = new Browser();
        assertOneCaller(browser, "2001:db8:1:1", REQUESTS, () -> browser.get(ISSUER + "/auth/api/state").status(), 200);
    }

    @Test
    void wrongPasswords() {
        Browser browser = new Browser("2001:db8:2:1::1");
        assertThat(step(browser, "identify", "identifier", "nobody@example.test")).isEqualTo(200);
        assertOneCaller(browser, "2001:db8:2:1", 5, () -> step(browser, "password", "password", "a guess"), 401);
    }

    @Test
    void guessedInvitations() {
        Browser browser = new Browser();
        assertOneCaller(browser, "2001:db8:3:1", 20, () -> step(browser, "invitation", "token", "a guess"), 404);
    }

    @Test
    void guessedSetupLinks() {
        Browser browser = new Browser();
        assertOneCaller(browser, "2001:db8:4:1", 20, () -> step(browser, "setup/start", "token", "a guess"), 404);
    }

    @Test
    void anIpv4AddressIsOneCallerHoweverAProxyWritesIt() {
        Browser browser = new Browser("203.0.113.9");
        assertThat(step(browser, "identify", "identifier", "nobody@example.test")).isEqualTo(200);
        for (int attempt = 1; attempt <= 5; attempt++) {
            browser.address = attempt % 2 == 0 ? "203.0.113.9" : "::ffff:203.0.113.9";
            assertThat(step(browser, "password", "password", "a guess")).isEqualTo(401);
        }
        assertThat(step(browser, "password", "password", "a guess")).isEqualTo(429);
        browser.address = "203.0.113.10";
        assertThat(step(browser, "password", "password", "a guess")).isEqualTo(401);
    }

    /** A network has the tries of one caller, whichever of its addresses they come from, and the next one has its own. */
    private static void assertOneCaller(Browser browser, String network, int tries, IntSupplier attempt, int answer) {
        for (int i = 1; i <= tries; i++) {
            browser.address = network + "::" + Integer.toHexString(i);
            assertThat(attempt.getAsInt()).as("attempt " + i).isEqualTo(answer);
        }
        browser.address = network + ":a:b:c:d";
        assertThat(attempt.getAsInt()).as("the next address of that network").isEqualTo(429);
        browser.address = network + "1::1";
        assertThat(attempt.getAsInt()).as("another network").isEqualTo(answer);
    }

    private static int step(Browser browser, String step, String name, String value) {
        String csrf = browser.get(ISSUER + "/auth/api/state").json().get("csrfToken").asString();
        return browser.post(ISSUER + "/auth/api/" + step, "{\"" + name + "\":\"" + value + "\"}",
                "X-CSRF-TOKEN", csrf).status();
    }
}
