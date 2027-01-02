package io.infra.adapter.identity.provider;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntSupplier;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * What the limits of the hosted login count, and for whom (root {@code BRX-RS-SECURITY-011},
 * {@code BRX-RS-SECURITY-014}, identity-auth {@code BRX-IA-ABUSE-001}; standard-link plan §11.1). A single line has an
 * IPv6 network of 2^64 addresses, and whoever goes from one to the next is still one caller (45c-5, D290). Attempts that
 * arrive together get no more tries than attempts one after the other, and whoever knows the password gets no more codes
 * to try by coming from elsewhere (45c-6, D291).
 */
@SpringBootTest(classes = IdentityProviderFlowTest.TestApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.DEFINED_PORT)
@ExtendWith(OutputCaptureExtension.class)
class LoginLimitsTest {

    private static final int PORT = IdentityProviderFlowTest.freePort();
    private static final String ISSUER = "http://localhost:" + PORT;
    private static final int REQUESTS = 200;
    private static final int TRIES = 5;
    private static final int CODES_OF_AN_IDENTITY = 10;
    private static final int TOGETHER = 20;
    private static final AtomicInteger ADDRESSES = new AtomicInteger();
    /** The doubles take any code 1xxxxx for right, once. */
    private static final AtomicInteger RIGHT_CODES = new AtomicInteger(180_000);
    private static final String WRONG_CODE = "000000";
    private static final String IDENTIFIER = "__Host-brix-idp-identifier";

    @DynamicPropertySource
    static void provider(DynamicPropertyRegistry registry) {
        registry.add("server.port", () -> PORT);
        registry.add("brix.identity-provider.enabled", () -> "true");
        registry.add("brix.identity-provider.issuer", () -> ISSUER);
        registry.add("brix.identity-provider.login.max-requests-per-source-per-minute", () -> REQUESTS);
        // The browsers come through a proxy on this machine.
        registry.add("server.forward-headers-strategy", () -> "native");
    }

    @Autowired
    TestCapabilities.FakeIdentities identities;

    @Autowired
    TestCapabilities.FakePasswords passwords;

    @Autowired
    TestCapabilities.FakeTenants tenants;

    @AfterEach
    void open() {
        identities.beforeCode = () -> { };
        identities.inviteeStatus = "PENDING_SETUP";
        identities.inviteePasswordHash = null;
        identities.inviteeHasNoTotp = false;
        passwords.beforeVerification = () -> { };
        tenants.ownerElsewhere = false;
    }

    @Test
    void requests() {
        Browser browser = new Browser();
        assertOneCaller(browser, "2001:db8:1:1", REQUESTS, () -> browser.get(ISSUER + "/auth/api/state").status(), 200);
    }

