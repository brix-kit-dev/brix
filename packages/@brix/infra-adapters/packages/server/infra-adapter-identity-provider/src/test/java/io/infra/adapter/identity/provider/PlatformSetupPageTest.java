package io.infra.adapter.identity.provider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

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
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import io.infra.adapter.identity.provider.login.PlatformSetupController;
import io.runtime.sdk.capability.IdentityAccountCapability.NewPlatformPasskey;
import io.runtime.sdk.capability.IdentityAccountCapability.PlatformSetupCompletion;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The setup of a platform administrator on the hosted page (identity-auth {@code BRX-IA-ONBOARD-001} and
 * {@code BRX-IA-ONBOARD-003}; M1 slice 4, point 7), over real HTTP from the link to the first login.
 */
@SpringBootTest(classes = PlatformSetupPageTest.TestApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.DEFINED_PORT)
@ExtendWith(OutputCaptureExtension.class)
class PlatformSetupPageTest {

    private static final int PORT = IdentityProviderFlowTest.freePort();
    private static final String ISSUER = "http://localhost:" + PORT;
    private static final String SETUP = ISSUER + "/auth/api/platform/setup";
    private static final String LOGIN = ISSUER + "/auth/api/platform/login";
    /** Every test has its own: how often a link is opened, and with how many wrong codes, is counted. */
    private final String link = "the-token-of-" + UUID.randomUUID();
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

    @Autowired
    TestCapabilities.InMemoryStateStore store;

    @BeforeEach
    void anAdministratorWithALink() {
        identities.adminStatus = "PENDING_SETUP";
        identities.administrators.clear();
        identities.administrators.add(TestCapabilities.ADMIN_ID);
        identities.unavailable = false;
        identities.platformAuditFails = false;
        identities.platformAudit.clear();
        identities.passkeys.clear();
        identities.platformSetups.clear();
        identities.platformLinks.clear();
        identities.platformLinks.add(link);
        identities.afterPlatformSetup = () -> { };
    }

    @Test
    void aLinkMakesAnAdministratorWithTwoPasskeysAndRecoveryCodes(CapturedOutput output) {
        Page page = new Page();
        assertThat(page.state().get("step").asString()).isEqualTo("start");
        assertThat(page.browser.cookies).as("who only looks has no session").doesNotContainKey("__Host-brix-idp");

        JsonNode opened = page.open(link);
        assertThat(opened.get("step").asString()).isEqualTo("passkeys");
        assertThat(opened.get("email").asString()).isEqualTo(TestCapabilities.ADMIN_EMAIL);
        assertThat(opened.get("firstSetup").asBoolean()).isTrue();
        assertThat(opened.get("passkeys")).isEmpty();

        JsonNode asked = page.challenge();
        assertThat(asked.at("/rp/id").asString()).isEqualTo("localhost");
        assertThat(asked.at("/user/id").asString()).isEqualTo(TestCapabilities.ADMIN_USER_HANDLE);
        assertThat(asked.at("/user/name").asString()).isEqualTo(TestCapabilities.ADMIN_EMAIL);
        assertThat(asked.at("/authenticatorSelection/userVerification").asString()).isEqualTo("required");
        assertThat(asked.at("/authenticatorSelection/residentKey").asString()).isEqualTo("required");
        assertThat(asked.get("attestation").asString()).isEqualTo("none");
        assertThat(asked.get("timeout").asLong()).isEqualTo(300_000);
        assertThat(asked.get("excludeCredentials")).isEmpty();
        assertThat(asked.get("pubKeyCredParams").findValues("alg").toString()).contains("-7").contains("-257");
        TestPasskey laptop = passkey(TestPasskey.SYNCHRONIZED);
        assertThat(page.made(asked, laptop, " Laptop ").at("/passkeys/0").asString()).isEqualTo("Laptop");

        JsonNode second = page.challenge();
        assertThat(second.at("/excludeCredentials/0/id").asString()).as("not on the same device again")
                .isEqualTo(laptop.credentialId);
        assertThat(second.get("challenge")).isNotEqualTo(asked.get("challenge"));
        TestPasskey key = passkey(0);
        key.transports = List.of("usb", "one-that-comes-later", "no transport");
        key.counter = 7;
        assertThat(page.made(second, key, "Security key").get("passkeys")).hasSize(2);
        assertThat(page.post("/challenge", Map.of()).status()).as("two are enough here").isEqualTo(409);

        JsonNode shown = page.codes();
        assertThat(shown.get("codes")).hasSize(10);
        assertThat(identities.platformAudit).as("nothing is set up before the person has stored the codes").isEmpty();
        assertThat(page.complete(shown).get("step").asString()).isEqualTo("done");

        PlatformSetupCompletion setup = identities.platformSetups.get(0);
        assertThat(setup.setupToken()).isEqualTo(link);
        assertThat(setup.recoveryCodes()).isEqualTo(texts(shown.get("codes")));
        assertThat(setup.clientIp()).isEqualTo(page.browser.address);
        assertThat(setup.passkeys()).extracting(NewPlatformPasskey::credentialId, NewPlatformPasskey::label,
                        NewPlatformPasskey::signatureCount, NewPlatformPasskey::backupEligible)
                .containsExactly(tuple(laptop.credentialId, "Laptop", 0L, true),
                        tuple(key.credentialId, "Security key", 7L, false));
        assertThat(setup.passkeys().get(1).transports()).as("a transport that nobody knows yet is kept")
                .containsExactlyInAnyOrder("usb", "one-that-comes-later");
        assertThat(page.state().get("step").asString()).isEqualTo("done");
        key.counter++;
        for (TestPasskey passkey : List.of(laptop, key)) {
            assertThat(signIn(passkey)).as("it signs in").isEqualTo(200);
        }

        String answers = String.join("\n", page.browser.received);
        assertThat(answers).doesNotContain(link);
        assertThat(output.getAll()).doesNotContain(link);
        for (String code : texts(shown.get("codes"))) {
            assertThat(answers.split(code, -1)).as("a code is shown once").hasSize(2);
            assertThat(output.getAll()).doesNotContain(code);
        }
        assertThat(store.dump()).doesNotContain(link);
    }

