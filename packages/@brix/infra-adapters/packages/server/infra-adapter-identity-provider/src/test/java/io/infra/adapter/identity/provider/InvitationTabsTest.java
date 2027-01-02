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

/**
 * Whoever accepts an invitation does it on the page of that invitation (identity-auth BRX-IA-ONBOARD-002), whatever
 * other tabs of their browser have open. What a confirmation has to do with it is in {@link StaffConfirmationTest}.
 */
@SpringBootTest(classes = IdentityProviderFlowTest.TestApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.DEFINED_PORT)
class InvitationTabsTest {

    private static final int PORT = IdentityProviderFlowTest.freePort();
    private static final String ISSUER = "http://localhost:" + PORT;
    private static final AtomicInteger ADDRESSES = new AtomicInteger();
    /** The doubles take any code 1xxxxx for right, once. */
    private static final AtomicInteger CODES = new AtomicInteger(140_000);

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

    @BeforeEach
    void reset() {
        tenants.invitationAccepted = false;
        // Whoever is invited is in another tenant already.
        tenants.ownerElsewhere = true;
    }

    /** Somebody who does not want to join closes the page of the invitation and signs in as on any day. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aLoginAcceptsNoInvitation(boolean invitedFirst) {
        Browser browser = browser();
        String invitation = invitedFirst ? open(browser, TestCapabilities.INVITATION_TOKEN) : null;
        assertThat(stepOf(browser.get(ISSUER + "/auth/api/state"))).as("the login page knows nothing of it").isEqualTo("identify");
        step(browser, "identify", "{\"identifier\":\"" + TestCapabilities.OWNER_EMAIL + "\"}");
        if (!invitedFirst) {
            invitation = open(browser, TestCapabilities.INVITATION_TOKEN);
        }

        assertThat(stepOf(step(browser, "password", password()))).isEqualTo("totp");
        assertThat(stepOf(step(browser, "totp", code()))).isEqualTo("done");
        assertThat(tenants.invitationAccepted).as("they have signed in, no more").isFalse();

        assertThat(stepOf(browser.get(ISSUER + "/auth/api/invitation"))).as("its page goes on").isEqualTo("password");
        assertThat(stepOf(step(browser, "invitation/password", of(invitation, password())))).isEqualTo("totp");
        assertThat(stepOf(step(browser, "invitation/totp", of(invitation, code())))).isEqualTo("done");
        assertThat(tenants.invitationAccepted).isTrue();
    }

    /** The login page stays where it is, whatever becomes of the invitations, and signs its own person in. */
    @Test
    void anInvitationLeavesTheLoginOfAnotherTabAlone() {
        Browser browser = browser();
        browser.get(browser.get(ISSUER + "/bff/login?returnTo=/tenant/members").location(), "Accept", "text/html");
        step(browser, "identify", "{\"identifier\":\"" + TestCapabilities.STAFF_EMAIL + "\"}");
        String invitation = open(browser, TestCapabilities.INVITATION_TOKEN);
        step(browser, "invitation/password", of(invitation, password()));
        assertThat(stepOf(browser.get(ISSUER + "/auth/api/state"))).isEqualTo("password");
        assertThat(stepOf(step(browser, "password", password()))).isEqualTo("totp");

        String setUpFirst = "{\"token\":\"" + TestCapabilities.INVITEE_INVITATION_TOKEN + "\"}";
        assertThat(stepOf(step(browser, "invitation", setUpFirst)))
                .as("somebody without an account").isEqualTo("invitation-setup-required");
        assertReopen(browser.get(ISSUER + "/auth/api/invitation"), 404);
        open(browser, TestCapabilities.INVITATION_TOKEN);
        step(browser, "invitation/password", of(invitation, password()));
        Browser.Response accepted = step(browser, "invitation/totp", of(invitation, code()));
        assertThat(accepted.json().get("continueUrl").asString()).as("not where the login was to lead")
                .isEqualTo(ISSUER + "/bff/login");
        assertThat(tenants.invitationAccepted).isTrue();
        assertReopen(browser.get(ISSUER + "/auth/api/invitation"), 404);

        Browser.Response signedIn = step(browser, "totp", code());
        assertThat(signedIn.json().get("continueUrl").asString()).isEqualTo(ISSUER + "/bff/login");
        browser.get(browser.get(browser.get(ISSUER + "/bff/login").location(), "Accept", "text/html").location());
        assertThat(browser.get(ISSUER + "/bff/session").json().at("/identity/email").asString())
                .isEqualTo(TestCapabilities.STAFF_EMAIL);
    }

