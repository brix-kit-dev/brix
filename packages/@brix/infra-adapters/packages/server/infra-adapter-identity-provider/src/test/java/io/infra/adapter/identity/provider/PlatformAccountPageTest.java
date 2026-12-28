package io.infra.adapter.identity.provider;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.StreamSupport;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.util.TestSocketUtils;

import io.infra.adapter.identity.provider.authorization.HostedLoginAuthentication;
import io.infra.adapter.identity.provider.authorization.PlatformLogin;
import io.infra.adapter.identity.provider.login.PlatformAccountController;
import io.infra.adapter.identity.provider.login.PlatformAccountController.Reply;
import io.runtime.sdk.capability.IdentityAccountCapability;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The page on which platform administrators look after their passkeys and recovery codes (identity-auth
 * {@code BRX-IA-CRED-002}, {@code BRX-IA-CRED-004} and §12), with the real login in front of it.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.DEFINED_PORT)
@ExtendWith(OutputCaptureExtension.class)
class PlatformAccountPageTest {

    private static final int PORT = TestSocketUtils.findAvailableTcpPort();
    private static final String ISSUER = "http://localhost:" + PORT;
    private static final String LOGIN = ISSUER + "/auth/api/platform/login";
    private static final String ACCOUNT = ISSUER + "/auth/api/platform/account";
    private static final String SESSION = "__Host-brix-platform-session";
    private static final String VERIFY = "{\"error\":\"verification_needed\"}";
    private static final JsonMapper JSON = JsonMapper.builder().build();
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

    private TestPasskey laptop;

    @BeforeEach
    void anAdministratorWithOnePasskey() {
        identities.adminStatus = "ACTIVE";
        identities.administrators.clear();
        identities.administrators.add(TestCapabilities.ADMIN_ID);
        identities.unavailable = false;
        identities.platformAuditFails = false;
        identities.platformAudit.clear();
        identities.passkeys.clear();
        identities.recoveryCodes.clear();
        identities.recoveryCodes.add("AN-OLD-CODE");
        laptop = registered(TestPasskey.SYNCHRONIZED, "Laptop");
    }

    @Test
    void whoHasNotSignedInIsAskedForAPasskeyFirst() {
        Page page = new Page();

        Browser.Response asked = page.browser.get(ACCOUNT);
        assertThat(asked.status()).isEqualTo(401);
        assertThat(asked.json().get("error").asString()).isEqualTo("verification_needed");
        assertThat(asked.json().has("email")).isFalse();
        assertThat(page.browser.cookies).as("who only looks has no session").doesNotContainKey("__Host-brix-idp");
        page.csrf = asked.json().get("csrfToken").asString();
        for (String step : List.of("/challenge", "/passkey", "/passkey/removal", "/codes", "/codes/stored")) {
            Browser.Response refused = page.post(step, Map.of());
            assertThat(refused.status()).as(step).isEqualTo(401);
            assertThat(refused.body()).as(step).isEqualTo(VERIFY);
        }
        assertThat(identities.platformAudit).isEmpty();
    }

    @Test
    void whoSignsInWithTheirOnlyPasskeyIsRemindedAndRegistersAnother() {
        Page page = new Page();
        JsonNode signedIn = page.signIn(laptop);
        assertThat(signedIn.get("onlyPasskey").asBoolean()).isTrue();

        JsonNode account = page.account();
        assertThat(account.get("email").asString()).isEqualTo(TestCapabilities.ADMIN_EMAIL);
        assertThat(account.get("recoveryCodesLeft").asInt()).isEqualTo(1);
        assertThat(Instant.parse(account.get("recoveryCodesMadeAt").asString())).isBefore(Instant.now());
        assertThat(account.get("passkeys")).hasSize(1);
        assertThat(account.at("/passkeys/0/id").asString()).isEqualTo(laptop.credentialId);
        assertThat(account.at("/passkeys/0/label").asString()).isEqualTo("Laptop");
        assertThat(account.at("/passkeys/0/synced").asBoolean()).isTrue();
        assertThat(account.at("/passkeys/0/current").asBoolean()).as("the one that this login is of").isTrue();
        assertThat(Instant.parse(account.at("/passkeys/0/registeredAt").asString())).isBefore(Instant.now());

        JsonNode asked = page.challenge();
        assertThat(asked.at("/user/id").asString()).as("one name for all passkeys of a person")
                .isEqualTo(laptop.userHandle);
        assertThat(asked.at("/excludeCredentials/0/id").asString()).as("not on the same device again")
                .isEqualTo(laptop.credentialId);
        assertThat(asked.at("/authenticatorSelection/userVerification").asString()).isEqualTo("required");
        TestPasskey key = new TestPasskey("localhost", ISSUER, 0);
        assertThat(page.add(asked, key, " Security key ").status()).isEqualTo(200);

        assertThat(identities.platformAudit).endsWith("added Security key with " + laptop.credentialId + " "
                + page.browser.address);
        JsonNode both = page.account().get("passkeys");
        assertThat(both).hasSize(2);
        assertThat(both.at("/1/synced").asBoolean()).isFalse();
        assertThat(both.at("/1/current").asBoolean()).isFalse();
        assertThat(new Page().signIn(key).has("onlyPasskey")).as("two are enough").isFalse();
    }