    @Test
    void aLinkThatOpensNoSetupIsRefusedAndOpeningOneUsesNothingUp() {
        Page page = new Page();
        page.state();
        for (String token : List.of("", " ", "A".repeat(513))) {
            assertThat(page.post("", Map.of("token", token)).status()).as(token).isEqualTo(400);
        }
        assertThat(page.post("", Map.of()).status()).isEqualTo(400);
        assertThat(identities.platformAudit).as("none of this was a link").isEmpty();
        Browser.Response unknown = page.post("", Map.of("token", "another-token"));
        assertThat(unknown.status()).isEqualTo(404);
        assertThat(unknown.body()).isEqualTo("{\"error\":\"setup_invalid\"}");
        assertThat(identities.platformAudit).containsExactly("setup refused " + page.browser.address);
        assertThat(page.browser.cookies).as("nor has it a session").doesNotContainKey("__Host-brix-idp");

        page.open(link);
        page.open(link);
        assertThat(new Page().open(link).get("step").asString()).isEqualTo("passkeys");
        assertThat(identities.platformLinks).containsExactly(link);

        page.csrf = "another";
        assertThat(page.post("", Map.of("token", link)).status()).isEqualTo(403);
    }

    /** Both tabs have the same session: whoever began last goes on, and the other is told so. */
    @Test
    void ofTwoTabsTheOneThatBeganLaterGoesOn() {
        Page earlier = new Page();
        earlier.open(link);
        earlier.made(earlier.challenge(), passkey(TestPasskey.SYNCHRONIZED), "Laptop");
        JsonNode shown = earlier.codes();
        Page later = new Page(earlier.browser);
        later.open(link);

        for (String step : List.of("/challenge", "/passkey", "/codes", "/complete")) {
            Browser.Response refused = earlier.post(step, Map.of("codesId", shown.get("codesId").asString()));
            assertThat(refused.status()).as(step).isEqualTo(409);
            assertThat(refused.body()).as(step).isEqualTo("{\"error\":\"setup_superseded\"}");
        }
        assertThat(identities.platformSetups).isEmpty();

        TestPasskey passkey = passkey(TestPasskey.SYNCHRONIZED);
        later.made(later.challenge(), passkey, "Laptop");
        assertThat(later.complete(later.codes()).get("step").asString()).isEqualTo("done");
        assertThat(identities.passkeys).containsOnlyKeys(passkey.credentialId);
    }

