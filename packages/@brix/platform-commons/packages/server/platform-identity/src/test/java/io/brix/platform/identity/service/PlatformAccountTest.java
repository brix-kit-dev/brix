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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import io.brix.platform.identity.core.SnowflakeIdGenerator;
import io.brix.platform.identity.event.IdentityAuditFact;
import io.brix.platform.identity.repository.IdentityRepository;
import io.brix.platform.identity.repository.PlatformAdminRepository;
import io.brix.platform.identity.repository.PlatformPasskeyRepository;
import io.brix.platform.identity.repository.PlatformRecoveryCodeRepository;
import io.brix.platform.identity.repository.SetupTokenRepository;
import io.runtime.sdk.capability.IdentityAccountCapability;
import io.runtime.sdk.capability.IdentityAccountCapability.NewPlatformPasskey;
import io.runtime.sdk.capability.IdentityAccountCapability.PlatformAccountOutcome;
import io.runtime.sdk.capability.IdentityAccountCapability.PlatformAccountRecord;
import io.runtime.sdk.capability.IdentityAccountCapability.PlatformPasskeySummary;
import io.runtime.sdk.capability.IdentityAccountCapability.PlatformPasskeyUse;
import io.runtime.sdk.capability.UnitOfWork;

/**
 * What platform administrators change about their own passkeys and recovery codes (identity-auth
 * {@code BRX-IA-CRED-002}, {@code BRX-IA-CRED-004}, {@code BRX-IA-AUDIT-001}): on PostgreSQL, because it is about what
 * one transaction changes and about requests that meet.
 */