    /** The device takes one of them, and which one is not up to the page. */
    @Test
    void whateverThePageAsksForSignsIn() {
        Page page = new Page();
        page.signIn(laptop);
        List<Integer> asked = page.challenge().get("pubKeyCredParams").findValues("alg").stream()
                .map(JsonNode::asInt).toList();
        assertThat(asked).containsExactly(-35, -8, -7, -257);

        for (int number : asked) {
            TestPasskey.Algorithm algorithm = TestPasskey.Algorithm.of(number);
            TestPasskey key = new TestPasskey("localhost", ISSUER, 0, algorithm);
            assertThat(page.add(page.challenge(), key, algorithm.name()).status()).as("%s is taken", algorithm)
                    .isEqualTo(200);
            assertThat(new Page().signIn(key).get("continueUrl").asString()).as("%s signs in", algorithm).isNotEmpty();
        }
    }

    /** The console goes on with the login that the page was opened with; the page uses none up. */
    @Test
    void theLoginStillOpensTheConsoleAfterwards() {
        Page page = new Page();
        page.signIn(laptop);
        page.add(page.challenge(), new TestPasskey("localhost", ISSUER, 0), "Security key");

        String wayOn = page.account().get("continueUrl").asString();
        assertThat(wayOn).as("through the login, which makes a session of this person's").isEqualTo("/bff/platform/login");
        page.browser.navigate(ISSUER + wayOn);

        assertThat(page.browser.cookies).containsKey(SESSION);
        assertThat(page.account().get("passkeys")).as("and the page works beside it").hasSize(2);
        assertThat(page.account().get("continueUrl").asString())
                .as("back to the console that has the session: another login would ask for the passkey again")
                .isEqualTo("/platform");
    }

    /** Whoever signs in here must not get into what somebody else has left open, also when their own login fails. */
    @Test
    void theWayOnIsNotIntoTheSessionOfSomebodyElse() {
        Page page = new Page();
        page.signIn(laptop);
        page.browser.navigate(ISSUER + "/bff/platform/login");
        String leftOpen = page.browser.cookies.get(SESSION);
        page.signIn(registered(0, "Security key"));

        identities.unavailable = true;
        page.browser.navigate(ISSUER + "/bff/platform/login");
        identities.unavailable = false;

        assertThat(page.browser.cookies).containsEntry(SESSION, leftOpen);
        assertThat(page.account().get("continueUrl").asString()).as("the console has no session of this login")
                .isEqualTo("/bff/platform/login");
    }

    @Test
    void thereIsAnEndToThePasskeysOfOnePerson() {
        Page page = new Page();
        page.signIn(laptop);
        for (int number = 2; number < IdentityAccountCapability.MAX_PLATFORM_PASSKEYS; number++) {
            registered(0, "Key " + number);
        }
        JsonNode asked = page.challenge();
        registered(0, "The last one");

        for (Browser.Response refused : List.of(page.post("/challenge", Map.of()),
                page.add(asked, new TestPasskey("localhost", ISSUER, 0), "One more"))) {
            assertThat(refused.status()).isEqualTo(409);
            assertThat(refused.body()).isEqualTo("{\"error\":\"too_many_passkeys\"}");
        }
    }

    @Test
    void aPasskeyIsRemovedButNeverTheLastOne() {
        TestPasskey key = registered(0, "Security key");
        Page page = new Page();
        page.signIn(laptop);

        assertThat(page.remove(key).status()).isEqualTo(200);
        assertThat(identities.platformAudit).endsWith("removed " + key.credentialId + " with " + laptop.credentialId
                + " " + page.browser.address);
        assertThat(page.account().get("passkeys")).hasSize(1);
        assertThat(page.remove(key).status()).as("once more").isEqualTo(200);

        Browser.Response last = page.remove(laptop);
        assertThat(last.status()).isEqualTo(409);
        assertThat(last.body()).isEqualTo("{\"error\":\"last_passkey\"}");
        assertThat(page.account().get("passkeys")).hasSize(1);
    }