    /** The codes that were shown before are no longer those that will be set up. */
    @Test
    void aPageThatIsLoadedAgainGoesOnWithNewCodes() {
        Page page = new Page();
        page.open(link);
        page.made(page.challenge(), passkey(TestPasskey.SYNCHRONIZED), "Laptop");
        assertThat(page.state().get("codesShown").asBoolean()).isFalse();
        JsonNode before = page.codes();

        Page again = new Page(page.browser);
        JsonNode state = again.state();
        assertThat(state.get("step").asString()).isEqualTo("passkeys");
        assertThat(state.at("/passkeys/0").asString()).isEqualTo("Laptop");
        assertThat(state.get("codesShown").asBoolean()).isTrue();
        JsonNode after = again.codes();
        assertThat(texts(after.get("codes"))).doesNotContainAnyElementsOf(texts(before.get("codes")));

        Browser.Response refused = page.post("/complete", Map.of("codesId", before.get("codesId").asString()));
        assertThat(refused.status()).isEqualTo(409);
        assertThat(refused.body()).isEqualTo("{\"error\":\"codes_replaced\"}");
        assertThat(again.complete(after).get("step").asString()).isEqualTo("done");
        assertThat(identities.platformSetups.get(0).recoveryCodes()).isEqualTo(texts(after.get("codes")));
    }

    /** Whoever was told to keep the codes, and then opened the link again, hears that they do not count any more. */
    @Test
    void aLinkThatIsOpenedAgainSaysThatCodesWereShownBefore() {
        Page page = new Page();
        assertThat(page.open(link).get("codesShown").asBoolean()).isFalse();
        page.made(page.challenge(), passkey(0), "Key");
        JsonNode shown = page.codes();
        identities.platformAuditFails = true;
        assertUnavailable(page.post("/complete", Map.of("codesId", shown.get("codesId").asString())));
        identities.platformAuditFails = false;

        assertThat(page.open(link).get("codesShown").asBoolean()).isTrue();
        assertThat(page.open(link).get("codesShown").asBoolean()).as("whatever was opened in between").isTrue();
        page.made(page.challenge(), passkey(0), "Key");
        page.complete(page.codes());
        identities.platformLinks.add("the next " + link);
        assertThat(page.open("the next " + link).get("codesShown").asBoolean()).as("those are in force").isFalse();
    }

    /** One browser is in one setup, so the page is told which one that is, also when it is complete. */
    @Test
    void theAnswerSaysWhichSetupItIsAbout() {
        Page page = new Page();
        String setupId = page.open(link).get("setupId").asString();
        assertThat(page.state().get("setupId").asString()).isEqualTo(setupId);
        page.made(page.challenge(), passkey(0), "Key");
        page.complete(page.codes());

        JsonNode done = page.state();
        assertThat(done.get("step").asString()).isEqualTo("done");
        assertThat(done.path("setupId").asString()).isEqualTo(setupId);
    }

    @Test
    void aPasskeyThatIsNotGoodIsNotTaken(CapturedOutput output) {
        Map<String, Consumer<TestPasskey>> wrong = new LinkedHashMap<>();
        wrong.put("another site's page", key -> key.origin = "https://console.example.org");
        wrong.put("a passkey for another domain", key -> key.rpId = "example.org");
        wrong.put("nobody was verified", key -> key.flags &= ~TestPasskey.VERIFIED);
        wrong.put("nobody was there", key -> key.flags &= ~TestPasskey.PRESENT);
        wrong.put("a login", key -> key.typeWhenMade = "webauthn.get");
        Page page = new Page();
        page.open(link);
        wrong.forEach((what, change) -> {
            TestPasskey key = passkey(TestPasskey.SYNCHRONIZED);
            change.accept(key);
            assertRefused(what, page, page.request(page.challenge(), key, "Laptop"));
        });

        TestPasskey passkey = passkey(TestPasskey.SYNCHRONIZED);
        Map<String, Object> renamed = page.request(page.challenge(), passkey, "Laptop");
        renamed.put("id", passkey(0).credentialId);
        assertRefused("another name than the passkey's own", page, renamed);

        JsonNode first = page.challenge();
        page.challenge();
        assertRefused("for a challenge that was replaced", page, page.request(first, passkey, "Laptop"));

        Map<String, Object> good = page.request(page.challenge(), passkey, "Laptop");
        for (String label : List.of("", " ", "\u3000", "A".repeat(65), "Lap\ntop")) {
            good.put("label", label);
            assertThat(page.post("/passkey", good).status()).as("label " + label).isEqualTo(400);
        }
        good.put("label", "\uD83D\uDD11".repeat(64));
        assertThat(page.post("/passkey", good).status()).as("the wrong labels cost no challenge").isEqualTo(200);
        assertRefused("the same again", page, good);
        assertThat(output.getAll().split("event=identity.platform_setup.passkey_refused identity="
                + TestCapabilities.ADMIN_ID + " source=" + page.browser.address, -1)).hasSize(9);
    }