    @Test
    void wrongPasswords() {
        Browser browser = atThePassword("2001:db8:2:1::1", nobody());
        assertOneCaller(browser, "2001:db8:2:1", TRIES, () -> password(browser, "a guess"), 401);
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
    void guessedSetupCodesOfTheInstallation() {
        Browser browser = new Browser();
        assertOneCaller(browser, "2001:db8:5:1", 20, () -> browser.post(ISSUER + "/bff/bootstrap/session",
                "{\"setupCode\":\"a guess\"}", "Origin", ISSUER).status(), 400);
    }

    @Test
    void anIpv4AddressIsOneCallerHoweverAProxyWritesIt() {
        Browser browser = atThePassword("198.51.100.9", nobody());
        for (int attempt = 1; attempt <= TRIES; attempt++) {
            browser.address = attempt % 2 == 0 ? "198.51.100.9" : "::ffff:198.51.100.9";
            assertThat(password(browser, "a guess")).isEqualTo(401);
        }
        assertThat(password(browser, "a guess")).isEqualTo(429);
        browser.address = "198.51.100.10";
        assertThat(password(browser, "a guess")).isEqualTo(401);
    }

    /** The browser keeps the identifier, so a caller can write it as they like. */
    @Test
    void anIdentifierThatACallerWroteIntoTheCookieHasNoTriesOfItsOwn() {
        String email = nobody();
        Browser browser = atThePassword(nextAddress(), email);
        for (int attempt = 1; attempt <= TRIES; attempt++) {
            browser.cookies.put(IDENTIFIER, base64(attempt % 2 == 0 ? email : " " + email.toUpperCase(Locale.ROOT)));
            assertThat(password(browser, "a guess")).isEqualTo(401);
        }
        assertThat(password(browser, "a guess")).isEqualTo(429);
        for (String nonsense : List.of("%%%", base64("no address"), base64("a@" + "b".repeat(3000)),
                base64("staff\u0000@example.test"))) {
            browser.cookies.put(IDENTIFIER, nonsense);
            assertThat(password(browser, "a guess")).as(nonsense).isEqualTo(409);
        }
    }

    @Test
    void passwordsThatArriveTogetherGetNoMoreTries() throws Exception {
        Browser browser = atThePassword(nextAddress(), nobody());
        AtomicInteger judged = new AtomicInteger();
        passwords.beforeVerification = gate(judged);

        assertTriesTogether(TRIES, List.of(() -> password(browser, "a guess")));
        assertThat(judged).hasValue(TRIES);
    }

    @Test
    void codesThatArriveTogetherGetNoMoreTries() throws Exception {
        Browser browser = atTheCode(nextAddress(), TestCapabilities.STAFF_EMAIL);
        AtomicInteger judged = new AtomicInteger();
        identities.beforeCode = gate(judged);

        assertTriesTogether(TRIES, List.of(() -> code(browser, WRONG_CODE)));
        assertThat(judged).hasValue(TRIES);
    }

    @Test
    void codesThatArriveTogetherFromSeveralCallersGetNoMoreTries() throws Exception {
        identities.inviteePasswordHash = "h:" + TestCapabilities.STAFF_PASSWORD;
        identities.inviteeStatus = "ACTIVE";
        List<Callable<Integer>> callers = new ArrayList<>();
        for (int caller = 0; caller < TOGETHER / TRIES; caller++) {
            Browser browser = atTheCode(nextAddress(), TestCapabilities.INVITEE_EMAIL);
            callers.add(() -> code(browser, WRONG_CODE));
        }
        AtomicInteger judged = new AtomicInteger();
        identities.beforeCode = gate(judged);

        assertTriesTogether(CODES_OF_AN_IDENTITY, callers);
        assertThat(judged).hasValue(CODES_OF_AN_IDENTITY);
    }

    @Test
    void codesOfASetupLinkThatArriveTogetherGetNoMoreTries() throws Exception {
        Browser browser = new Browser(nextAddress());
        assertThat(step(browser, "setup/start", "token", TestCapabilities.SETUP_TOKEN)).isEqualTo(200);
        assertThat(step(browser, "setup/password", "password", "violet kettle harbour")).isEqualTo(200);
        AtomicInteger judged = new AtomicInteger();
        identities.beforeCode = gate(judged);

        assertTriesTogether(TRIES, List.of(() -> step(browser, "setup/complete", "code", WRONG_CODE)));
        assertThat(judged).hasValue(TRIES);
    }

    @Test
    void wrongPasswordsAndWrongCodesOfACallerCountTogether() {
        Browser browser = atThePassword(nextAddress(), TestCapabilities.STAFF_EMAIL);
        for (int attempt = 1; attempt < TRIES; attempt++) {
            assertThat(password(browser, "a guess")).isEqualTo(401);
        }
        assertThat(password(browser, TestCapabilities.STAFF_PASSWORD)).isEqualTo(200);
        assertThat(code(browser, WRONG_CODE)).isEqualTo(401);
        assertThat(code(browser, rightCode())).isEqualTo(429);
    }

    @Test
    void wrongCodesCountForTheIdentityFromWhereverTheyCome(CapturedOutput output) {
        for (int elsewhere = 0; elsewhere < CODES_OF_AN_IDENTITY / TRIES; elsewhere++) {
            assertThat(code(atTheCode(nextAddress(), TestCapabilities.MULTI_EMAIL), rightCode()))
                    .as("the person signs in, and that gives nobody else new tries").isEqualTo(200);
            Browser browser = atTheCode(nextAddress(), TestCapabilities.MULTI_EMAIL);
            for (int attempt = 0; attempt < TRIES; attempt++) {
                assertThat(code(browser, WRONG_CODE)).isEqualTo(401);
            }
            assertThat(code(browser, WRONG_CODE)).isEqualTo(429);
        }
        Browser next = atTheCode(nextAddress(), TestCapabilities.MULTI_EMAIL);
        assertThat(code(next, rightCode())).as("also a right code has to wait").isEqualTo(429);
        assertThat(output)
                .containsOnlyOnce("event=identity.login.codes_exhausted identity=" + TestCapabilities.MULTI_ID + " ");

        Browser colleague = atTheCode(nextAddress(), TestCapabilities.OWNER_EMAIL);
        assertThat(code(colleague, rightCode())).as("another identity").isEqualTo(200);
    }

    @Test
    void aRightAttemptAndOneTheHostCouldNotJudgeDoNotCount() {
        String address = nextAddress();
        for (int login = 0; login <= CODES_OF_AN_IDENTITY; login++) {
            assertThat(code(atTheCode(address, TestCapabilities.OWNER_EMAIL), rightCode())).as("login " + login).isEqualTo(200);
        }
        Browser browser = atTheCode(address, TestCapabilities.OWNER_EMAIL);
        identities.beforeCode = () -> {
            throw new IllegalStateException("the identities cannot be read for now");
        };
        for (int attempt = 0; attempt <= CODES_OF_AN_IDENTITY; attempt++) {
            assertThat(code(browser, rightCode())).isEqualTo(503);
        }
        open();
        assertThat(code(browser, rightCode())).isEqualTo(200);
    }

    /** The window that confirms who is signed in gives nobody more tries than the login: the two count together. */
    @Test
    void aConfirmationHasTheTriesOfALogin(CapturedOutput output) {
        String address = nextAddress();
        Browser window = signedIn(address, TestCapabilities.STAFF_EMAIL);
        Browser login = atThePassword(address, TestCapabilities.STAFF_EMAIL);
        for (int attempt = 1; attempt <= TRIES; attempt++) {
            assertThat(attempt % 2 == 0 ? password(login, "a guess")
                    : confirmPassword(window, TestCapabilities.CONTEXT_ID, "a guess")).as("password " + attempt).isEqualTo(401);
        }
        assertThat(output).contains("step=password identity=" + TestCapabilities.STAFF_ID + " source=" + address
                + " purpose=confirmation");
        assertThat(step(window, "verify", "any", "thing")).as("the window loaded anew").isEqualTo(200);
        assertThat(confirmPassword(window, TestCapabilities.CONTEXT_ID, TestCapabilities.STAFF_PASSWORD)).isEqualTo(429);
        assertThat(password(login, TestCapabilities.STAFF_PASSWORD)).isEqualTo(429);

        // Somebody else: the wrong codes of one identity count together for all the tests of this class.
        tenants.ownerElsewhere = true;
        address = nextAddress();
        window = signedIn(address, TestCapabilities.OWNER_EMAIL);
        assertThat(confirmPassword(window, TestCapabilities.OWNER_CONTEXT, TestCapabilities.STAFF_PASSWORD)).isEqualTo(200);
        login = atTheCode(address, TestCapabilities.OWNER_EMAIL);
        for (int attempt = 1; attempt <= TRIES; attempt++) {
            assertThat(attempt % 2 == 0 ? code(login, WRONG_CODE) : step(window, "verify/totp", "code", WRONG_CODE))
                    .as("code " + attempt).isEqualTo(401);
        }
        assertThat(step(window, "verify/totp", "code", rightCode())).isEqualTo(429);
        assertThat(code(login, rightCode())).isEqualTo(429);
    }

    /** Nor does the page of an invitation. */
    @Test
    void anInvitationHasTheTriesOfALogin() {
        String address = nextAddress();
        Browser page = new Browser(address);
        assertThat(step(page, "invitation", "token", TestCapabilities.INVITATION_TOKEN)).isEqualTo(200);
        String invitation = page.get(ISSUER + "/auth/api/invitation").json().at("/invitation/id").asString();
        Browser login = atThePassword(address, TestCapabilities.OWNER_EMAIL);
        for (int attempt = 1; attempt <= TRIES; attempt++) {
            assertThat(attempt % 2 == 0 ? password(login, "a guess") : invitationPassword(page, invitation, "a guess"))
                    .as("password " + attempt).isEqualTo(401);
        }
        assertThat(invitationPassword(page, invitation, TestCapabilities.STAFF_PASSWORD)).isEqualTo(429);
        assertThat(password(login, TestCapabilities.STAFF_PASSWORD)).isEqualTo(429);
    }

    private static int invitationPassword(Browser browser, String invitation, String password) {
        return browser.post(ISSUER + "/auth/api/invitation/password", "{\"invitationId\":\"" + invitation
                + "\",\"password\":\"" + password + "\"}", "X-CSRF-TOKEN", browser.csrf).status();
    }

    /** A number without a unit means milliseconds: no two attempts would be in one window. */
    @Test
    void aHostWhoseWindowLimitsNothingDoesNotStart() {
        new WebApplicationContextRunner().withUserConfiguration(IdentityProviderFlowTest.TestApplication.class)
                .withPropertyValues("brix.identity-provider.enabled=true", "brix.identity-provider.issuer=" + ISSUER,
                        "brix.identity-provider.login.throttle-window=30")
                .run(host -> assertThat(host).getFailure().rootCause()
                        .hasMessageContaining("brix.identity-provider.login.throttle-window").hasMessageContaining("PT0.03S"));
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

    /** Each caller sends as many attempts as the others, {@link #TOGETHER} in all; only so many of them are judged. */
    private static void assertTriesTogether(int tries, List<Callable<Integer>> callers) throws Exception {
        List<Callable<Integer>> attempts = new ArrayList<>();
        callers.forEach(attempt -> attempts.addAll(Collections.nCopies(TOGETHER / callers.size(), attempt)));
        ExecutorService threads = Executors.newFixedThreadPool(TOGETHER);
        try {
            List<Integer> answers = new ArrayList<>();
            for (Future<Integer> answer : threads.invokeAll(attempts, 20, TimeUnit.SECONDS)) {
                answers.add(answer.get());
            }
            assertThat(Collections.frequency(answers, 401)).isEqualTo(tries);
            assertThat(Collections.frequency(answers, 429)).isEqualTo(TOGETHER - tries);
        } finally {
            threads.shutdownNow();
        }
    }

    /** Lets the attempts that get through wait for each other, for two seconds at most when fewer do. */
    private static Runnable gate(AtomicInteger judged) {
        CountDownLatch all = new CountDownLatch(TOGETHER);
        return () -> {
            judged.incrementAndGet();
            all.countDown();
            try {
                all.await(2, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        };
    }

    private static String base64(String value) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    private static String nextAddress() {
        return "203.0.113." + ADDRESSES.incrementAndGet();
    }

    private static String nobody() {
        return "nobody-" + System.nanoTime() + "@example.test";
    }

    private static String rightCode() {
        return String.valueOf(RIGHT_CODES.incrementAndGet());
    }

    private static Browser atThePassword(String address, String email) {
        Browser browser = new Browser(address);
        browser.get(browser.get(ISSUER + "/bff/login").location(), "Accept", "text/html");
        assertThat(step(browser, "identify", "identifier", email)).isEqualTo(200);
        return browser;
    }

    private static Browser atTheCode(String address, String email) {
        Browser browser = atThePassword(address, email);
        assertThat(password(browser, TestCapabilities.STAFF_PASSWORD)).isEqualTo(200);
        return browser;
    }

    /** A browser whose user is signed in to the staff console. */
    private static Browser signedIn(String address, String email) {
        Browser browser = atTheCode(address, email);
        assertThat(code(browser, rightCode())).isEqualTo(200);
        browser.navigate(ISSUER + "/bff/login");
        return browser;
    }

    private static int password(Browser browser, String password) {
        return step(browser, "password", "password", password);
    }

    private static int code(Browser browser, String code) {
        return step(browser, "totp", "code", code);
    }

    private static int confirmPassword(Browser browser, String contextId, String password) {
        return send(browser, "verify/password", "{\"contextId\":\"" + contextId + "\",\"password\":\"" + password + "\"}");
    }

    private static int step(Browser browser, String step, String name, String value) {
        return send(browser, step, "{\"" + name + "\":\"" + value + "\"}");
    }

    private static int send(Browser browser, String step, String body) {
        if (browser.csrf == null) {
            browser.csrf = browser.get(ISSUER + "/auth/api/state").json().get("csrfToken").asString();
        }
        return browser.post(ISSUER + "/auth/api/" + step, body, "X-CSRF-TOKEN", browser.csrf).status();
    }
}