    /** Then nobody is verified any more, neither here nor for the console. */
    @Test
    void whoRemovesTheirOwnPasskeySignsInWithAnother() {
        TestPasskey key = registered(0, "Security key");
        Page page = new Page();
        page.signIn(laptop);

        assertThat(page.remove(laptop).status()).isEqualTo(200);

        assertThat(page.browser.get(ACCOUNT).status()).isEqualTo(401);
        page.browser.navigate(ISSUER + "/bff/platform/login");
        assertThat(page.browser.cookies).doesNotContainKey(SESSION);
        page.signIn(key);
        assertThat(page.account().get("passkeys")).hasSize(1);
    }

    @Test
    void newRecoveryCodesCountOnceTheyAreStored() {
        Page page = new Page();
        page.signIn(laptop);

        JsonNode first = page.codes();
        JsonNode second = page.codes();
        assertThat(second.get("codes")).hasSize(10);
        assertThat(texts(first.get("codes"))).doesNotContainAnyElementsOf(texts(second.get("codes")));
        assertThat(identities.recoveryCodes).as("nothing has changed yet").containsExactly("AN-OLD-CODE");
        assertThat(page.stored(first).body()).isEqualTo("{\"error\":\"codes_replaced\"}");
        assertThat(page.post("/codes/stored", Map.of()).status()).isEqualTo(409);

        assertThat(page.stored(second).status()).isEqualTo(200);

        assertThat(identities.recoveryCodes).isEqualTo(new HashSet<>(texts(second.get("codes"))));
        assertThat(page.stored(second).status()).as("the answer was lost and it comes again").isEqualTo(200);
        assertThat(identities.platformAudit).containsOnlyOnce("codes replaced with " + laptop.credentialId + " "
                + page.browser.address);
        assertThat(page.account().get("recoveryCodesLeft").asInt()).isEqualTo(10);
    }

    /** Perhaps it was somebody else who signed in there, and the page still shows the one before. */
    @Test
    void aPageFromBeforeAnotherLoginChangesNothing() {
        TestPasskey key = registered(0, "Security key");
        Page page = new Page();
        page.signIn(laptop);
        page.account();
        JsonNode asked = page.challenge();
        JsonNode shown = page.codes();

        new Page(page.browser).signIn(key);

        for (Browser.Response refused : List.of(page.post("/challenge", Map.of()), page.remove(key),
                page.add(asked, new TestPasskey("localhost", ISSUER, 0), "Phone"), page.stored(shown))) {
            assertThat(refused.status()).isEqualTo(409);
            assertThat(refused.body()).isEqualTo("{\"error\":\"visit_superseded\"}");
        }
        assertThat(page.account().at("/passkeys/1/current").asBoolean()).as("loaded again").isTrue();
        assertThat(page.challenge().has("challenge")).isTrue();
    }

    @Test
    void whoSignsOutIsAskedForThePasskeyAgain() {
        Page page = new Page();
        page.signIn(laptop);
        page.browser.navigate(ISSUER + "/bff/platform/login");
        // A second time, for the account page, while the session of the console goes on.
        page.signIn(laptop);
        JsonNode asked = page.challenge();
        JsonNode shown = page.codes();

        assertThat(page.signOut().status()).isEqualTo(200);

        assertThat(page.browser.get(ACCOUNT).status()).isEqualTo(401);
        assertThat(page.add(asked, new TestPasskey("localhost", ISSUER, 0), "Phone").body()).isEqualTo(VERIFY);
        assertThat(page.stored(shown).body()).isEqualTo(VERIFY);
        page.browser.navigate(ISSUER + "/bff/platform/login");
        assertThat(page.browser.cookies).as("the login of before opens nothing").doesNotContainKey(SESSION);
    }

    /** The session is over although nobody can record it, and so is what else this browser was let into. */
    @Test
    void whoSignsOutWhileTheAuditIsDownIsAskedAgainToo() {
        Page page = new Page();
        page.signIn(laptop);
        page.browser.navigate(ISSUER + "/bff/platform/login");
        page.signIn(laptop);

        identities.platformAuditFails = true;
        assertThat(page.signOut().status()).isEqualTo(503);
        identities.platformAuditFails = false;

        assertThat(page.browser.get(ACCOUNT).status()).isEqualTo(401);
    }

