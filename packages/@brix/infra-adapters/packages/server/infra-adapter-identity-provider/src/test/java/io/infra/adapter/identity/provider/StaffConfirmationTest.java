package io.infra.adapter.identity.provider;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import tools.jackson.databind.JsonNode;

import io.infra.adapter.identity.provider.bff.BffCookies;
import io.infra.adapter.identity.provider.bff.BffSession;
import io.infra.adapter.identity.provider.bff.BffSessionStore;

/**
 * Before a sensitive operation the staff console opens a window in which whoever is signed in gives both factors again
 * (root BRX-RS-SECURITY-015, identity-auth BRX-IA-MFA-004). They stay who and where they are; only the proof is new.
 * How many tries they have is in {@link LoginLimitsTest}.
 */
@SpringBootTest(classes = IdentityProviderFlowTest.TestApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.DEFINED_PORT)
class StaffConfirmationTest {

    private static final int PORT = IdentityProviderFlowTest.freePort();
    private static final String ISSUER = "http://localhost:" + PORT;
    private static final AtomicInteger ADDRESSES = new AtomicInteger();
    /** The doubles take any code 1xxxxx for right, once. */
    private static final AtomicInteger CODES = new AtomicInteger(120_000);

    @DynamicPropertySource
    static void provider(DynamicPropertyRegistry registry) {
        registry.add("server.port", () -> PORT);
        registry.add("brix.identity-provider.enabled", () -> "true");
        registry.add("brix.identity-provider.issuer", () -> ISSUER);
        // The browsers come through a proxy on this machine.
        registry.add("server.forward-headers-strategy", () -> "native");
    }

    @Autowired
    TestCapabilities.FakeTenants tenants;

    @Autowired
    TestCapabilities.FakeIdentities identities;

    BffSessionStore sessions;

    @Autowired
    void sessionsOf(IdentityProviderAutoConfiguration.ConsoleBffs bffs) {
        sessions = bffs.tenant().sessions();
    }

    @BeforeEach
    void reset() {
        tenants.active = true;
        tenants.unavailable = false;
        tenants.reverified.clear();
        tenants.invitationAccepted = false;
        tenants.ownerElsewhere = false;
        identities.status = "ACTIVE";
        identities.staffEmailOf = TestCapabilities.STAFF_ID;
    }

    @Test
    void whoIsSignedInConfirmsItWithBothFactorsAndStaysInTheTenant() throws InterruptedException {
        Browser browser = signedIn(TestCapabilities.MULTI_EMAIL, "Hospital");
        String beforeId = browser.cookies.get(BffCookies.SESSION);
        BffSession before = session(browser);
        secondAfter(before);

        assertThat(browser.post(ISSUER + "/auth/api/verify", "{}").status()).as("CSRF is required").isEqualTo(403);
        Browser.Response asked = step(browser, "verify", "{}");
        assertThat(asked.status()).isEqualTo(200);
        assertThat(asked.json().get("step").asString()).isEqualTo("password");
        assertThat(asked.json().get("confirmation").get("account").asString()).as("the page does not ask who it is")
                .isEqualTo(TestCapabilities.MULTI_EMAIL);
        assertThat(asked.json().propertyNames()).containsOnly("step", "confirmation");
        assertThat(asked.json().get("confirmation").propertyNames()).as("nothing else of the session")
                .containsOnly("account", "contextId");
        Browser elsewhere = browser();
        elsewhere.cookies.put(BffCookies.SESSION, beforeId);
        assertThat(step(elsewhere, "verify", "{}").status()).isEqualTo(200);
        assertThat(elsewhere.cookies).as("nothing is kept before the right password")
                .doesNotContainKey(IdentityProviderAutoConfiguration.LOGIN_SESSION_COOKIE);

        assertThat(confirmPassword(browser, TestCapabilities.MULTI_CONTEXT_B, "not the password").status()).isEqualTo(401);
        assertThat(stepOf(confirmPassword(browser, TestCapabilities.MULTI_CONTEXT_B, TestCapabilities.STAFF_PASSWORD))).isEqualTo("totp");
        assertThat(confirmCode(browser, "000000").status()).isEqualTo(401);
        assertThat(tenants.reverified).as("nothing is confirmed before the second factor").isEmpty();
        assertThat(session(browser)).as("the console goes on meanwhile").isEqualTo(before);

        String login = browser.cookies.get(IdentityProviderAutoConfiguration.LOGIN_SESSION_COOKIE);
        Browser.Response done = confirmCode(browser);
        assertThat(done.status()).isEqualTo(200);
        assertThat(stepOf(done)).as("nobody chooses a tenant again").isEqualTo("done");
        assertThat(done.json().get("continueUrl").asString()).isEqualTo(ISSUER + "/bff/login?returnTo=/auth/verified");
        assertThat(tenants.reverified).as("identity-auth BRX-IA-AUDIT-001").containsExactly("9 in 43");
        assertThat(browser.cookies.get(IdentityProviderAutoConfiguration.LOGIN_SESSION_COOKIE))
                .as("the login session with the new proof has a new ID").isNotEqualTo(login);

        assertThat(land(browser, done.json().get("continueUrl").asString())).isEqualTo(ISSUER + "/auth/verified");
        BffSession after = session(browser);
        assertThat(after.authTime()).isGreaterThan(before.authTime());
        assertThat(after.acr()).isEqualTo("brix:aal2");
        assertThat(after.subject()).isEqualTo(before.subject());
        assertThat(after.contextId()).isEqualTo(before.contextId());
        assertThat(sessions.find(beforeId)).as("the new session replaces the one before").isEmpty();
    }

