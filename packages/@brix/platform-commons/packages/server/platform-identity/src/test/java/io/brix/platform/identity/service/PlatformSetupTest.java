/*
 * Copyright 2026 Brix Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.brix.platform.identity.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.SQLException;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import io.brix.platform.identity.core.SnowflakeIdGenerator;
import io.brix.platform.identity.event.IdentityAuditFact;
import io.brix.platform.identity.event.IdentityAuditFact.OperatorRequest;
import io.brix.platform.identity.repository.BootstrapStateRepository;
import io.brix.platform.identity.repository.IdentityRepository;
import io.brix.platform.identity.repository.PlatformAdminRepository;
import io.brix.platform.identity.repository.PlatformPasskeyRepository;
import io.brix.platform.identity.repository.PlatformRecoveryCodeRepository;
import io.brix.platform.identity.repository.SetupTokenRepository;
import io.brix.platform.identity.security.SecretHashing;
import io.runtime.sdk.capability.IdentityAccountCapability.NewPlatformPasskey;
import io.runtime.sdk.capability.IdentityAccountCapability.OperatorSetupRequest;
import io.runtime.sdk.capability.IdentityAccountCapability.PlatformPasskeyUse;
import io.runtime.sdk.capability.IdentityAccountCapability.PlatformSetupCompletion;
import io.runtime.sdk.capability.IdentityAccountCapability.PlatformSetupOutcome;
import io.runtime.sdk.capability.IdentityAccountCapability.PlatformSetupRecord;
import io.runtime.sdk.capability.NotificationRequest;
import io.runtime.sdk.capability.UnitOfWork;

/**
 * The setup of platform administrators on the hosted page (identity-auth {@code BRX-IA-ONBOARD-001},
 * {@code BRX-IA-RECOVERY-001}, super-admin §15.5 and {@code BRX-SA-BOOT-006}): on PostgreSQL, because it is about what
 * one transaction changes and about requests that meet.
 */