    /** With two links open, the page of the first one accepts neither. */
    @Test
    void anInvitationIsAcceptedOnItsOwnPage() {
        Browser browser = browser();
        String first = open(browser, TestCapabilities.INVITATION_TOKEN);
        step(browser, "invitation/password", of(first, password()));
        String second = open(browser, TestCapabilities.TAKEN_INVITATION_TOKEN);

        assertReopen(step(browser, "invitation/password", of(first, password())), 409);
        step(browser, "invitation/password", of(second, password()));
        assertReopen(step(browser, "invitation/totp", of(first, code())), 409);
        assertReopen(step(browser, "invitation/totp", code()), 409);

        assertThat(open(browser, TestCapabilities.INVITATION_TOKEN)).as("its link opens it anew").isEqualTo(first);
        assertReopen(step(browser, "invitation/password", of(second, password())), 409);
        step(browser, "invitation/password", of(first, password()));
        assertThat(stepOf(step(browser, "invitation/totp", of(first, code())))).isEqualTo("done");
        assertThat(tenants.invitationAccepted).isTrue();
    }

    /** A link that is opened again begins again, and nobody gets by without the password. */
    @Test
    void aCodeBeforeThePasswordAcceptsNothing() {
        Browser browser = browser();
        String invitation = open(browser, TestCapabilities.INVITATION_TOKEN);
        step(browser, "invitation/password", of(invitation, password()));
        assertThat(open(browser, TestCapabilities.INVITATION_TOKEN)).isEqualTo(invitation);

        assertReopen(step(browser, "invitation/totp", of(invitation, code())), 409);
        assertThat(tenants.invitationAccepted).isFalse();
    }

    @Test
    void withoutAnInvitationThereIsNothingToGoOnWith() {
        Browser browser = browser();
        step(browser, "identify", "{\"identifier\":\"" + TestCapabilities.OWNER_EMAIL + "\"}");
        assertReopen(browser.get(ISSUER + "/auth/api/invitation"), 404);
        assertReopen(step(browser, "invitation/password", password()), 409);
        assertReopen(step(browser, "invitation/totp", code()), 409);
    }

    private static Browser browser() {
        return new Browser("198.51.100." + ADDRESSES.incrementAndGet());
    }

    /** Opens the link of an invitation that is for {@link TestCapabilities#OWNER_EMAIL}; which one it is. */
    private static String open(Browser browser, String token) {
        Browser.Response opened = step(browser, "invitation", "{\"token\":\"" + token + "\"}");
        assertThat(stepOf(opened)).isEqualTo("password");
        assertThat(opened.body()).doesNotContain(token);
        return opened.json().at("/invitation/id").asString();
    }

    private static String password() {
        return "{\"password\":\"" + TestCapabilities.STAFF_PASSWORD + "\"}";
    }

    /** The next right code. */
    private static String code() {
        return "{\"code\":\"" + CODES.incrementAndGet() + "\"}";
    }

    /** What the page of that invitation sends. */
    private static String of(String invitation, String typed) {
        return "{\"invitationId\":\"" + invitation + "\"," + typed.substring(1);
    }

    private static Browser.Response step(Browser browser, String step, String body) {
        if (browser.csrf == null) {
            browser.csrf = browser.get(ISSUER + "/auth/api/state").json().get("csrfToken").asString();
        }
        return browser.post(ISSUER + "/auth/api/" + step, body, "X-CSRF-TOKEN", browser.csrf);
    }

    private static void assertReopen(Browser.Response refused, int status) {
        assertThat(refused.status()).isEqualTo(status);
        assertThat(stepOf(refused)).isEqualTo("invitation-invalid");
        assertThat(refused.json().get("error").asString()).isEqualTo("reopen_link");
    }

    private static String stepOf(Browser.Response answer) {
        return answer.json().get("step").asString();
    }
}