    /** The answer is the same whatever ended the session, and a caller whom nobody knows takes no memory. */
    @Test
    void whoIsNotSignedInHasNothingToConfirm() {
        Browser stranger = browser();
        Browser.Response refused = step(stranger, "verify", "{}");
        assertThat(refused.status()).isEqualTo(401);
        assertThat(stepOf(refused)).isEqualTo("not-confirmed");
        assertThat(refused.json().get("error").asString()).isEqualTo("not_signed_in");
        assertThat(stranger.cookies).doesNotContainKey(IdentityProviderAutoConfiguration.LOGIN_SESSION_COOKIE);

        Browser signedOut = signedIn(TestCapabilities.STAFF_EMAIL, null);
        String session = signedOut.cookies.get(BffCookies.SESSION);
        String csrf = signedOut.get(ISSUER + "/bff/session").json().get("csrfToken").asString();
        assertThat(signedOut.post(ISSUER + "/bff/logout", "{}", "X-Brix-CSRF", csrf).status()).isEqualTo(200);
        signedOut.cookies.put(BffCookies.SESSION, session);
        assertThat(step(signedOut, "verify", "{}").body()).isEqualTo(refused.body());

        Browser closed = signedIn(TestCapabilities.STAFF_EMAIL, null);
        identities.status = "DISABLED";
        assertThat(step(closed, "verify", "{}").body()).as("an account that is closed").isEqualTo(refused.body());
    }

    /** Multi-tenant §8.1: the membership counts as it is when the proof is complete. */
    @Test
    void whoHasLeftTheTenantMeanwhileConfirmsNothing() throws InterruptedException {
        Browser browser = signedIn(TestCapabilities.STAFF_EMAIL, null);
        BffSession before = session(browser);
        secondAfter(before);
        step(browser, "verify", "{}");
        confirmPassword(browser, TestCapabilities.CONTEXT_ID, TestCapabilities.STAFF_PASSWORD);
        tenants.active = false;

        Browser.Response refused = confirmCode(browser);

        assertThat(refused.status()).isEqualTo(401);
        assertThat(stepOf(refused)).isEqualTo("not-confirmed");
        assertThat(refused.json().get("error").asString()).isEqualTo("not_signed_in");
        assertThat(tenants.reverified).isEmpty();
        assertThat(confirmCode(browser).json().get("error").asString()).as("it is over").isEqualTo("step_expired");
        tenants.active = true;
        land(browser, ISSUER + "/bff/login");
        assertThat(session(browser).authTime()).as("the login is still the one before").isEqualTo(before.authTime());
    }

    /** Identity-auth BRX-IA-AUDIT-001: what cannot be put on record has not happened. */
    @Test
    void aConfirmationThatCannotBeRecordedIsNone() throws InterruptedException {
        Browser browser = signedIn(TestCapabilities.STAFF_EMAIL, null);
        BffSession before = session(browser);
        secondAfter(before);
        step(browser, "verify", "{}");
        confirmPassword(browser, TestCapabilities.CONTEXT_ID, TestCapabilities.STAFF_PASSWORD);
        tenants.unavailable = true;

        assertThat(confirmCode(browser).status()).isEqualTo(503);

        tenants.unavailable = false;
        land(browser, ISSUER + "/bff/login");
        assertThat(session(browser).authTime()).as("the login is still the one before").isEqualTo(before.authTime());
        assertThat(stepOf(confirmCode(browser))).as("the next code does it").isEqualTo("done");
    }