@EnabledIfEnvironmentVariable(named = "BRIX_P0_POSTGRES_URL", matches = "jdbc:postgresql:.+")
@DataJpaTest(properties = {"spring.jpa.hibernate.ddl-auto=validate", "spring.datasource.hikari.maximum-pool-size=10"})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ContextConfiguration(classes = PlatformSetupTest.JpaConfig.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DirtiesContext
@ExtendWith(OutputCaptureExtension.class)
class PlatformSetupTest {

    private static final IdentityPostgres DATABASE = new IdentityPostgres();
    private static final AtomicLong IDS = new AtomicLong();
    private static final String ADDRESS = "203.0.113.9";
    private static final String MASKED_ADDRESS = "203.0.113.0/24";
    private static final String PAGE = "https://id.example.test/auth/platform/setup";

    @Autowired
    private IdentityRepository identities;

    @Autowired
    private PlatformAdminRepository administrators;

    @Autowired
    private PlatformPasskeyRepository passkeys;

    @Autowired
    private PlatformRecoveryCodeRepository recoveryCodes;

    @Autowired
    private SetupTokenRepository links;

    @Autowired
    private BootstrapStateRepository bootstrap;

    @Autowired
    private PlatformTransactionManager transactions;

    private final RecordedAuditFacts audit = new RecordedAuditFacts();
    private final List<NotificationRequest> mails = new CopyOnWriteArrayList<>();
    private volatile boolean mailServerDown;
    private UnitOfWork unitOfWork;
    private PlatformCredentials credentials;
    private IdentityAccountCapabilityImpl owner;

    @BeforeAll
    static void migrate() {
        DATABASE.migrate();
    }

    @AfterAll
    static void drop() throws SQLException {
        DATABASE.drop();
    }

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        DATABASE.nameTo(registry);
    }

    @BeforeEach
    void owner() throws SQLException {
        DATABASE.execute("DELETE FROM sys_identity");
        DATABASE.execute("UPDATE sys_bootstrap_state SET completed_at = NULL, completed_by_identity_id = NULL");
        unitOfWork = new TransactionTemplateUnitOfWork(transactions, IdentityPostgres.LIMIT_SECONDS);
        credentials = new PlatformCredentials(identities, administrators, passkeys, recoveryCodes,
            new SnowflakeIdGenerator(1), audit.publisher());
        owner = ownerWithPageAt(PAGE);
    }

    private IdentityAccountCapabilityImpl ownerWithPageAt(String page) {
        return new IdentityAccountCapabilityImpl(identities, administrators, Optional.of(audit.publisher()),
            unitOfWork, Optional.empty(), Optional.empty(), null, credentials, new PlatformSetup(links, identities,
                administrators, credentials, new BootstrapCompletionListener(bootstrap, identities, administrators,
                    links, audit.publisher()), new PlatformSetupLinks(links, new SnowflakeIdGenerator(2), () -> this::mail,
                    page, audit.publisher()), audit.publisher()), null);
    }

    /** Like the managed mail: inside a unit of work it goes out right before the commit, or prevents it. */
    private void mail(NotificationRequest request) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void beforeCommit(boolean readOnly) {
                if (mailServerDown) {
                    throw new IllegalStateException("notification.delivery.failed");
                }
                mails.add(request);
            }
        });
    }

    @Test
    void theFirstSetupMakesTheAdministratorActiveAndClosesTheBootstrap() throws SQLException {
        long administrator = administrator("PENDING_SETUP");
        DATABASE.execute("UPDATE sys_platform_admin SET webauthn_user_handle = NULL");
        link("first", administrator, "INITIAL_SETUP");

        PlatformSetupRecord opened = owner.openPlatformSetup("first", null, ADDRESS).orElseThrow();
        assertEquals(administrator, opened.identityId());
        assertEquals("admin-" + administrator + "@example.invalid", opened.email());
        assertTrue(opened.firstSetup());
        assertFalse(opened.recoveryCodeNeeded());
        assertEquals(Optional.of(opened), owner.openPlatformSetup("first", null, ADDRESS), "it is not used up");
        assertEquals("PENDING_SETUP, no password, version 1, open", state(administrator));

        assertEquals(PlatformSetupOutcome.COMPLETED, complete("first", owner.newPlatformRecoveryCodes(), "laptop"));

        assertEquals("ACTIVE, no password, version 1, closed", state(administrator));
        assertEquals("used", link("first"));
        assertEquals(opened.userHandle(), owner.findPlatformPasskey("laptop").orElseThrow().userHandle());
        assertEquals(List.of("PASSKEY_REGISTERED", "RECOVERY_CODES_GENERATED", "SETUP_TOKEN_USED",
            "IDENTITY_ACTIVATED"), audit.actions());
        assertTrue(audit.facts().stream().allMatch(fact -> fact.actorIdentityId() == administrator && fact.success()
            && "initial-setup".equals(fact.reasonCode()) && MASKED_ADDRESS.equals(fact.sourceIp())));
        assertTrue(signIn("laptop"));
    }

    /** RECOVERY-001: the staff credentials and sessions of the same person are none of its business. */
    @Test
    void anotherSetupReplacesThePlatformCredentialsAndNothingElse() throws SQLException {
        long administrator = administrator("ACTIVE");
        DATABASE.execute("UPDATE sys_identity SET password_hash = 'hash', mfa_enabled = TRUE, token_version = 3,"
            + " mfa_secret_encrypted = 'secret' WHERE id = " + administrator);
        List<String> before = owner.newPlatformRecoveryCodes();
        List<String> after = owner.newPlatformRecoveryCodes();
        link("first", administrator, "INITIAL_SETUP");
        DATABASE.execute("UPDATE sys_identity SET status = 'PENDING_SETUP' WHERE id = " + administrator);
        assertEquals(PlatformSetupOutcome.COMPLETED, complete("first", before, "laptop", "phone"));
        String userHandle = owner.findPlatformPasskey("laptop").orElseThrow().userHandle();
        link("again", administrator, "OPERATOR_RESET");
        int recorded = audit.facts().size();

        PlatformSetupRecord opened = owner.openPlatformSetup("again", null, ADDRESS).orElseThrow();
        assertFalse(opened.firstSetup());
        assertEquals(userHandle, opened.userHandle(), "the authenticator replaces the passkey that it has");
        assertTrue(signIn("laptop"), "the old ones work until it is complete");
        assertEquals(PlatformSetupOutcome.COMPLETED, complete("again", after, "key"));

        assertEquals("ACTIVE, hash secret TRUE, version 3, closed", state(administrator));
        assertFalse(signIn("laptop"));
        assertFalse(signIn("phone"));
        assertTrue(signIn("key"));
        assertFalse(use(administrator, before.get(0)));
        assertTrue(use(administrator, after.get(0)));
        assertEquals(List.of("SUPER_ADMIN_LOGIN_SUCCESS", "PASSKEY_REMOVED", "PASSKEY_REMOVED", "PASSKEY_REGISTERED",
            "RECOVERY_CODES_GENERATED", "SETUP_TOKEN_USED"), audit.actions().subList(recorded, recorded + 6));
        assertTrue(audit.facts().subList(recorded + 1, recorded + 6).stream()
            .allMatch(fact -> "operator-reset".equals(fact.reasonCode())));
    }

    @Test
    void aCompletedSetupUsesUpTheOtherPlatformLinksOfThisPerson() throws SQLException {
        long administrator = administrator("ACTIVE");
        long other = administrator("ACTIVE");
        link("one", administrator, "OPERATOR_RESET");
        link("two", administrator, "OPERATOR_RESET");
        link("three", administrator, "INITIAL_SETUP");
        link("staff", administrator, "TENANT_FIRST_OWNER_SETUP");
        link("somebody else", other, "OPERATOR_RESET");

        assertEquals(PlatformSetupOutcome.COMPLETED, complete("two", owner.newPlatformRecoveryCodes(), "laptop"));

        assertEquals(List.of("used", "used", "used", "open", "open"),
            List.of(link("one"), link("two"), link("three"), link("staff"), link("somebody else")));
    }

    @Test
    void aLinkThatOpensNoSetupIsRefusedAndTheAuditSaysWhy() throws SQLException {
        long administrator = administrator("ACTIVE");
        long staff = identity("ACTIVE");
        link("used", administrator, "OPERATOR_RESET");
        link("expired", administrator, "OPERATOR_RESET");
        link("staff", administrator, "TENANT_FIRST_OWNER_SETUP");
        link("no grant", staff, "OPERATOR_RESET");
        DATABASE.execute("UPDATE sys_setup_token SET used_at = now() WHERE token_hash = '" + hash("used") + "'");
        DATABASE.execute("UPDATE sys_setup_token SET expires_at = now() WHERE token_hash = '" + hash("expired") + "'");

        assertRefused("used", "SETUP_TOKEN_INVALID null " + administrator + " false operator-reset link-used");
        assertRefused("expired", "SETUP_TOKEN_INVALID null " + administrator + " false operator-reset link-expired");
        assertRefused("no grant", "SETUP_TOKEN_INVALID null " + staff + " false operator-reset grant-not-active");
        for (String unknown : new String[] {"staff", "never made", "", null}) {
            assertRefused(unknown, "SETUP_TOKEN_INVALID null null false platform-setup link-unknown");
        }
        assertEquals("open", link("staff"));
    }

    /** RECOVERY-001: it is looked at when the link is opened and again when the setup is completed. */
    @Test
    void whoMayNotSignInMayNotSetUpEither() throws SQLException {
        long administrator = administrator("ACTIVE");
        link("link", administrator, "OPERATOR_RESET");
        assertTrue(owner.openPlatformSetup("link", null, ADDRESS).isPresent());

        for (String status : List.of("LOCKED", "DISABLED")) {
            DATABASE.execute("UPDATE sys_identity SET status = '" + status + "' WHERE id = " + administrator);
            assertRefused("link", "SETUP_TOKEN_INVALID null " + administrator + " false operator-reset"
                + " identity-not-active");
        }
        DATABASE.execute("UPDATE sys_identity SET status = 'ACTIVE' WHERE id = " + administrator);
        DATABASE.execute("UPDATE sys_platform_admin SET status = 'REVOKED' WHERE identity_id = " + administrator);
        assertRefused("link", "SETUP_TOKEN_INVALID null " + administrator + " false operator-reset grant-not-active");

        DATABASE.execute("UPDATE sys_platform_admin SET status = 'ACTIVE' WHERE identity_id = " + administrator);
        assertEquals(PlatformSetupOutcome.COMPLETED, complete("link", owner.newPlatformRecoveryCodes(), "laptop"));
    }

    @Test
    void whoIsDisabledOrRevokedWhileTheSetupIsCompletedStaysSo() throws Exception {
        long administrator = administrator("PENDING_SETUP");
        link("link", administrator, "INITIAL_SETUP");
        Callable<PlatformSetupOutcome> completion =
            () -> complete("link", owner.newPlatformRecoveryCodes(), "laptop");

        assertEquals(PlatformSetupOutcome.INVALID_TOKEN,
            DATABASE.whileItsGrantChanges(administrator, "status = 'REVOKED'", completion));
        assertEquals("REVOKED", DATABASE.query("SELECT status FROM sys_platform_admin WHERE identity_id = "
            + administrator));
        DATABASE.execute("UPDATE sys_platform_admin SET status = 'ACTIVE' WHERE identity_id = " + administrator);
        assertEquals(PlatformSetupOutcome.INVALID_TOKEN,
            DATABASE.whileItChanges(administrator, "status = 'DISABLED'", completion));
        assertEquals("DISABLED, no password, version 1, open", state(administrator));
        assertEquals("0", count("sys_platform_passkey"));
    }

    @Test
    void ofTwoThatCompleteOneLinkAtTheSameTimeOneDoes() throws Exception {
        long administrator = administrator("PENDING_SETUP");
        link("link", administrator, "INITIAL_SETUP");

        assertEquals(List.of(PlatformSetupOutcome.COMPLETED, PlatformSetupOutcome.INVALID_TOKEN),
            DATABASE.together(administrator, Stream.of("laptop", "phone").<Callable<PlatformSetupOutcome>>map(
                passkey -> () -> complete("link", owner.newPlatformRecoveryCodes(), passkey)).toList()));
        assertTrue(signIn("laptop"));
        assertFalse(signIn("phone"));
    }

    /** Each uses up the link of the other: they take their turns, so neither waits for what the other holds. */
    @Test
    void ofTwoLinksOfOnePersonThatAreCompletedAtTheSameTimeOneIs() throws Exception {
        long administrator = administrator("ACTIVE");
        link("laptop", administrator, "OPERATOR_RESET");
        link("phone", administrator, "OPERATOR_RESET");

        assertEquals(List.of(PlatformSetupOutcome.COMPLETED, PlatformSetupOutcome.INVALID_TOKEN),
            DATABASE.together(administrator, Stream.of("laptop", "phone").<Callable<PlatformSetupOutcome>>map(
                link -> () -> complete(link, owner.newPlatformRecoveryCodes(), link)).toList()));
        assertTrue(signIn("laptop"));
        assertFalse(signIn("phone"));
    }

    /** BOOT-006: whoever is first closes the bootstrap, and with it the link of the other. */
    @Test
    void ofTwoFirstSetupsThatAreCompletedAtTheSameTimeOneIs() throws Exception {
        long anchor = administrator("ACTIVE");
        DATABASE.execute("UPDATE sys_platform_admin SET role = 'BOOTSTRAP' WHERE identity_id = " + anchor);
        long one = administrator("PENDING_SETUP");
        long other = administrator("PENDING_SETUP");
        link("one", one, "INITIAL_SETUP");
        link("other", other, "INITIAL_SETUP");

        assertEquals(List.of(PlatformSetupOutcome.COMPLETED, PlatformSetupOutcome.INVALID_TOKEN),
            DATABASE.atTheBootstrap(Stream.of("one", "other").<Callable<PlatformSetupOutcome>>map(
                link -> () -> complete(link, owner.newPlatformRecoveryCodes(), link)).toList()));

        assertEquals("ACTIVE, no password, version 1, closed", state(one));
        assertEquals("PENDING_SETUP, no password, version 1, closed", state(other));
        assertEquals(String.valueOf(one), DATABASE.query("SELECT completed_by_identity_id FROM sys_bootstrap_state"));
        assertEquals(1, Collections.frequency(audit.actions(), "BOOTSTRAP_ADMIN_DEACTIVATED"));
    }

    /**
     * The page cannot tell a lost answer from a lost request, so it sends the same again. Only the same will do:
     * whoever is told that a setup is complete relies on the codes that they stored.
     */
    @Test
    void aCompletionWhoseAnswerWasLostIsCompletedAgain() throws SQLException {
        long administrator = administrator("PENDING_SETUP");
        link("link", administrator, "INITIAL_SETUP");
        List<String> codes = owner.newPlatformRecoveryCodes();
        assertEquals(PlatformSetupOutcome.COMPLETED, complete("link", codes, "laptop", "phone"));
        int recorded = audit.facts().size();

        assertEquals(PlatformSetupOutcome.COMPLETED, complete("link", codes, "laptop", "phone"));

        assertEquals(recorded, audit.facts().size());
        assertTrue(use(administrator, codes.get(0)));
        assertEquals(PlatformSetupOutcome.COMPLETED, complete("link", codes, "laptop", "phone"), "used or not");
        assertEquals(PlatformSetupOutcome.INVALID_TOKEN, complete("link", codes, "laptop", "another"));
        List<String> others = owner.newPlatformRecoveryCodes();
        assertEquals(PlatformSetupOutcome.INVALID_TOKEN, complete("link", others, "laptop", "phone"));
        assertFalse(use(administrator, others.get(0)));
        assertEquals("2", count("sys_platform_passkey"));
    }

    /** The audit has at most sixty of them a minute, and a masked address; the log has them all. */
    @Test
    void theLogSaysOfEachRefusalWhereItCameFrom(CapturedOutput output) throws SQLException {
        long administrator = administrator("ACTIVE");
        long other = administrator("ACTIVE");
        link("mine", administrator, "OPERATOR_RESET");
        link("theirs", other, "OPERATOR_RESET");
        assertEquals(PlatformSetupOutcome.COMPLETED, complete("mine", owner.newPlatformRecoveryCodes(), "laptop"));

        owner.openPlatformSetup("never made", null, ADDRESS);
        owner.openPlatformSetup("mine", null, ADDRESS);
        complete("theirs", owner.newPlatformRecoveryCodes(), "laptop");

        String refused = "platform setup refused: identity=";
        String log = output.getAll();
        assertTrue(log.contains(refused + "null link=null reason=link-unknown source=" + ADDRESS), log);
        assertTrue(log.contains(refused + administrator + " link=" + id("mine") + " reason=link-used source="
            + ADDRESS), log);
        assertTrue(log.contains(refused + other + " link=" + id("theirs") + " reason=passkey-registered source="
            + ADDRESS), "no authenticator makes a passkey that somebody else has");
    }

    @Test
    void aPasskeyThatIsRegisteredAlreadyCompletesNothing() throws SQLException {
        long administrator = administrator("ACTIVE");
        long other = administrator("ACTIVE");
        link("mine", administrator, "OPERATOR_RESET");
        link("theirs", other, "OPERATOR_RESET");
        link("theirs again", other, "OPERATOR_RESET");
        List<String> codes = owner.newPlatformRecoveryCodes();
        assertEquals(PlatformSetupOutcome.COMPLETED, complete("mine", codes, "laptop"));

        assertEquals(PlatformSetupOutcome.PASSKEY_TAKEN,
            complete("theirs", owner.newPlatformRecoveryCodes(), "phone", "laptop"));

        assertEquals("open", link("theirs"), "it can be completed with another passkey");
        assertEquals("1", count("sys_platform_passkey"));
        assertTrue(signIn("laptop"));
        assertTrue(use(administrator, codes.get(0)));
    }

    @Test
    void nothingIsSetUpThatTheAuditDoesNotTake() throws SQLException {
        long administrator = administrator("PENDING_SETUP");
        link("link", administrator, "INITIAL_SETUP");
        List<String> codes = owner.newPlatformRecoveryCodes();

        audit.failing = true;
        assertThrows(IllegalStateException.class, () -> complete("link", codes, "laptop"));
        assertThrows(IllegalStateException.class, () -> owner.openPlatformSetup("never made", null, ADDRESS));
        audit.failing = false;

        assertEquals("PENDING_SETUP, no password, version 1, open", state(administrator));
        assertEquals("open", link("link"));
        assertEquals("0", count("sys_platform_passkey"));
        assertEquals("0", count("sys_platform_recovery_code"));
        assertEquals(PlatformSetupOutcome.COMPLETED, complete("link", codes, "laptop"));
    }

    @Test
    void aSetupNeedsAPasskeyAndRecoveryCodesOfItsOwn() throws SQLException {
        long administrator = administrator("PENDING_SETUP");
        link("link", administrator, "INITIAL_SETUP");
        List<String> codes = owner.newPlatformRecoveryCodes();

        assertThrows(IllegalArgumentException.class, () -> complete("link", codes));
        assertThrows(IllegalArgumentException.class, () -> complete("link", codes, "laptop", "laptop"));
        assertThrows(IllegalArgumentException.class, () -> complete("link", codes.subList(0, 9), "laptop"));

        assertEquals("PENDING_SETUP, no password, version 1, open", state(administrator));
        assertEquals("open", link("link"));
    }

    @Test
    void recoveryCodesAreNewEachTimeAndEasyToCopyByHand() {
        List<String> codes = owner.newPlatformRecoveryCodes();

        assertEquals(10, new HashSet<>(codes).size());
        for (String code : codes) {
            assertTrue(code.matches("([0-9A-HJKMNP-TV-Z]{5}-){4}[0-9A-HJKMNP-TV-Z]{5}"), "no I, L, O or U: " + code);
        }
        List<String> others = owner.newPlatformRecoveryCodes();
        assertTrue(codes.stream().noneMatch(others::contains));
        assertNotEquals(codes.get(0).charAt(28), codes.stream().map(code -> code.charAt(28)).distinct().count() == 1
            ? codes.get(0).charAt(28) : ' ', "the last character is random as well");
    }

    /** RECOVERY-001: it takes a recovery code and the registered mailbox, and neither of them is enough. */
    @Test
    void aRecoveryCodeSendsALinkWhoseSetupAsksForItAgain(CapturedOutput output) throws SQLException {
        long administrator = administrator("ACTIVE");
        DATABASE.execute("UPDATE sys_identity SET password_hash = 'hash', mfa_enabled = TRUE, token_version = 3,"
            + " mfa_secret_encrypted = 'secret' WHERE id = " + administrator);
        List<String> codes = setUp(administrator, "laptop");
        List<String> after = owner.newPlatformRecoveryCodes();

        assertTrue(owner.sendPlatformSetupLink(" Admin-" + administrator + "@EXAMPLE.invalid ",
            codes.get(3).toLowerCase(Locale.ROOT), ADDRESS));

        assertEquals(List.of("RECOVERY_CODE_USED null " + administrator + " true recovery-code null " + MASKED_ADDRESS,
            "SETUP_TOKEN_ISSUED null " + administrator + " true recovery-code null " + MASKED_ADDRESS), audited(2));
        assertEquals(1, mails.size());
        assertEquals("admin-" + administrator + "@example.invalid", mails.get(0).recipientEmail());
        assertEquals("platform.admin.setup.recovery", mails.get(0).templateKey());
        Map<String, String> told = mails.get(0).variables();
        assertEquals(Set.of("setupUrl", "hours", "time", "source"), told.keySet());
        assertEquals("1 " + MASKED_ADDRESS, told.get("hours") + " " + told.get("source"));
        String token = token(0);
        assertEquals("open", link(token));
        assertEquals("t", DATABASE.query("SELECT expires_at BETWEEN now() + INTERVAL '59 minutes' AND now()"
            + " + INTERVAL '1 hour' FROM sys_setup_token WHERE token_hash = '" + hash(token) + "'"));
        assertTrue(signIn("laptop"), "what the administrator has works until the setup is completed");

        PlatformSetupRecord opened = owner.openPlatformSetup(token, null, ADDRESS).orElseThrow();
        assertTrue(opened.recoveryCodeNeeded());
        assertFalse(opened.firstSetup());
        int recorded = audit.facts().size();
        assertTrue(owner.openPlatformSetup(token, codes.get(4), ADDRESS).orElseThrow().recoveryCodeNeeded(),
            "another code of theirs is not the one");
        assertEquals(PlatformSetupOutcome.INVALID_TOKEN, complete(token, codes.get(4), after, "key"));
        assertEquals(PlatformSetupOutcome.INVALID_TOKEN, complete(token, null, after, "key"));
        assertEquals(Collections.nCopies(3, "SETUP_TOKEN_INVALID null " + administrator
            + " false recovery-code code-unknown " + MASKED_ADDRESS), audited(audit.facts().size() - recorded));
        assertEquals("open", link(token));

        String typed = " " + codes.get(3).replace("-", "") + " ";
        assertFalse(owner.openPlatformSetup(token, typed, ADDRESS).orElseThrow().recoveryCodeNeeded());
        assertEquals(PlatformSetupOutcome.COMPLETED, complete(token, typed, after, "key"));

        assertEquals("ACTIVE, hash secret TRUE, version 3, closed", state(administrator));
        assertFalse(signIn("laptop"));
        assertTrue(signIn("key"));
        assertFalse(send(administrator, codes.get(5)), "the other codes of before ended with it");
        for (String kept : List.of(audit.facts().toString(), output.getAll(),
                completion(token, codes.get(3), after, "key").toString())) {
            assertFalse(kept.contains(token));
            String letters = kept.toUpperCase(Locale.ROOT).replace("-", "");
            for (int typedCode : new int[] {3, 4, 5}) {
                assertFalse(letters.contains(codes.get(typedCode).replace("-", "")), "right or wrong, as it was typed");
            }
        }
    }

    /** IA-7: whoever asks hears the same each time; only the audit says why. */
    @Test
    void whoIsRefusedALinkIsNotToldWhy() throws SQLException {
        long administrator = administrator("ACTIVE");
        long other = administrator("ACTIVE");
        long staff = identity("ACTIVE");
        List<String> codes = setUp(administrator, "laptop");
        assertTrue(send(administrator, codes.get(0)));

        assertNotSent("nobody@example.invalid", codes.get(1), "null false recovery-code code-unknown");
        assertNotSent(null, codes.get(1), "null false recovery-code code-unknown");
        for (long person : new long[] {staff, other}) {
            assertNotSent(email(person), codes.get(1), person + " false recovery-code code-unknown");
        }
        for (String wrong : new String[] {codes.get(0), "ABCDE-FGHJK-MNPQR-STVWX-YZ999", "ABCDE", "", null}) {
            assertNotSent(email(administrator), wrong, administrator + " false recovery-code code-unknown");
        }
        for (String status : List.of("LOCKED", "DISABLED")) {
            DATABASE.execute("UPDATE sys_identity SET status = '" + status + "' WHERE id = " + administrator);
            assertNotSent(email(administrator), codes.get(1),
                administrator + " false recovery-code identity-not-active");
        }
        DATABASE.execute("UPDATE sys_identity SET status = 'ACTIVE' WHERE id = " + administrator);
        DATABASE.execute("UPDATE sys_platform_admin SET status = 'REVOKED' WHERE identity_id = " + administrator);
        assertNotSent(email(administrator), codes.get(1), administrator + " false recovery-code grant-not-active");

        DATABASE.execute("UPDATE sys_platform_admin SET status = 'ACTIVE' WHERE identity_id = " + administrator);
        assertTrue(send(administrator, codes.get(1)), "none of that used the code up");
    }

    @Test
    void aCodeIsNotUsedUpForALinkThatWasNotSent(CapturedOutput output) throws SQLException {
        long administrator = administrator("ACTIVE");
        List<String> codes = setUp(administrator, "laptop");
        assertTrue(send(administrator, codes.get(0)));

        mailServerDown = true;
        assertThrows(IllegalStateException.class, () -> send(administrator, codes.get(1)));
        mailServerDown = false;
        audit.failing = true;
        assertThrows(IllegalStateException.class, () -> send(administrator, codes.get(1)));
        assertThrows(IllegalStateException.class, () -> send(administrator, "ABCDE"), "a refusal is audited, too");
        audit.failing = false;
        audit.failingAction = "SETUP_TOKEN_ISSUED";
        assertThrows(IllegalStateException.class, () -> send(administrator, codes.get(1)));
        audit.failingAction = null;
        String warning = "no platform administrator can be sent a setup link";
        assertFalse(output.getAll().contains(warning));
        for (String page : new String[] {null, "", "/auth/platform/setup", PAGE + "/", PAGE + "?a=b",
            "https://id.example.test/auth/setup", "http://id.example.test/auth/platform/setup"}) {
            int said = output.getAll().length();
            IdentityAccountCapabilityImpl astray = ownerWithPageAt(page);
            assertTrue(output.getAll().substring(said).contains(warning), "said when the host starts: " + page);
            assertThrows(IllegalStateException.class,
                () -> astray.sendPlatformSetupLink(email(administrator), codes.get(1), ADDRESS), page);
        }

        assertEquals(1, mails.size());
        assertEquals("open", link(token(0)), "the link of before still works");
        assertTrue(send(administrator, codes.get(1)));
        assertTrue(ownerWithPageAt("http://localhost:3001/auth/platform/setup")
            .sendPlatformSetupLink(email(administrator), codes.get(2), ADDRESS), "on the machine of a developer");
        assertTrue(ownerWithPageAt("https://id.example.test//auth/platform/setup")
            .sendPlatformSetupLink(email(administrator), codes.get(3), ADDRESS), "an issuer that ends with a slash");
        assertTrue(mails.get(mails.size() - 1).variables().get("setupUrl").startsWith(PAGE + "#token="));
    }

    @Test
    void whoIsDisabledWhileTheirLinkIsMadeGetsNone() throws Exception {
        long administrator = administrator("ACTIVE");
        List<String> codes = setUp(administrator, "laptop");
        Callable<Boolean> sending = () -> send(administrator, codes.get(0));

        assertFalse(DATABASE.whileItChanges(administrator, "status = 'DISABLED'", sending));
        assertEquals(0, mails.size());

        DATABASE.execute("UPDATE sys_identity SET status = 'ACTIVE' WHERE id = " + administrator);
        assertEquals(List.of(true, true),
            DATABASE.together(administrator, List.of(sending, () -> signIn("laptop"))), "a login takes its turn");
        assertEquals(1, mails.size());
    }

    /** RECOVERY-001: an operator starts it, only the mailbox has the link, and nothing ends before the setup is done. */
    @Test
    void anOperatorHasALinkSentAndSeesNothingOfIt(CapturedOutput output) throws SQLException {
        long administrator = administrator("ACTIVE");
        DATABASE.execute("UPDATE sys_identity SET password_hash = 'hash', mfa_enabled = TRUE, token_version = 3,"
            + " mfa_secret_encrypted = 'secret' WHERE id = " + administrator);
        List<String> codes = setUp(administrator, "laptop");
        assertTrue(send(administrator, codes.get(0)));

        assertTrue(owner.sendPlatformSetupLink(new OperatorSetupRequest(
            " Admin-" + administrator + "@EXAMPLE.invalid ", "alice", "lost the phone, ticket 4711", "met in person")));

        assertEquals(List.of("SETUP_TOKEN_ISSUED null " + administrator + " true operator-reset null null"),
            audited(1));
        IdentityAuditFact recorded = audit.facts().get(audit.facts().size() - 1);
        assertEquals(new OperatorRequest("alice", "lost the phone, ticket 4711", "met in person"),
            recorded.operatorRequest());
        assertEquals("admin-" + administrator + "@example.invalid", mails.get(1).recipientEmail());
        assertEquals("platform.admin.setup.operator", mails.get(1).templateKey());
        Map<String, String> told = mails.get(1).variables();
        assertEquals(Set.of("setupUrl", "hours", "time", "operator"), told.keySet());
        assertEquals("12 alice", told.get("hours") + " " + told.get("operator"));
        String token = token(1);
        assertEquals(List.of("used", "open"), List.of(link(token(0)), link(token)));
        assertEquals("t", DATABASE.query("SELECT expires_at BETWEEN now() + INTERVAL '719 minutes' AND now()"
            + " + INTERVAL '12 hours' FROM sys_setup_token WHERE token_hash = '" + hash(token) + "'"));
        assertTrue(signIn("laptop"), "what the administrator has works until the setup is completed");
        assertTrue(use(administrator, codes.get(1)));

        assertFalse(owner.openPlatformSetup(token, null, ADDRESS).orElseThrow().recoveryCodeNeeded());
        assertEquals(PlatformSetupOutcome.COMPLETED, complete(token, owner.newPlatformRecoveryCodes(), "key"));
        assertEquals("ACTIVE, hash secret TRUE, version 3, closed", state(administrator));
        assertEquals(List.of(false, true, false),
            List.of(signIn("laptop"), signIn("key"), use(administrator, codes.get(2))));
        for (String kept : List.of(audit.facts().toString(), output.getAll())) {
            assertFalse(kept.contains(token));
        }
    }

    @Test
    void anOperatorsLinkAlsoFinishesAFirstSetup() throws SQLException {
        long administrator = administrator("PENDING_SETUP");

        assertTrue(owner.sendPlatformSetupLink(ofAnOperator(administrator)));

        assertTrue(owner.openPlatformSetup(token(0), null, ADDRESS).orElseThrow().firstSetup());
        assertEquals(PlatformSetupOutcome.COMPLETED, complete(token(0), owner.newPlatformRecoveryCodes(), "key"));
        assertEquals("ACTIVE, no password, version 1, closed", state(administrator));
    }

    @Test
    void noOperatorHasALinkSentToWhoMayNotSetUp(CapturedOutput output) throws SQLException {
        long administrator = administrator("ACTIVE");
        long staff = identity("ACTIVE");
        assertTrue(owner.sendPlatformSetupLink(ofAnOperator(administrator)));

        assertFalse(owner.sendPlatformSetupLink(ofAnOperator(IDS.incrementAndGet())));
        assertFalse(owner.sendPlatformSetupLink(ofAnOperator(staff)));
        for (String status : List.of("LOCKED", "DISABLED")) {
            DATABASE.execute("UPDATE sys_identity SET status = '" + status + "' WHERE id = " + administrator);
            assertFalse(owner.sendPlatformSetupLink(ofAnOperator(administrator)), status);
        }
        DATABASE.execute("UPDATE sys_identity SET status = 'ACTIVE' WHERE id = " + administrator);
        DATABASE.execute("UPDATE sys_platform_admin SET status = 'REVOKED' WHERE identity_id = " + administrator);
        assertFalse(owner.sendPlatformSetupLink(ofAnOperator(administrator)));

        assertEquals(1, mails.size());
        assertEquals("open", link(token(0)), "the link of before is as it was");
        assertEquals(List.of("SETUP_TOKEN_ISSUED null null false operator-reset identity-unknown null",
            "SETUP_TOKEN_ISSUED null " + staff + " false operator-reset grant-not-active null",
            "SETUP_TOKEN_ISSUED null " + administrator + " false operator-reset identity-not-active null",
            "SETUP_TOKEN_ISSUED null " + administrator + " false operator-reset identity-not-active null",
            "SETUP_TOKEN_ISSUED null " + administrator + " false operator-reset grant-not-active null"), audited(5));
        List<IdentityAuditFact> facts = audit.facts();
        assertTrue(facts.subList(facts.size() - 5, facts.size()).stream().allMatch(fact -> fact.operatorRequest()
            .equals(new OperatorRequest("alice", "lost the phone, ticket 4711", "met in person"))), "who tried it");
        for (String why : List.of("identity=null reason=identity-unknown", "identity=" + staff + " reason=grant-not-active",
                "identity=" + administrator + " reason=identity-not-active",
                "identity=" + administrator + " reason=grant-not-active")) {
            assertTrue(output.getAll().contains("setup link refused: operator=alice " + why), why);
        }
    }

    /** RECOVERY-001: no link goes out that the platform audit does not have. */
    @Test
    void anOperatorsLinkIsRecordedAndSentOrDoesNotExist() throws SQLException {
        long administrator = administrator("ACTIVE");
        assertTrue(owner.sendPlatformSetupLink(ofAnOperator(administrator)));

        audit.failing = true;
        assertThrows(IllegalStateException.class, () -> owner.sendPlatformSetupLink(ofAnOperator(administrator)));
        OperatorSetupRequest forNobody = ofAnOperator(IDS.incrementAndGet());
        assertThrows(IllegalStateException.class, () -> owner.sendPlatformSetupLink(forNobody), "a refusal, too");
        audit.failing = false;
        mailServerDown = true;
        assertThrows(IllegalStateException.class, () -> owner.sendPlatformSetupLink(ofAnOperator(administrator)));

        assertEquals(1, mails.size());
        assertEquals("open 1", link(token(0)) + " " + count("sys_setup_token WHERE identity_id = " + administrator));
    }

    @Test
    void onlyTheLastLinkOfAnAdministratorWorks() throws Exception {
        long administrator = administrator("ACTIVE");
        List<String> codes = setUp(administrator, "laptop");
        link("of an operator", administrator, "OPERATOR_RESET");
        link("staff", administrator, "TENANT_FIRST_OWNER_SETUP");

        assertTrue(send(administrator, codes.get(0)));
        assertTrue(send(administrator, codes.get(1)));
        assertEquals(List.of("used", "used", "open", "open"),
            List.of(link("of an operator"), link(token(0)), link(token(1)), link("staff")));

        assertEquals(List.of(true, true), DATABASE.together(administrator,
            List.of(() -> send(administrator, codes.get(2)), () -> send(administrator, codes.get(3)))));
        assertEquals("1", DATABASE.query("SELECT count(*) FROM sys_setup_token WHERE purpose = 'RECOVERY_CODE'"
            + " AND used_at IS NULL"));
        assertEquals(List.of(true, false), DATABASE.together(administrator,
            List.of(() -> send(administrator, codes.get(4)), () -> send(administrator, codes.get(4)))));

        assertEquals(List.of(true, true), DATABASE.together(administrator,
            List.of(() -> owner.sendPlatformSetupLink(ofAnOperator(administrator)),
                () -> owner.sendPlatformSetupLink(ofAnOperator(administrator)))));
        assertEquals("OPERATOR_RESET", DATABASE.query("SELECT string_agg(purpose, ', ') FROM sys_setup_token"
            + " WHERE identity_id = " + administrator + " AND used_at IS NULL"
            + " AND purpose <> 'TENANT_FIRST_OWNER_SETUP'"));
    }

    /** Both use up the links of this person: they take their turns, and the first one decides. */
    @Test
    void aSetupThatIsCompletedMeetsANewLink() throws Exception {
        long administrator = administrator("ACTIVE");
        List<String> codes = setUp(administrator, "laptop");
        link("one", administrator, "OPERATOR_RESET");
        List<String> after = owner.newPlatformRecoveryCodes();

        assertEquals(List.of("COMPLETED", "false"), DATABASE.together(administrator, List.of(
            () -> complete("one", after, "key").name(), () -> String.valueOf(send(administrator, codes.get(0))))));

        link("two", administrator, "OPERATOR_RESET");
        assertEquals(List.of("true", "INVALID_TOKEN"), DATABASE.together(administrator, List.of(
            () -> String.valueOf(send(administrator, after.get(0))),
            () -> complete("two", owner.newPlatformRecoveryCodes(), "phone").name())));
        assertTrue(signIn("key"));
    }

    @Test
    void theAuditAndTheLogHoldNeitherTheTokenNorACode(CapturedOutput output) throws SQLException {
        long administrator = administrator("PENDING_SETUP");
        link("secret-of-the-link", administrator, "INITIAL_SETUP");
        List<String> codes = owner.newPlatformRecoveryCodes();
        PlatformSetupCompletion completion = completion("secret-of-the-link", null, codes, "laptop");

        owner.openPlatformSetup("secret-of-the-link", null, ADDRESS);
        owner.completePlatformSetup(completion);
        owner.openPlatformSetup("secret-of-the-link", null, ADDRESS);

        for (String kept : List.of(audit.facts().toString(), output.getAll(), completion.toString())) {
            assertFalse(kept.contains("secret-of-the-link"));
            assertTrue(codes.stream().noneMatch(kept::contains));
        }
    }

    @Test
    void anOwnerWithoutPasskeysSetsNobodyUp() {
        IdentityAccountCapabilityImpl without =
            new IdentityAccountCapabilityImpl(identities, administrators, Optional.empty(), unitOfWork);

        assertEquals(Optional.empty(), without.openPlatformSetup("link", null, ADDRESS));
        assertEquals(PlatformSetupOutcome.INVALID_TOKEN,
            without.completePlatformSetup(completion("link", null, List.of(), "laptop")));
        assertThrows(UnsupportedOperationException.class, without::newPlatformRecoveryCodes);
        assertFalse(without.sendPlatformSetupLink("admin@example.invalid", "ABCDE-FGHJK-MNPQR-STVWX-YZ005", ADDRESS));
        assertThrows(UnsupportedOperationException.class, () -> without.sendPlatformSetupLink(ofAnOperator(1)));
    }

    /** Neither opens nor completes, and each time the audit says why. */
    private void assertRefused(String token, String recorded) {
        int before = audit.facts().size();
        assertEquals(Optional.empty(), owner.openPlatformSetup(token, null, ADDRESS), token);
        assertEquals(PlatformSetupOutcome.INVALID_TOKEN, complete(token, owner.newPlatformRecoveryCodes(), "refused"));
        List<IdentityAuditFact> facts = audit.facts().subList(before, audit.facts().size());
        assertEquals(List.of(recorded + " " + MASKED_ADDRESS, recorded + " " + MASKED_ADDRESS),
            facts.stream().map(fact -> fact.action() + " " + fact.actorIdentityId() + " " + fact.targetId() + " "
                + fact.success() + " " + fact.reasonCode() + " " + fact.errorCode() + " " + fact.sourceIp()).toList());
    }

    /** Sends no link and says nothing; the audit has this. */
    private void assertNotSent(String email, String code, String recorded) {
        int before = mails.size();
        assertFalse(owner.sendPlatformSetupLink(email, code, ADDRESS), recorded);
        assertEquals(List.of("RECOVERY_CODE_USED null " + recorded + " " + MASKED_ADDRESS), audited(1));
        assertEquals(before, mails.size());
    }

    /** The last audit facts, in order. */
    private List<String> audited(int last) {
        List<IdentityAuditFact> facts = audit.facts();
        return facts.subList(facts.size() - last, facts.size()).stream().map(fact -> fact.action() + " "
            + fact.actorIdentityId() + " " + fact.targetId() + " " + fact.success() + " " + fact.reasonCode() + " "
            + fact.errorCode() + " " + fact.sourceIp()).toList();
    }

    /** Sets the administrator up with a link of an operator and returns the recovery codes. */
    private List<String> setUp(long administrator, String credentialId) throws SQLException {
        String token = "setup of " + administrator;
        link(token, administrator, "OPERATOR_RESET");
        List<String> codes = owner.newPlatformRecoveryCodes();
        assertEquals(PlatformSetupOutcome.COMPLETED, complete(token, codes, credentialId));
        return codes;
    }

    private boolean send(long administrator, String code) {
        return owner.sendPlatformSetupLink(email(administrator), code, ADDRESS);
    }

    private static OperatorSetupRequest ofAnOperator(long administrator) {
        return new OperatorSetupRequest(email(administrator), "alice", "lost the phone, ticket 4711", "met in person");
    }

    private static String email(long identity) {
        return "admin-" + identity + "@example.invalid";
    }

    /** The token of a mail's link, which is in the fragment and nowhere else. */
    private String token(int mail) {
        String url = mails.get(mail).variables().get("setupUrl");
        assertTrue(url.matches(Pattern.quote(PAGE) + "#token=[A-Za-z0-9_-]{43}"), url);
        return url.substring(url.indexOf('=') + 1);
    }

    private PlatformSetupOutcome complete(String token, List<String> codes, String... credentialIds) {
        return complete(token, null, codes, credentialIds);
    }

    private PlatformSetupOutcome complete(String token, String usedCode, List<String> codes, String... credentialIds) {
        return owner.completePlatformSetup(completion(token, usedCode, codes, credentialIds));
    }

    private static PlatformSetupCompletion completion(String token, String usedCode, List<String> codes,
                                                      String... credentialIds) {
        return new PlatformSetupCompletion(token, usedCode, Stream.of(credentialIds).map(id -> new NewPlatformPasskey(
            id, "attestation-object", List.of("internal"), 0, true, true, "The " + id)).toList(), codes, ADDRESS);
    }

    private boolean signIn(String credentialId) {
        return owner.completePlatformPasskeyLogin(new PlatformPasskeyUse(credentialId, 0, true, ADDRESS, null));
    }

    private boolean use(long administrator, String code) {
        return unitOfWork.required(() -> credentials.useRecoveryCode(email(administrator), code, ADDRESS)).isPresent();
    }

    /** The identity's status, its staff credentials and token version, and whether the bootstrap is still open. */
    private static String state(long identity) throws SQLException {
        return DATABASE.query("SELECT i.status || ', ' || coalesce(i.password_hash || ' ' || i.mfa_secret_encrypted"
            + " || CASE WHEN i.mfa_enabled THEN ' TRUE' ELSE ' FALSE' END, 'no password') || ', version '"
            + " || i.token_version || CASE WHEN b.completed_at IS NULL THEN ', open' ELSE ', closed' END"
            + " FROM sys_identity i, sys_bootstrap_state b WHERE i.id = " + identity);
    }

    private static String count(String table) throws SQLException {
        return DATABASE.query("SELECT count(*) FROM " + table);
    }

    private static void link(String token, long identity, String purpose) throws SQLException {
        DATABASE.execute("INSERT INTO sys_setup_token (id, identity_id, purpose, token_hash, expires_at) VALUES ("
            + IDS.incrementAndGet() + ", " + identity + ", '" + purpose + "', '" + hash(token)
            + "', now() + INTERVAL '1 hour')");
    }

    private static String link(String token) throws SQLException {
        return DATABASE.query("SELECT CASE WHEN used_at IS NULL THEN 'open' ELSE 'used' END FROM sys_setup_token"
            + " WHERE token_hash = '" + hash(token) + "'");
    }

    private static String id(String token) throws SQLException {
        return DATABASE.query("SELECT id FROM sys_setup_token WHERE token_hash = '" + hash(token) + "'");
    }

    private static String hash(String token) {
        return SecretHashing.sha256Base64Url(token);
    }

    /** An administrator who has opened a setup link before. */
    private static long administrator(String status) throws SQLException {
        long id = identity(status);
        DATABASE.execute("INSERT INTO sys_platform_admin (id, identity_id, role, status, webauthn_user_handle) VALUES ("
            + id + ", " + id + ", 'PLATFORM_SUPER_ADMIN', 'ACTIVE', 'handle-of-" + id + "')");
        return id;
    }

    private static long identity(String status) throws SQLException {
        long id = IDS.incrementAndGet();
        DATABASE.execute("INSERT INTO sys_identity (id, username, email, status) VALUES (" + id + ", 'admin-" + id
            + "', 'admin-" + id + "@example.invalid', '" + status + "')");
        return id;
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    @EnableJpaRepositories(basePackageClasses = IdentityRepository.class)
    @EntityScan(basePackages = "io.brix.platform.identity.entity")
    static class JpaConfig {
    }
}