    private static void assertRefused(String what, Page page, Map<String, Object> request) {
        int before = page.state().get("passkeys").size();
        Browser.Response refused = page.post("/passkey", request);
        assertThat(refused.status()).as(what).isEqualTo(400);
        assertThat(refused.body()).as(what).isEqualTo("{\"error\":\"passkey_refused\"}");
        assertThat(page.state().get("passkeys")).as(what).hasSize(before);
    }

    @Test
    void aChallengeRunsOutAndSoDoesTheSetup() {
        AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2027-01-04T09:00:00Z"));
        Clock clock = new Clock() {
            @Override
            public Instant instant() {
                return now.get();
            }

            @Override
            public ZoneOffset getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(java.time.ZoneId zone) {
                return this;
            }
        };
        PlatformSetupController setup = new PlatformSetupController(identities, ISSUER, "localhost",
                Duration.ofMinutes(30), Duration.ofMinutes(15), clock);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setSession(new MockHttpSession());
        String id = setup.start(new PlatformSetupController.Link(link), request).getBody().setupId();

        for (int minutes : new int[] {7, 5}) {
            JsonNode asked = setup.challenge(new PlatformSetupController.Step(id, null), request).getBody().publicKey();
            now.set(now.get().plus(Duration.ofMinutes(minutes)));
            Map<String, Object> made = new HashMap<>(passkey(0).madeFor(asked.get("challenge").asString(),
                    TestCapabilities.ADMIN_USER_HANDLE));
            made.putAll(Map.of("setupId", id, "label", "Key"));
            assertThat(setup.passkey(JSON.convertValue(made, PlatformSetupController.MadePasskey.class), request)
                    .getStatusCode().value()).as(minutes + " minutes later").isEqualTo(minutes == 5 ? 200 : 400);
        }

        now.set(now.get().plus(Duration.ofMinutes(18)));
        assertThat(setup.state(request).getBody().step()).as("after 30 minutes").isEqualTo("passkeys");
        now.set(now.get().plusSeconds(1));
        assertThat(setup.codes(new PlatformSetupController.Step(id, null), request).getBody().error())
                .isEqualTo("setup_expired");
        assertThat(setup.state(request).getBody().step()).isEqualTo("start");
    }

    @Test
    void nothingIsSetUpWithoutAPasskeyAndStoredCodes() {
        Page page = new Page();
        page.state();
        page.setupId = "none";
        assertThat(page.post("/challenge", Map.of()).body()).isEqualTo("{\"error\":\"setup_expired\"}");
        page.open(link);

        assertThat(page.post("/codes", Map.of()).body()).isEqualTo("{\"error\":\"passkey_needed\"}");
        page.made(page.challenge(), passkey(0), "Key");
        assertThat(page.post("/complete", Map.of()).body()).isEqualTo("{\"error\":\"codes_replaced\"}");
        page.codes();
        assertThat(page.post("/complete", Map.of()).body()).isEqualTo("{\"error\":\"codes_replaced\"}");
        assertThat(identities.platformSetups).isEmpty();
    }