    /** What is typed for one of two tabs completes nothing in the other, whichever of them was first. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aConfirmationAndAnInvitationOfAnotherTabKeepApart(boolean invitedFirst) {
        tenants.ownerElsewhere = true;
        Browser browser = signedIn(TestCapabilities.OWNER_EMAIL, null);
        if (invitedFirst) {
            assertThat(stepOf(openInvitation(browser))).isEqualTo("password");
        }
        step(browser, "verify", "{}");
        confirmPassword(browser, TestCapabilities.OWNER_CONTEXT, TestCapabilities.STAFF_PASSWORD);
        if (!invitedFirst) {
            assertThat(stepOf(openInvitation(browser))).isEqualTo("password");
        }
        String invitation = "{\"invitationId\":\""
                + browser.get(ISSUER + "/auth/api/invitation").json().at("/invitation/id").asString() + "\",";
        assertThat(stepOf(step(browser, "invitation/password",
                invitation + "\"password\":\"" + TestCapabilities.STAFF_PASSWORD + "\"}"))).isEqualTo("totp");

        Browser.Response confirmed = confirmCode(browser);
        assertThat(confirmed.json().get("continueUrl").asString()).endsWith("/bff/login?returnTo=/auth/verified");
        assertThat(tenants.reverified).containsExactly("20 in 42");
        assertThat(tenants.invitationAccepted).as("the window is not where they agree to that").isFalse();

        assertThat(stepOf(step(browser, "invitation/totp", invitation + "\"code\":\"" + CODES.incrementAndGet() + "\"}")))
                .as("the tab of the invitation goes on").isEqualTo("done");
        assertThat(tenants.invitationAccepted).isTrue();
        assertThat(tenants.reverified).as("and that confirmed nothing").hasSize(1);
    }

    /** A login in place of the confirmation would leave it off the record. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aConfirmationAndALoginOfAnotherTabKeepApart(boolean loginFirst) {
        Browser browser = signedIn(TestCapabilities.MULTI_EMAIL, "Hospital");
        step(browser, "sign-out", "{}");
        browser.csrf = null;
        browser.get(browser.get(ISSUER + "/bff/login?returnTo=/tenant/members").location(), "Accept", "text/html");
        if (loginFirst) {
            step(browser, "identify", "{\"identifier\":\"" + TestCapabilities.STAFF_EMAIL + "\"}");
        }
        step(browser, "verify", "{}");
        confirmPassword(browser, TestCapabilities.MULTI_CONTEXT_B, TestCapabilities.STAFF_PASSWORD);
        if (!loginFirst) {
            JsonNode state = browser.get(ISSUER + "/auth/api/state").json();
            assertThat(stepOf(state)).as("the login page starts from the beginning").isEqualTo("identify");
            assertThat(state.get("confirmation")).isNull();
            step(browser, "identify", "{\"identifier\":\"" + TestCapabilities.STAFF_EMAIL + "\"}");
        }
        assertThat(stepOf(password(browser, TestCapabilities.STAFF_PASSWORD))).isEqualTo("totp");

        assertThat(stepOf(confirmCode(browser))).as("no choice of a tenant").isEqualTo("done");
        assertThat(tenants.reverified).containsExactly("9 in 43");

        assertThat(code(browser).json().get("continueUrl").asString())
                .as("the login goes on, by a request that is not over").isEqualTo(ISSUER + "/bff/login");
        assertThat(tenants.reverified).hasSize(1);
    }

    /** Whoever goes to another tenant meanwhile, or lets somebody else sign in, goes back to the console. */
    @Test
    void aConfirmationCountsForThePersonAndTheTenantItBeganWith() {
        Browser browser = signedIn(TestCapabilities.MULTI_EMAIL, "Hospital");
        step(browser, "verify", "{}");
        confirmPassword(browser, TestCapabilities.MULTI_CONTEXT_B, TestCapabilities.STAFF_PASSWORD);
        String csrf = browser.get(ISSUER + "/bff/session").json().get("csrfToken").asString();
        Browser.Response started = browser.post(ISSUER + "/bff/switch",
                "{\"contextId\":\"" + TestCapabilities.MULTI_CONTEXT_A + "\"}", "X-Brix-CSRF", csrf);
        browser.get(browser.get(started.json().get("redirect").asString(), "Accept", "text/html").location());
        assertThat(session(browser).contextId()).isEqualTo(TestCapabilities.MULTI_CONTEXT_A);
        assertSessionChanged(confirmCode(browser));
        assertThat(confirmCode(browser).json().get("error").asString()).as("it is over").isEqualTo("step_expired");
        assertSessionChanged(confirmPassword(browser, TestCapabilities.MULTI_CONTEXT_B, TestCapabilities.STAFF_PASSWORD));

        confirmPassword(browser, TestCapabilities.MULTI_CONTEXT_A, TestCapabilities.STAFF_PASSWORD);
        browser.cookies.put(BffCookies.SESSION, signedIn(TestCapabilities.STAFF_EMAIL, null).cookies.get(BffCookies.SESSION));
        assertSessionChanged(confirmCode(browser));
        assertSessionChanged(confirmPassword(browser, TestCapabilities.MULTI_CONTEXT_A, TestCapabilities.STAFF_PASSWORD));
        assertThat(tenants.reverified).isEmpty();
    }