@EnabledIfEnvironmentVariable(named = "BRIX_P0_POSTGRES_URL", matches = "jdbc:postgresql:.+")
@DataJpaTest(properties = {"spring.jpa.hibernate.ddl-auto=validate", "spring.datasource.hikari.maximum-pool-size=10"})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ContextConfiguration(classes = PlatformSetupTest.JpaConfig.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DirtiesContext
@ExtendWith(OutputCaptureExtension.class)
class PlatformAccountTest {

    private static final IdentityPostgres DATABASE = new IdentityPostgres();
    private static final AtomicLong IDS = new AtomicLong();
    private static final String ADDRESS = "203.0.113.9";
    private static final String MASKED_ADDRESS = "203.0.113.0/24";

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
    private PlatformTransactionManager transactions;

    private final RecordedAuditFacts audit = new RecordedAuditFacts();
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
        unitOfWork = new TransactionTemplateUnitOfWork(transactions, IdentityPostgres.LIMIT_SECONDS);
        credentials = new PlatformCredentials(identities, administrators, passkeys, recoveryCodes,
            new SnowflakeIdGenerator(1), audit.publisher());
        owner = new IdentityAccountCapabilityImpl(identities, administrators, Optional.of(audit.publisher()),
            unitOfWork, Optional.empty(), Optional.empty(), null, credentials, null,
            new PlatformAccount(credentials, links, audit.publisher()));
    }

    @Test
    void theAccountSaysWhatItsPersonSignsInAndRecoversWith() throws SQLException {
        long administrator = administrator("laptop");
        List<String> codes = List.copyOf(PlatformCredentials.newRecoveryCodes());
        assertEquals(PlatformAccountOutcome.DONE, owner.replacePlatformRecoveryCodes("laptop", codes, ADDRESS));
        assertEquals(PlatformAccountOutcome.DONE, owner.addPlatformPasskey("laptop", passkey("key", false), ADDRESS));
        assertTrue(use(administrator, codes.get(0)));
        assertTrue(signIn("key"));
        administrator("theirs");

        PlatformAccountRecord account = owner.findPlatformAccount("laptop").orElseThrow();

        assertEquals(administrator, account.identityId());
        assertEquals("admin-" + administrator + "@example.invalid", account.email());
        assertEquals("handle-of-" + administrator, account.userHandle());
        assertEquals(9, account.recoveryCodesLeft());
        assertEquals("t", DATABASE.query("SELECT DISTINCT created_at = '" + account.recoveryCodesMadeAt()
            + "' FROM sys_platform_recovery_code"), "the person knows by it which codes these are");
        assertNull(owner.findPlatformAccount("theirs").orElseThrow().recoveryCodesMadeAt());
        assertEquals(List.of("laptop The laptop [internal] true", "key The key [internal] false"),
            account.passkeys().stream().map(passkey -> passkey.credentialId() + " " + passkey.label() + " "
                + passkey.transports() + " " + passkey.backupEligible()).toList());
        assertNull(account.passkeys().get(0).lastUsedAt());
        assertNotNull(account.passkeys().get(1).lastUsedAt());
        assertTrue(account.passkeys().stream().allMatch(passkey -> passkey.registeredAt() != null));
        assertEquals(Optional.of(account), owner.findPlatformAccount("key"), "it is one account with either");
    }

    @Test
    void anotherPasskeySignsInBesideTheFirst() throws SQLException {
        long administrator = administrator("laptop");

        assertEquals(PlatformAccountOutcome.DONE, owner.addPlatformPasskey("laptop", passkey("key", false), ADDRESS));

        String row = DATABASE.query("SELECT id FROM sys_platform_passkey WHERE credential_id = 'key'");
        assertEquals(List.of("PASSKEY_REGISTERED " + administrator + " PASSKEY " + row + " platform-account null "
            + MASKED_ADDRESS), audited(1));
        assertEquals("The key", lastTargetName());
        assertTrue(signIn("laptop"));
        assertTrue(signIn("key"));

        long other = administrator("theirs");
        assertEquals(PlatformAccountOutcome.PASSKEY_TAKEN,
            owner.addPlatformPasskey("theirs", passkey("key", false), ADDRESS));
        assertEquals(List.of("PASSKEY_REGISTERED " + other + " IDENTITY " + other + " platform-account passkey-taken "
            + MASKED_ADDRESS), audited(1), "who was refused had signed in, so they are the actor");
        assertEquals(1, owner.findPlatformAccount("theirs").orElseThrow().passkeys().size());
    }

    @Test
    void aPasskeyThatIsRemovedSignsNobodyInAnyMore() throws SQLException {
        long administrator = administrator("laptop");
        owner.addPlatformPasskey("laptop", passkey("key", false), ADDRESS);
        String row = DATABASE.query("SELECT id FROM sys_platform_passkey WHERE credential_id = 'laptop'");

        assertEquals(PlatformAccountOutcome.DONE, owner.removePlatformPasskey("key", "laptop", ADDRESS));

        assertEquals(List.of("PASSKEY_REMOVED " + administrator + " PASSKEY " + row + " platform-account null "
            + MASKED_ADDRESS), audited(1));
        assertEquals("The laptop", lastTargetName(), "nothing else says any more which one it was");
        assertFalse(signIn("laptop"));
        assertEquals(Optional.empty(), owner.findPlatformPasskey("laptop"), "so no session of it is renewed either");
        assertTrue(signIn("key"));
    }

    @Test
    void theLastPasskeyStays(CapturedOutput output) throws Exception {
        long administrator = administrator("laptop");

        assertEquals(PlatformAccountOutcome.LAST_PASSKEY, owner.removePlatformPasskey("laptop", "laptop", ADDRESS));
        assertEquals(List.of("PASSKEY_REMOVED " + administrator + " IDENTITY " + administrator
            + " platform-account last-passkey " + MASKED_ADDRESS), audited(1));
        assertTrue(output.getAll().contains("platform account change refused: identity=" + administrator
            + " action=PASSKEY_REMOVED reason=last-passkey source=" + ADDRESS));
        assertTrue(signIn("laptop"));

        owner.addPlatformPasskey("laptop", passkey("key", false), ADDRESS);
        assertEquals(List.of(PlatformAccountOutcome.DONE, PlatformAccountOutcome.LAST_PASSKEY),
            DATABASE.together(administrator, List.<Callable<PlatformAccountOutcome>>of(
                () -> owner.removePlatformPasskey("key", "laptop", ADDRESS),
                () -> owner.removePlatformPasskey("key", "key", ADDRESS))));
        assertTrue(signIn("key"));
    }

    /** Whoever gets hold of a login could otherwise register more than their owner can ever look through. */
    @Test
    void aPersonHasOnlySoManyPasskeys() throws Exception {
        long administrator = administrator("laptop");
        for (int number = 2; number < IdentityAccountCapability.MAX_PLATFORM_PASSKEYS; number++) {
            assertEquals(PlatformAccountOutcome.DONE,
                owner.addPlatformPasskey("laptop", passkey("key-" + number, false), ADDRESS));
        }

        assertEquals(List.of(PlatformAccountOutcome.DONE, PlatformAccountOutcome.TOO_MANY_PASSKEYS),
            DATABASE.together(administrator, List.<Callable<PlatformAccountOutcome>>of(
                () -> owner.addPlatformPasskey("laptop", passkey("phone", true), ADDRESS),
                () -> owner.addPlatformPasskey("laptop", passkey("tablet", true), ADDRESS))));
        assertEquals(List.of("PASSKEY_REGISTERED " + administrator + " IDENTITY " + administrator
            + " platform-account too-many-passkeys " + MASKED_ADDRESS), audited(1));

        assertEquals(PlatformAccountOutcome.DONE, owner.removePlatformPasskey("laptop", "phone", ADDRESS));
        assertEquals(PlatformAccountOutcome.DONE,
            owner.addPlatformPasskey("laptop", passkey("tablet", true), ADDRESS));
    }

    /** Whoever has it removed twice, or names somebody else's, is told nothing about that. */
    @Test
    void aPasskeyThatThePersonDoesNotHaveIsAsGoodAsRemoved() throws SQLException {
        administrator("laptop");
        administrator("somebody-else");
        int recorded = audit.facts().size();

        for (String credentialId : List.of("somebody-else", "never-made")) {
            assertEquals(PlatformAccountOutcome.DONE, owner.removePlatformPasskey("laptop", credentialId, ADDRESS));
        }

        assertEquals(recorded, audit.facts().size());
        assertTrue(signIn("somebody-else"));
    }

    @Test
    void newRecoveryCodesEndTheOnesBeforeAndTheLinksThatWereAskedForWithOne() throws SQLException {
        long administrator = administrator("laptop");
        List<String> before = PlatformCredentials.newRecoveryCodes();
        List<String> after = PlatformCredentials.newRecoveryCodes();
        owner.replacePlatformRecoveryCodes("laptop", before, ADDRESS);
        long other = administrator("somebody-else");
        link(administrator, "RECOVERY_CODE");
        link(administrator, "OPERATOR_RESET");
        link(administrator, "TENANT_FIRST_OWNER_SETUP");
        link(other, "RECOVERY_CODE");

        assertEquals(PlatformAccountOutcome.DONE, owner.replacePlatformRecoveryCodes("laptop", after, ADDRESS));

        assertEquals(List.of("RECOVERY_CODES_GENERATED " + administrator + " IDENTITY " + administrator
            + " platform-account null " + MASKED_ADDRESS), audited(1));
        assertFalse(use(administrator, before.get(0)));
        assertTrue(use(administrator, after.get(0)));
        assertEquals("OPERATOR_RESET " + administrator + ",RECOVERY_CODE " + other + ",TENANT_FIRST_OWNER_SETUP "
            + administrator, DATABASE.query("SELECT string_agg(purpose || ' ' || identity_id, ',' ORDER BY purpose)"
                + " FROM sys_setup_token WHERE used_at IS NULL"));
        assertThrows(IllegalArgumentException.class,
            () -> owner.replacePlatformRecoveryCodes("laptop", after.subList(0, 9), ADDRESS));
        assertTrue(use(administrator, after.get(1)));
        int recorded = audit.facts().size();
        assertEquals(PlatformAccountOutcome.DONE, owner.replacePlatformRecoveryCodes("laptop", after, ADDRESS),
            "the answer was lost, so the page sends the same ones again");
        assertEquals(8, owner.findPlatformAccount("laptop").orElseThrow().recoveryCodesLeft(),
            "those that were used stay used");
        assertEquals(recorded, audit.facts().size());
    }

    /** The passkey may be gone since the login: removed on another device, or by a new setup. */
    @Test
    void whoSignedInWithAPasskeyThatIsGoneChangesNothing() throws SQLException {
        administrator("laptop");
        owner.addPlatformPasskey("laptop", passkey("key", false), ADDRESS);
        owner.removePlatformPasskey("key", "laptop", ADDRESS);

        assertNothingChanges("laptop", "null");
        for (String unknown : new String[] {"never-made", "", null}) {
            assertNothingChanges(unknown, "null");
        }
    }

    @Test
    void whoMayNotSignInChangesNothing() throws SQLException {
        long administrator = administrator("laptop");

        for (String status : List.of("LOCKED", "DISABLED", "PENDING_SETUP")) {
            DATABASE.execute("UPDATE sys_identity SET status = '" + status + "' WHERE id = " + administrator);
            assertNothingChanges("laptop", String.valueOf(administrator));
        }
        DATABASE.execute("UPDATE sys_identity SET status = 'ACTIVE' WHERE id = " + administrator);
        DATABASE.execute("UPDATE sys_platform_admin SET status = 'REVOKED' WHERE identity_id = " + administrator);
        assertNothingChanges("laptop", String.valueOf(administrator));
    }

    @Test
    void whoIsDisabledOrLosesThePasskeyMeanwhileChangesNothing() throws Exception {
        long administrator = administrator("laptop");

        assertEquals(PlatformAccountOutcome.NOT_VERIFIED, DATABASE.whileItChanges(administrator,
            "status = 'DISABLED'", () -> owner.addPlatformPasskey("laptop", passkey("key", false), ADDRESS)));
        DATABASE.execute("UPDATE sys_identity SET status = 'ACTIVE' WHERE id = " + administrator);
        owner.addPlatformPasskey("laptop", passkey("phone", true), ADDRESS);
        assertEquals(List.of(PlatformAccountOutcome.DONE, PlatformAccountOutcome.NOT_VERIFIED),
            DATABASE.together(administrator, List.<Callable<PlatformAccountOutcome>>of(
                () -> owner.removePlatformPasskey("phone", "laptop", ADDRESS),
                () -> owner.addPlatformPasskey("laptop", passkey("key", false), ADDRESS))));

        assertEquals("phone", DATABASE.query("SELECT string_agg(credential_id, ',') FROM sys_platform_passkey"));
    }

    @Test
    void nothingChangesThatTheAuditDoesNotTake() throws SQLException {
        long administrator = administrator("laptop");
        owner.addPlatformPasskey("laptop", passkey("key", false), ADDRESS);
        List<String> codes = PlatformCredentials.newRecoveryCodes();
        owner.replacePlatformRecoveryCodes("laptop", codes, ADDRESS);

        audit.failing = true;
        assertThrows(IllegalStateException.class, () -> owner.removePlatformPasskey("laptop", "key", ADDRESS));
        assertThrows(IllegalStateException.class,
            () -> owner.addPlatformPasskey("laptop", passkey("phone", true), ADDRESS));
        assertThrows(IllegalStateException.class, () -> owner.replacePlatformRecoveryCodes("laptop",
            PlatformCredentials.newRecoveryCodes(), ADDRESS));
        audit.failing = false;

        assertEquals(List.of("laptop", "key"), owner.findPlatformAccount("laptop").orElseThrow().passkeys().stream()
            .map(PlatformPasskeySummary::credentialId).toList());
        assertTrue(use(administrator, codes.get(0)));
    }

    /** The person may work as staff too, with a password, a TOTP factor and sessions of their own. */
    @Test
    void theStaffLoginOfTheSamePersonStaysAsItIs() throws SQLException {
        long administrator = administrator("laptop");
        DATABASE.execute("UPDATE sys_identity SET password_hash = 'hash', mfa_enabled = TRUE, token_version = 3,"
            + " mfa_secret_encrypted = 'secret' WHERE id = " + administrator);

        owner.addPlatformPasskey("laptop", passkey("key", false), ADDRESS);
        owner.removePlatformPasskey("key", "laptop", ADDRESS);
        owner.replacePlatformRecoveryCodes("key", PlatformCredentials.newRecoveryCodes(), ADDRESS);

        assertEquals("ACTIVE hash secret true 3", DATABASE.query("SELECT status || ' ' || password_hash || ' '"
            + " || mfa_secret_encrypted || ' ' || mfa_enabled || ' ' || token_version FROM sys_identity WHERE id = "
            + administrator));
    }

    @Test
    void anOwnerWithoutPasskeysHasNoAccounts() {
        IdentityAccountCapabilityImpl without =
            new IdentityAccountCapabilityImpl(identities, administrators, Optional.empty(), unitOfWork);

        assertEquals(Optional.empty(), without.findPlatformAccount("laptop"));
        assertEquals(PlatformAccountOutcome.NOT_VERIFIED,
            without.addPlatformPasskey("laptop", passkey("key", false), ADDRESS));
        assertEquals(PlatformAccountOutcome.NOT_VERIFIED, without.removePlatformPasskey("laptop", "key", ADDRESS));
        assertEquals(PlatformAccountOutcome.NOT_VERIFIED,
            without.replacePlatformRecoveryCodes("laptop", List.of(), ADDRESS));
    }

    private String lastTargetName() {
        return audit.facts().get(audit.facts().size() - 1).targetName();
    }

    /** Not one of the three changes, and each time the audit says so; {@code target} is whose passkey it is. */
    private void assertNothingChanges(String verifiedWith, String target) throws SQLException {
        String before = everything();
        assertEquals(Optional.empty(), owner.findPlatformAccount(verifiedWith));
        assertEquals(PlatformAccountOutcome.NOT_VERIFIED,
            owner.addPlatformPasskey(verifiedWith, passkey("another", true), ADDRESS));
        assertEquals(PlatformAccountOutcome.NOT_VERIFIED, owner.removePlatformPasskey(verifiedWith, "key", ADDRESS));
        assertEquals(PlatformAccountOutcome.NOT_VERIFIED,
            owner.replacePlatformRecoveryCodes(verifiedWith, PlatformCredentials.newRecoveryCodes(), ADDRESS));
        assertEquals(before, everything());
        assertEquals(Stream.of("PASSKEY_REGISTERED", "PASSKEY_REMOVED", "RECOVERY_CODES_GENERATED")
            .map(action -> action + " null IDENTITY " + target + " platform-account not-verified " + MASKED_ADDRESS)
            .toList(), audited(3));
    }

    private static String everything() throws SQLException {
        return DATABASE.query("SELECT (SELECT string_agg(credential_id, ',' ORDER BY id) FROM sys_platform_passkey)"
            + " || ' ' || (SELECT count(*) FROM sys_platform_recovery_code)");
    }

    /** The last audit facts, in order. */
    private List<String> audited(int last) {
        List<IdentityAuditFact> facts = audit.facts();
        return facts.subList(facts.size() - last, facts.size()).stream().map(fact -> {
            assertEquals(fact.errorCode() == null, fact.success());
            return fact.action() + " " + fact.actorIdentityId() + " " + fact.targetType() + " " + fact.targetId() + " "
                + fact.reasonCode() + " " + fact.errorCode() + " " + fact.sourceIp();
        }).toList();
    }

    private boolean signIn(String credentialId) {
        return owner.completePlatformPasskeyLogin(new PlatformPasskeyUse(credentialId, 0, true, ADDRESS, null));
    }

    private boolean use(long administrator, String code) {
        return unitOfWork.required(() -> credentials.useRecoveryCode("admin-" + administrator + "@example.invalid",
            code, ADDRESS)).isPresent();
    }

    private static NewPlatformPasskey passkey(String credentialId, boolean synced) {
        return new NewPlatformPasskey(credentialId, "attestation-object", List.of("internal"), 0, synced, synced,
            "The " + credentialId);
    }

    private static void link(long identity, String purpose) throws SQLException {
        long id = IDS.incrementAndGet();
        DATABASE.execute("INSERT INTO sys_setup_token (id, identity_id, purpose, token_hash, expires_at) VALUES ("
            + id + ", " + identity + ", '" + purpose + "', 'link-" + id + "', now() + INTERVAL '1 hour')");
    }

    /** An administrator with one passkey, which may be copied to other devices, and no recovery codes. */
    private long administrator(String credentialId) throws SQLException {
        long id = IDS.incrementAndGet();
        DATABASE.execute("INSERT INTO sys_identity (id, username, email, status) VALUES (" + id + ", 'admin-" + id
            + "', 'admin-" + id + "@example.invalid', 'ACTIVE')");
        DATABASE.execute("INSERT INTO sys_platform_admin (id, identity_id, role, status, webauthn_user_handle) VALUES ("
            + id + ", " + id + ", 'PLATFORM_SUPER_ADMIN', 'ACTIVE', 'handle-of-" + id + "')");
        assertTrue(unitOfWork.required(() -> credentials.register(id, passkey(credentialId, true),
            "test", ADDRESS)));
        return id;
    }
}