    @Test
    void whatWasCompletedIsSaidAgainWhenItsAnswerWasLost() {
        Page page = new Page();
        page.open(link);
        page.made(page.challenge(), passkey(0), "Key");
        JsonNode shown = page.codes();
        identities.afterPlatformSetup = () -> {
            throw new IllegalStateException("The connection broke after the commit");
        };
        assertThat(page.post("/complete", Map.of("codesId", shown.get("codesId").asString())).status()).isEqualTo(503);

        assertThat(page.complete(shown).get("step").asString()).isEqualTo("done");
        assertThat(page.complete(shown).get("step").asString()).as("and once more").isEqualTo("done");
        assertThat(page.post("/challenge", Map.of()).json().get("step").asString()).as("the other tab, too")
                .isEqualTo("done");
        assertThat(identities.platformSetups).hasSize(1);
    }

    /**
     * Whether the Owner did it or not, nobody here knows. The person has stored these codes and said so: were others
     * shown now, they would throw away the ones that work.
     */
    @Test
    void afterACompletionWithoutAnAnswerEveryStepFinishesIt() {
        for (String step : List.of("/challenge", "/passkey", "/codes")) {
            for (boolean committed : List.of(true, false)) {
                String token = link + step + committed;
                identities.platformLinks.add(token);
                Page page = new Page();
                page.open(token);
                page.made(page.challenge(), passkey(0), "Key");
                JsonNode shown = page.codes();
                identities.platformAuditFails = !committed;
                identities.afterPlatformSetup = () -> {
                    throw new IllegalStateException("The connection broke after the commit");
                };
                assertUnavailable(page.post("/complete", Map.of("codesId", shown.get("codesId").asString())));
                identities.platformAuditFails = false;
                identities.afterPlatformSetup = () -> { };

                assertThat(page.state().get("step").asString()).isEqualTo("passkeys");
                assertThat(page.post(step, Map.of()).body()).as(step).isEqualTo("{\"step\":\"done\"}");
                assertThat(identities.platformSetups.get(identities.platformSetups.size() - 1).recoveryCodes())
                        .as(step).isEqualTo(texts(shown.get("codes")));
            }
        }
        assertThat(identities.platformSetups).hasSize(6);
    }

    /** A page that is loaded again does not wait for the answer that the one before it did not wait for. */
    @Test
    void whoGoesOnWhileTheSetupIsBeingCompletedIsDoneToo() throws Exception {
        Page page = new Page();
        page.open(link);
        page.made(page.challenge(), passkey(0), "Key");
        JsonNode shown = page.codes();
        CountDownLatch committed = new CountDownLatch(1);
        CountDownLatch answered = new CountDownLatch(1);
        identities.afterPlatformSetup = () -> {
            committed.countDown();
            arrived(answered);
        };
        Browser sameBrowser = new Browser(page.browser.address);
        sameBrowser.cookies.putAll(page.browser.cookies);
        Page again = new Page(sameBrowser);

        CompletableFuture<JsonNode> first = CompletableFuture.supplyAsync(() -> page.complete(shown));
        try {
            assertThat(arrived(committed)).isTrue();
            assertThat(again.state().get("step").asString()).isEqualTo("passkeys");
            assertThat(again.post("/codes", Map.of()).body()).isEqualTo("{\"step\":\"done\"}");
        } finally {
            answered.countDown();
        }

        assertThat(first.get(20, TimeUnit.SECONDS).get("step").asString()).isEqualTo("done");
        assertThat(identities.platformSetups).hasSize(1);
        assertThat(identities.platformSetups.get(0).recoveryCodes()).isEqualTo(texts(shown.get("codes")));
    }