    /** Who confirms it is known by their session, not by an email that somebody else may have by now. */
    @Test
    void whoeverHasTheirEmailNowIsNotWhoConfirms() {
        Browser browser = signedIn(TestCapabilities.STAFF_EMAIL, null);
        identities.staffEmailOf = TestCapabilities.OWNER_ID;

        confirmPassword(browser, TestCapabilities.CONTEXT_ID, TestCapabilities.STAFF_PASSWORD);

        assertThat(stepOf(confirmCode(browser))).isEqualTo("done");
        assertThat(tenants.reverified).containsExactly("7 in 42");
    }

    /** A browser whose user is signed in to the console, in that tenant when they are in several. */
    private static Browser signedIn(String email, String tenantName) {
        Browser browser = browser();
        browser.get(browser.get(ISSUER + "/bff/login").location(), "Accept", "text/html");
        step(browser, "identify", "{\"identifier\":\"" + email + "\"}");
        password(browser, TestCapabilities.STAFF_PASSWORD);
        Browser.Response answer = code(browser);
        if (tenantName != null) {
            for (JsonNode option : answer.json().get("options")) {
                if (tenantName.equals(option.get("tenantName").asString())) {
                    answer = step(browser, "select", "{\"ticket\":\"" + option.get("ticket").asString() + "\"}");
                }
            }
        }
        browser.get(browser.get(answer.json().get("continueUrl").asString(), "Accept", "text/html").location());
        assertThat(browser.cookies).containsKey(BffCookies.SESSION);
        return browser;
    }

    private static Browser browser() {
        return new Browser("203.0.113." + ADDRESSES.incrementAndGet());
    }

    private BffSession session(Browser browser) {
        return sessions.find(browser.cookies.get(BffCookies.SESSION)).orElseThrow();
    }

    /** Where the browser lands with the login that it has. */
    private static String land(Browser browser, String login) {
        return browser.get(browser.get(browser.get(login).location(), "Accept", "text/html").location()).location();
    }

    /** Another tab opens the link of an invitation that is for {@link TestCapabilities#OWNER_EMAIL}. */
    private static Browser.Response openInvitation(Browser browser) {
        return step(browser, "invitation", "{\"token\":\"" + TestCapabilities.INVITATION_TOKEN + "\"}");
    }

    /** The first factor, on the page that began for that member. */
    private static Browser.Response confirmPassword(Browser browser, String contextId, String password) {
        return step(browser, "verify/password", "{\"contextId\":\"" + contextId + "\",\"password\":\"" + password + "\"}");
    }

    private static Browser.Response confirmCode(Browser browser) {
        return confirmCode(browser, String.valueOf(CODES.incrementAndGet()));
    }

    private static Browser.Response confirmCode(Browser browser, String code) {
        return step(browser, "verify/totp", "{\"code\":\"" + code + "\"}");
    }

    private static Browser.Response password(Browser browser, String password) {
        return step(browser, "password", "{\"password\":\"" + password + "\"}");
    }

    /** The next right code. */
    private static Browser.Response code(Browser browser) {
        return code(browser, String.valueOf(CODES.incrementAndGet()));
    }

    private static Browser.Response code(Browser browser, String code) {
        return step(browser, "totp", "{\"code\":\"" + code + "\"}");
    }

    private static Browser.Response step(Browser browser, String step, String body) {
        if (browser.csrf == null) {
            browser.csrf = browser.get(ISSUER + "/auth/api/state").json().get("csrfToken").asString();
        }
        return browser.post(ISSUER + "/auth/api/" + step, body, "X-CSRF-TOKEN", browser.csrf);
    }

    private static void assertSessionChanged(Browser.Response refused) {
        assertThat(refused.status()).isEqualTo(409);
        assertThat(stepOf(refused)).isEqualTo("not-confirmed");
        assertThat(refused.json().get("error").asString()).isEqualTo("session_changed");
    }

    private static String stepOf(Browser.Response answer) {
        return stepOf(answer.json());
    }

    private static String stepOf(JsonNode answer) {
        return answer.get("step").asString();
    }

    /** Waits until a proof given now would have another time than that of the session, which counts in seconds. */
    private static void secondAfter(BffSession session) throws InterruptedException {
        Thread.sleep(Math.max(0, (session.authTime() + 1) * 1000 - System.currentTimeMillis()) + 1);
    }
}