    @Test
    void whoIsRevokedMeanwhileChangesNothing() {
        Page page = new Page();
        page.signIn(laptop);
        JsonNode asked = page.challenge();

        identities.administrators.clear();
        assertThat(page.add(asked, new TestPasskey("localhost", ISSUER, 0), "Phone").body()).isEqualTo(VERIFY);
        identities.administrators.add(TestCapabilities.ADMIN_ID);

        assertThat(page.browser.get(ACCOUNT).status()).as("the login is over").isEqualTo(401);
        assertThat(identities.passkeys).hasSize(1);
    }

    @Test
    void whatCannotBeRecordedDoesNotHappen() {
        TestPasskey key = registered(0, "Security key");
        Page page = new Page();
        page.signIn(laptop);
        JsonNode asked = page.challenge();
        JsonNode shown = page.codes();

        identities.platformAuditFails = true;
        for (Browser.Response failed : List.of(page.remove(key), page.stored(shown),
                page.add(asked, new TestPasskey("localhost", ISSUER, 0), "Phone"))) {
            assertThat(failed.status()).isEqualTo(503);
            assertThat(failed.header("Retry-After")).isEqualTo("5");
            assertThat(failed.body()).isEqualTo("{\"error\":\"temporarily_unavailable\"}");
        }
        identities.platformAuditFails = false;
        identities.unavailable = true;
        assertThat(page.browser.get(ACCOUNT).status()).isEqualTo(503);
        identities.unavailable = false;

        assertThat(page.account().get("passkeys")).hasSize(2);
        assertThat(identities.recoveryCodes).containsExactly("AN-OLD-CODE");
        assertThat(page.stored(shown).status()).as("the same codes, when it is back").isEqualTo(200);
    }

    @Test
    void aPasskeyThatIsNotGoodIsNotRegistered(CapturedOutput output) {
        Page page = new Page();
        page.signIn(laptop);
        TestPasskey elsewhere = new TestPasskey("localhost", ISSUER, 0);
        elsewhere.origin = "https://console.example.org";

        assertThat(page.add(page.challenge(), elsewhere, "Phone").body()).isEqualTo("{\"error\":\"passkey_refused\"}");
        JsonNode asked = page.challenge();
        assertThat(page.add(asked, laptop, " ").body()).isEqualTo("{\"error\":\"invalid_label\"}");
        assertThat(page.add(asked, laptop, "Laptop again").body()).isEqualTo("{\"error\":\"passkey_taken\"}");
        assertThat(page.add(asked, new TestPasskey("localhost", ISSUER, 0), "Phone").body())
                .as("the challenge is spent").isEqualTo("{\"error\":\"passkey_refused\"}");
        assertThat(identities.passkeys).hasSize(1);
        assertThat(output.getAll().split("event=identity.platform_account.passkey_refused identity="
                + TestCapabilities.ADMIN_ID + " source=" + page.browser.address, -1)).hasSize(3);
    }

    /** §12: five minutes. What was begun in time may be finished, or the device keeps a passkey that nobody knows. */
    @Test
    void fiveMinutesAfterTheLoginThePasskeyIsAskedForAgain() {
        registered(0, "Security key");
        Instant login = Instant.parse("2027-01-04T09:00:00Z");
        AtomicReference<Instant> now = new AtomicReference<>(login);
        PlatformAccountController account = new PlatformAccountController(identities, ISSUER, "localhost",
                "/platform", Duration.ofMinutes(30), new Clock() {
                    @Override
                    public Instant instant() {
                        return now.get();
                    }

                    @Override
                    public ZoneId getZone() {
                        return ZoneOffset.UTC;
                    }

                    @Override
                    public Clock withZone(ZoneId zone) {
                        return this;
                    }
                });
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setSession(new MockHttpSession());
        PlatformLogin.open(request, HostedLoginAuthentication.platform(TestCapabilities.ADMIN_ID, "admin",
                TestCapabilities.ADMIN_EMAIL, "brix:aal2-phr", List.of("swk", "user"), login, "sid",
                laptop.credentialId));

        now.set(login.plus(Duration.ofMinutes(5)).minusSeconds(1));
        String visit = account.account(request).getBody().visitId();
        PlatformAccountController.Step step = new PlatformAccountController.Step(visit, null, null);
        JsonNode asked = account.challenge(step, request).getBody().publicKey();
        Reply shown = account.codes(step, request).getBody();

        now.set(login.plus(Duration.ofMinutes(5)));
        for (ResponseEntity<Reply> refused : List.of(account.account(request), account.challenge(step, request),
                account.codes(step, request), account.remove(new PlatformAccountController.Step(visit,
                        laptop.credentialId, null), request))) {
            assertThat(refused.getStatusCode().value()).isEqualTo(401);
            assertThat(refused.getBody().error()).isEqualTo("verification_needed");
        }

        now.set(login.plus(Duration.ofMinutes(10)));
        Map<String, Object> made = new HashMap<>(new TestPasskey("localhost", ISSUER, 0)
                .madeFor(asked.get("challenge").asString(), TestCapabilities.ADMIN_USER_HANDLE));
        made.putAll(Map.of("visitId", visit, "label", "Phone"));
        assertThat(account.passkey(JSON.convertValue(made, PlatformAccountController.MadePasskey.class), request)
                .getStatusCode().value()).isEqualTo(200);
        PlatformAccountController.Step stored =
                new PlatformAccountController.Step(visit, null, shown.codesId());
        now.set(login.plus(Duration.ofMinutes(35)));
        assertThat(account.stored(stored, request).getBody().error()).as("30 minutes after they were shown")
                .isEqualTo("codes_replaced");
        now.set(login.plus(Duration.ofMinutes(35)).minusSeconds(1));
        assertThat(account.stored(stored, request).getStatusCode().value()).isEqualTo(200);
    }