    private static boolean arrived(CountDownLatch latch) {
        try {
            return latch.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** Whoever stored the codes of this tab hears that those of the other one are in force. */
    @Test
    void aTabWhoseCodesWereReplacedIsToldSoWhenTheSetupIsDone() {
        Page page = new Page();
        page.open(link);
        page.made(page.challenge(), passkey(0), "Key");
        JsonNode replaced = page.codes();
        JsonNode stored = page.codes();

        identities.platformAuditFails = true;
        assertUnavailable(page.post("/complete", Map.of("codesId", stored.get("codesId").asString())));
        identities.platformAuditFails = false;
        for (int i = 0; i < 2; i++) {
            assertThat(page.complete(replaced).toString()).isEqualTo("{\"step\":\"done\",\"otherCodes\":true}");
            assertThat(page.complete(stored).toString()).isEqualTo("{\"step\":\"done\"}");
        }
        assertThat(identities.platformSetups.get(0).recoveryCodes()).isEqualTo(texts(stored.get("codes")));
    }

    /** Whoever was revoked, or completed the link elsewhere, learns it at the end. */
    @Test
    void aLinkThatStopsWorkingMeanwhileCompletesNothing() {
        Page page = new Page();
        page.open(link);
        page.made(page.challenge(), passkey(0), "Key");
        JsonNode shown = page.codes();
        identities.platformLinks.clear();

        Browser.Response refused = page.post("/complete", Map.of("codesId", shown.get("codesId").asString()));
        assertThat(refused.status()).isEqualTo(410);
        assertThat(refused.body()).as("not the word for a link that opens nothing: codes were stored here")
                .isEqualTo("{\"error\":\"setup_void\"}");
        assertThat(page.state().get("step").asString()).isEqualTo("start");
    }

    @Test
    void aPasskeyThatIsRegisteredAlreadyIsMadeAnew() {
        Page page = new Page();
        page.open(link);
        TestPasskey taken = passkey(0);
        page.made(page.challenge(), taken, "Key");
        JsonNode shown = page.codes();
        identities.passkeys.put(taken.credentialId, taken.registeredFor(TestCapabilities.STAFF_ID));

        Browser.Response refused = page.post("/complete", Map.of("codesId", shown.get("codesId").asString()));
        assertThat(refused.status()).isEqualTo(409);
        assertThat(refused.body()).isEqualTo("{\"error\":\"passkey_taken\"}");
        assertThat(page.state().get("passkeys")).isEmpty();
        assertThat(page.state().get("codesShown").asBoolean()).as("those codes are not set up").isTrue();
        page.made(page.challenge(), passkey(0), "Another key");
        assertThat(page.complete(page.codes()).get("step").asString()).isEqualTo("done");
    }

    /** That is no refusal, and what was done so far is still there. */
    @Test
    void anOwnerThatCannotBeAskedMeansLater() {
        Page page = new Page();
        page.state();
        identities.unavailable = true;
        for (int i = 0; i < 25; i++) {
            assertUnavailable(page.post("", Map.of("token", link)));
        }
        identities.unavailable = false;
        identities.platformAuditFails = true;
        assertUnavailable(page.post("", Map.of("token", "another-token")));
        identities.platformAuditFails = false;

        page.open(link);
        page.made(page.challenge(), passkey(0), "Key");
        JsonNode shown = page.codes();
        identities.platformAuditFails = true;
        assertUnavailable(page.post("/complete", Map.of("codesId", shown.get("codesId").asString())));
        identities.platformAuditFails = false;
        assertThat(page.complete(shown).get("step").asString()).isEqualTo("done");
    }

    private static void assertUnavailable(Browser.Response response) {
        assertThat(response.status()).isEqualTo(503);
        assertThat(response.body()).isEqualTo("{\"error\":\"temporarily_unavailable\"}");
    }

    @Test
    void nobodyOpensSetupsWithoutEnd(CapturedOutput output) {
        Page page = new Page();
        page.state();
        for (int i = 0; i < 20; i++) {
            assertThat(page.post("", Map.of("token", "guess-" + i)).status()).isEqualTo(404);
        }
        assertThat(page.post("", Map.of("token", link)).body()).isEqualTo("{\"error\":\"too_many_attempts\"}");
        String said = "event=identity.platform_setup.starts_exhausted source=" + page.browser.address;
        assertThat(output.getAll().split(said, -1)).as("whoever asks why finds it").hasSize(2);
        assertThat(new Page().open(link).get("step").asString()).as("from elsewhere").isEqualTo("passkeys");
    }

    @Test
    void theRequestsKeepTheirSecretsWhenTheyAreLogged() {
        assertThat(new PlatformSetupController.Link(link).toString()).doesNotContain(link);
        Page page = new Page();
        page.open(link);
        page.made(page.challenge(), passkey(0), "Key");
        JsonNode shown = page.codes();
        assertThat(JSON.convertValue(shown, PlatformSetupController.Reply.class).toString())
                .doesNotContain(shown.at("/codes/0").asString());
    }

    /** Whoever planted the session that this browser comes with is not in the setup too (session fixation). */
    @Test
    void theSetupIsInNoSessionThatWasThereBefore() {
        Page page = new Page();
        page.open(link);
        Browser other = new Browser("198.51.100." + ADDRESSES.incrementAndGet());
        other.cookies.putAll(page.browser.cookies);

        page.open(link);

        assertThat(page.state().get("step").asString()).isEqualTo("passkeys");
        assertThat(new Page(other).state().get("step").asString()).isEqualTo("start");
    }

    /** Super-admin §15.5: what the Owner records of a request names that request, and nobody chooses the name. */
    @Test
    void everyRequestHasATraceOfItsOwn() {
        Page page = new Page();
        page.state();
        identities.setupTraces.clear();
        String theirs = "4bf92f3577b34da6a3ce929d0e0e4736";
        for (int i = 0; i < 3; i++) {
            page.browser.post(SETUP, "{\"token\":\"another-token\"}", "X-CSRF-TOKEN", page.csrf,
                    "traceparent", "00-" + theirs + "-00f067aa0ba902b7-01");
        }
        assertThat(identities.setupTraces).hasSize(3).doesNotHaveDuplicates().doesNotContain(theirs)
                .allMatch(trace -> trace.matches("[0-9a-f]{32}"));
    }

    /** The page itself is in the bundle, which these tests do not have. */
    @Test
    void thePageIsOneOfTheHostedOnes() {
        Browser.Response response = new Browser().get(ISSUER + "/auth/platform/setup", "Accept", "text/html");
        assertThat(response.status()).isIn(200, 503);
        assertThat(response.header("content-type")).startsWith("text/");
        assertThat(response.header("referrer-policy")).isEqualTo("no-referrer");
        assertThat(response.header("cache-control")).contains("no-store");
        assertThat(response.header("content-security-policy")).contains("frame-ancestors 'none'");
    }

    private static TestPasskey passkey(int kind) {
        return new TestPasskey("localhost", ISSUER, kind);
    }

    private static List<String> texts(JsonNode array) {
        List<String> texts = new ArrayList<>();
        array.forEach(text -> texts.add(text.asString()));
        return texts;
    }

    private static int signIn(TestPasskey passkey) {
        Browser browser = new Browser("198.51.100." + ADDRESSES.incrementAndGet());
        JsonNode asked = browser.get(LOGIN).json();
        return browser.post(LOGIN, passkey.sign(asked.at("/publicKey/challenge").asString()), "X-CSRF-TOKEN",
                asked.get("csrfToken").asString()).status();
    }

    /** One tab with the setup page. */
    private static final class Page {

        private final Browser browser;
        private String csrf;
        private String setupId;

        Page() {
            this(new Browser("198.51.100." + ADDRESSES.incrementAndGet()));
        }

        Page(Browser browser) {
            this.browser = browser;
        }

        JsonNode state() {
            JsonNode state = browser.get(SETUP).json();
            csrf = state.get("csrfToken").asString();
            setupId = state.path("setupId").asString(setupId);
            return state;
        }

        JsonNode open(String token) {
            state();
            JsonNode opened = good(post("", Map.of("token", token)));
            setupId = opened.get("setupId").asString();
            return opened;
        }

        JsonNode challenge() {
            return good(post("/challenge", Map.of())).get("publicKey");
        }

        JsonNode made(JsonNode asked, TestPasskey passkey, String label) {
            return good(post("/passkey", request(asked, passkey, label)));
        }

        Map<String, Object> request(JsonNode asked, TestPasskey passkey, String label) {
            Map<String, Object> request = new HashMap<>(passkey.madeFor(asked.get("challenge").asString(),
                    asked.at("/user/id").asString()));
            request.put("label", label);
            return request;
        }

        JsonNode codes() {
            return good(post("/codes", Map.of()));
        }

        JsonNode complete(JsonNode shown) {
            return good(post("/complete", Map.of("codesId", shown.get("codesId").asString())));
        }

        Browser.Response post(String step, Map<String, ?> body) {
            Map<String, Object> request = new HashMap<>(body);
            if (setupId != null) {
                request.put("setupId", setupId);
            }
            return browser.post(SETUP + step, JSON.writeValueAsString(request), "X-CSRF-TOKEN", csrf);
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