    @Test
    void theAddressIsThePlatformsOwnPage() {
        Browser.Response page = new Page().browser.get(ISSUER + "/auth/platform/account");

        assertThat(page.status()).isEqualTo(200);
        assertThat(page.header("Referrer-Policy")).isEqualTo("no-referrer");
    }

    private TestPasskey registered(int kind, String label) {
        TestPasskey key = new TestPasskey("localhost", ISSUER, kind);
        identities.passkeys.put(key.credentialId, key.registeredFor(TestCapabilities.ADMIN_ID));
        identities.labels.put(key.credentialId, label);
        key.namedOwner = key.userHandle;
        return key;
    }

    private static List<String> texts(JsonNode array) {
        return StreamSupport.stream(array.spliterator(), false).map(JsonNode::asString).toList();
    }

    /** The page in one tab: it knows its visit and the CSRF token. */
    private static final class Page {

        private final Browser browser;
        private String csrf = "";
        private String visitId;

        Page() {
            this(new Browser("198.51.100." + ADDRESSES.incrementAndGet()));
        }

        Page(Browser browser) {
            this.browser = browser;
        }

        /** Signs in and loads the page anew; returns what the login said. */
        JsonNode signIn(TestPasskey passkey) {
            JsonNode asked = browser.get(LOGIN).json();
            Browser.Response signedIn = browser.post(LOGIN, passkey.sign(asked.at("/publicKey/challenge").asString()),
                    "X-CSRF-TOKEN", asked.get("csrfToken").asString());
            assertThat(signedIn.status()).as(signedIn.body()).isEqualTo(200);
            account();
            return signedIn.json();
        }

        Browser.Response signOut() {
            String token = browser.get(ISSUER + "/bff/platform/session").json().get("csrfToken").asString();
            return browser.post(ISSUER + "/bff/platform/logout", "{}", "X-Brix-CSRF", token);
        }

        JsonNode account() {
            JsonNode account = good(browser.get(ACCOUNT));
            csrf = account.get("csrfToken").asString();
            visitId = account.get("visitId").asString();
            return account;
        }

        JsonNode challenge() {
            return good(post("/challenge", Map.of())).get("publicKey");
        }

        Browser.Response add(JsonNode asked, TestPasskey passkey, String label) {
            Map<String, Object> made = new HashMap<>(passkey.madeFor(asked.get("challenge").asString(),
                    asked.at("/user/id").asString()));
            made.put("label", label);
            return post("/passkey", made);
        }

        Browser.Response remove(TestPasskey passkey) {
            return post("/passkey/removal", Map.of("passkeyId", passkey.credentialId));
        }

        JsonNode codes() {
            return good(post("/codes", Map.of()));
        }

        Browser.Response stored(JsonNode shown) {
            return post("/codes/stored", Map.of("codesId", shown.get("codesId").asString()));
        }

        Browser.Response post(String step, Map<String, ?> body) {
            Map<String, Object> request = new HashMap<>(body);
            if (visitId != null) {
                request.put("visitId", visitId);
            }
            return browser.post(ACCOUNT + step, JSON.writeValueAsString(request), "X-CSRF-TOKEN", csrf);
        }

        private static JsonNode good(Browser.Response response) {
            assertThat(response.status()).as(response.body()).isEqualTo(200);
            return response.json();
        }
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    @Import(TestCapabilities.class)
    static class TestApplication {
    }
}
