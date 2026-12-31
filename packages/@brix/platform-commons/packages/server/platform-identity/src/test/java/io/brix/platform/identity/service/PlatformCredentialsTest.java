/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 */
package io.brix.platform.identity.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.IntStream;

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
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import io.brix.platform.identity.core.IdGenerator;
import io.brix.platform.identity.core.SnowflakeIdGenerator;
import io.brix.platform.identity.entity.PlatformAdmin;
import io.brix.platform.identity.event.IdentityAuditFact;
import io.brix.platform.identity.repository.IdentityRepository;
import io.brix.platform.identity.repository.PlatformAdminRepository;
import io.brix.platform.identity.repository.PlatformPasskeyRepository;
import io.brix.platform.identity.repository.PlatformRecoveryCodeRepository;
import io.brix.platform.identity.security.SecretHashing;
import io.runtime.sdk.capability.IdentityAccountCapability.NewPlatformPasskey;
import io.runtime.sdk.capability.IdentityAccountCapability.PlatformLoginRefusal;
import io.runtime.sdk.capability.IdentityAccountCapability.PlatformPasskeyRecord;
import io.runtime.sdk.capability.IdentityAccountCapability.PlatformPasskeyUse;
import io.runtime.sdk.capability.IdentityAccountCapability.PlatformSessionEnd;
import io.runtime.sdk.capability.UnitOfWork;

/**
 * The passkeys and recovery codes of platform administrators, on the tables that the owner's migrations make
 * (identity-auth {@code BRX-IA-CRED-002}, {@code BRX-IA-RECOVERY-001}; M1 slice 4, point 2).
 */
@EnabledIfEnvironmentVariable(named = "BRIX_P0_POSTGRES_URL", matches = "jdbc:postgresql:.+")
@DataJpaTest(properties = {"spring.jpa.hibernate.ddl-auto=validate", "spring.datasource.hikari.maximum-pool-size=10"})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ContextConfiguration(classes = PlatformCredentialsTest.JpaConfig.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DirtiesContext
@ExtendWith(OutputCaptureExtension.class)
class PlatformCredentialsTest {

    private static final IdentityPostgres DATABASE = new IdentityPostgres();
    private static final AtomicLong IDS = new AtomicLong();
    private static final String ADDRESS = "203.0.113.9";
    private static final String MASKED_ADDRESS = "203.0.113.0/24";
    /** Ten codes as the hosted page shows them. */
    private static final List<String> CODES =
        IntStream.range(0, 10).mapToObj(n -> "ABCDE-FGHJK-MNPQR-STVWX-YZ00" + n).toList();
    private static final List<String> OTHER_CODES =
        IntStream.range(0, 10).mapToObj(n -> "ZZZZZ-ZZZZZ-ZZZZZ-ZZZZZ-ZZ00" + n).toList();

    @Autowired
    private IdentityRepository identities;

    @Autowired
    private PlatformAdminRepository administrators;

    @Autowired
    private PlatformPasskeyRepository passkeys;

    @Autowired
    private PlatformRecoveryCodeRepository recoveryCodes;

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
    void owner() {
        unitOfWork = new TransactionTemplateUnitOfWork(transactions, IdentityPostgres.LIMIT_SECONDS);
        credentials = withIds(new SnowflakeIdGenerator(1));
        owner = new IdentityAccountCapabilityImpl(identities, administrators, Optional.of(audit.publisher()),
            unitOfWork, Optional.empty(), Optional.empty(), null, credentials, null, null);
    }

    @Test
    void theProtocolSurfaceFindsWhatItChecksASignatureWith() throws SQLException {
        long administrator = administrator();
        String userHandle = unitOfWork.required(() -> credentials.userHandle(administrator));
        String credentialId = passkey(administrator, 5);

        assertEquals(Optional.of(new PlatformPasskeyRecord(administrator, userHandle, credentialId,
            "attestation-object", List.of("internal", "hybrid"), true)), owner.findPlatformPasskey(credentialId));
        assertEquals(List.of("PASSKEY_REGISTERED"), audit.actions());
        assertEquals("PASSKEY", audit.facts().get(0).targetType(), "by its own id, not by the credential id");
        assertEquals(passkeyOf(administrator, "id"), audit.facts().get(0).targetId());

        assertEquals(Optional.empty(), owner.findPlatformPasskey("another"));
        assertEquals(Optional.empty(), owner.findPlatformPasskey(null));
    }

    @Test
    void anAdministratorKeepsOneUserHandleOfTheirOwn() throws SQLException {
        long one = administrator();
        long other = administrator();

        String handle = unitOfWork.required(() -> credentials.userHandle(one));

        assertEquals(64, Base64.getUrlDecoder().decode(handle).length);
        assertEquals(handle, unitOfWork.required(() -> credentials.userHandle(one)));
        assertNotEquals(handle, unitOfWork.required(() -> credentials.userHandle(other)));
    }

    /** Whoever ends the grant by hand meanwhile does not lock the identity first. */
    @Test
    void aGrantThatIsRevokedWhileItGetsItsUserHandleStaysRevoked() throws Exception {
        long administrator = administrator();

        String handle = DATABASE.whileItsGrantChanges(administrator, "status = 'REVOKED', notes = 'left'",
            () -> unitOfWork.required(() -> credentials.userHandle(administrator)));

        assertEquals("REVOKED left " + handle, DATABASE.query("SELECT status || ' ' || notes || ' '"
            + " || webauthn_user_handle FROM sys_platform_admin WHERE identity_id = " + administrator));
    }

    /** The setup with a password reads the grant, computes the password's hash and then writes the whole row. */
    @Test
    void theUserHandleStaysWhenAnOlderCopyOfTheGrantIsSaved() throws SQLException {
        long administrator = administrator();
        TransactionTemplate meanwhile = new TransactionTemplate(transactions);
        meanwhile.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

        String handle = unitOfWork.required(() -> {
            PlatformAdmin older = administrators.findByIdentityId(administrator).orElseThrow();
            String given = meanwhile.execute(status -> credentials.userHandle(administrator));
            older.setMfaEnabled(true);
            administrators.save(older);
            return given;
        });

        assertEquals(handle, unitOfWork.required(() -> credentials.userHandle(administrator)));
    }

    @Test
    void changesForOneAdministratorHappenOneAfterTheOther() throws Exception {
        long administrator = administrator();
        Callable<String> handle = () -> unitOfWork.required(() -> credentials.userHandle(administrator));
        List<String> handles = DATABASE.together(administrator, List.of(handle, handle));
        assertEquals(handles.get(0), handles.get(1));

        Callable<Boolean> registration = () -> unitOfWork.required(() -> credentials.register(administrator,
            newPasskey("credential-" + administrator, 5), "initial-setup", ADDRESS));
        assertEquals(List.of(true, false), DATABASE.together(administrator, List.of(registration, registration)));

        Callable<Boolean> generation = () -> {
            codes(administrator, CODES);
            return true;
        };
        DATABASE.together(administrator, List.of(generation, generation));
        assertEquals("10", DATABASE.query("SELECT count(*) FROM sys_platform_recovery_code WHERE identity_id = "
            + administrator));
    }

    @Test
    void theLongestCredentialIdAndACertificateChainAreKeptWhole() throws SQLException {
        long administrator = administrator();
        String credentialId = "A".repeat(1363) + "_";
        String attestation = "o2NmbXRmcGFja2Vk".repeat(1000);
        unitOfWork.required(() -> {
            credentials.userHandle(administrator);
            return credentials.register(administrator, new NewPlatformPasskey(credentialId, attestation,
                List.of("usb", "nfc", "ble", "smart-card", "hybrid", "internal", "usb4"), 0, false, false,
                "\uD83D\uDD11".repeat(64)), "initial-setup", ADDRESS);
        });

        PlatformPasskeyRecord found = owner.findPlatformPasskey(credentialId).orElseThrow();
        assertEquals(attestation, found.attestationObject());
        assertEquals(7, found.transports().size());
        assertTrue(signIn(credentialId, 4_294_967_295L), "the largest counter there is");
    }

    /** Two hosts with the same number give the same id sooner or later. */
    @Test
    void anIdThatIsTakenIsAnErrorAndNotSomebodyElsesRow() throws SQLException {
        long one = administrator();
        long other = administrator();
        passkey(one, 5);
        codes(one, CODES);
        assertTrue(use(one, CODES.get(0)));
        String passkeyId = passkeyOf(one, "id");
        String codeId = DATABASE.query("SELECT id FROM sys_platform_recovery_code WHERE used_at IS NOT NULL"
            + " AND identity_id = " + one);

        credentials = withIds(Long.parseLong(passkeyId));
        assertThrows(RuntimeException.class, () -> passkey(other, 9));
        assertEquals("5", passkeyOf(one, "signature_count"));

        credentials = withIds(Long.parseLong(codeId));
        assertThrows(RuntimeException.class, () -> codes(other, CODES));
        assertFalse(use(one, CODES.get(0)), "a code that was used stays used");
    }

    @Test
    void nothingHappensThatTheAuditDoesNotTake() throws SQLException {
        long administrator = administrator();
        String credentialId = passkey(administrator, 5);
        codes(administrator, CODES);

        audit.failing = true;
        assertThrows(IllegalStateException.class, () -> signIn(credentialId, 6));
        assertThrows(IllegalStateException.class, () -> signIn(credentialId, 4), "nor a refusal");
        assertThrows(IllegalStateException.class, () -> use(administrator, CODES.get(0)));
        assertThrows(IllegalStateException.class, () -> codes(administrator, OTHER_CODES));
        assertThrows(IllegalStateException.class, () -> unitOfWork.required(() -> credentials.register(administrator,
            newPasskey("another", 0), "initial-setup", ADDRESS)));
        audit.failing = false;

        assertEquals("5", passkeyOf(administrator, "signature_count"), "the one passkey, not used");
        assertEquals("never", lastLogin(administrator));
        assertTrue(use(administrator, CODES.get(0)));
        assertTrue(signIn(credentialId, 6));
    }

    @Test
    void aPasskeyIsRegisteredOnceWhoeverBringsItAgain() throws SQLException {
        long one = administrator();
        long other = administrator();
        String credentialId = passkey(one, 5);
        unitOfWork.required(() -> credentials.userHandle(other));

        for (long administrator : List.of(one, other)) {
            assertFalse(unitOfWork.required(() -> credentials.register(administrator, newPasskey(credentialId, 9),
                "initial-setup", ADDRESS)));
        }

        assertEquals("1", DATABASE.query("SELECT count(*) FROM sys_platform_passkey WHERE credential_id = '"
            + credentialId + "'"));
        assertEquals("5", passkeyOf(one, "signature_count"));
        assertEquals(List.of("PASSKEY_REGISTERED"), audit.actions(), "a refusal records no registration");
    }

    @Test
    void aLoginRecordsItselfAndTheUseOfThePasskey() throws SQLException {
        long administrator = administrator();
        String credentialId = passkey(administrator, 5);
        DATABASE.execute("UPDATE sys_identity SET failed_login_count = 5, locked_until = now() + interval '1 hour'"
            + " WHERE id = " + administrator);

        assertTrue(signIn(credentialId, 6));

        assertEquals("6 true true", DATABASE.query("SELECT concat_ws(' ', signature_count,"
            + " CASE WHEN backed_up THEN 'true' ELSE 'false' END, CASE WHEN last_used_at > now() - interval '1 minute'"
            + " THEN 'true' ELSE 'false' END) FROM sys_platform_passkey WHERE identity_id = " + administrator));
        assertEquals(ADDRESS + " today, 5 failures of the old login, locked, version 1", DATABASE.query(
            "SELECT last_login_ip || CASE WHEN last_login_at > now() - interval '1 minute' THEN ' today, ' ELSE ' ' END"
            + " || failed_login_count || ' failures of the old login, '"
            + " || CASE WHEN locked_until > now() THEN 'locked' ELSE 'open' END || ', version ' || token_version"
            + " FROM sys_identity WHERE id = " + administrator), "the login with the password keeps its own lock");
        IdentityAuditFact login = audit.facts().get(1);
        assertEquals("SUPER_ADMIN_LOGIN_SUCCESS " + administrator + " " + passkeyOf(administrator, "id")
            + " true passkey null " + MASKED_ADDRESS, summary(login));
        assertEquals("PASSKEY Laptop", login.targetType() + " " + login.targetName(), "which of their passkeys it was");
    }

    /** Before a sensitive operation, whoever is signed in uses their passkey once more (super-admin BRX-SA-AUTH-007). */
    @Test
    void whoIsSignedInAlreadyOnlyConfirmsWhoTheyAre() throws SQLException {
        long administrator = administrator();
        long other = administrator();
        String credentialId = passkey(administrator, 5);

        assertTrue(signIn(credentialId, 6, administrator));
        assertEquals("SUPER_ADMIN_REVERIFIED " + administrator + " " + passkeyOf(administrator, "id")
            + " true passkey null " + MASKED_ADDRESS, summary(audit.facts().get(1)));
        assertEquals("PASSKEY Laptop", audit.facts().get(1).targetType() + " " + audit.facts().get(1).targetName());
        assertEquals("6", passkeyOf(administrator, "signature_count"));
        assertEquals("never", lastLogin(administrator), "it is no login");

        assertFalse(signIn(credentialId, 6, administrator));
        assertEquals("SUPER_ADMIN_LOGIN_FAILED null " + administrator + " false passkey signature-counter "
            + MASKED_ADDRESS, summary(audit.facts().get(2)), "what is refused is refused as at a login");

        assertTrue(signIn(credentialId, 7, other));
        assertEquals("SUPER_ADMIN_LOGIN_SUCCESS", audit.facts().get(3).action(), "somebody else was signed in");
    }

    /** WebAuthn Level 3 §7.2: a counter that does not grow may come from a copy of the passkey. */
    @Test
    void aSignatureCounterThatDoesNotGrowIsRefused() throws SQLException {
        long administrator = administrator();
        String credentialId = passkey(administrator, 5);

        for (long counter : List.of(5L, 4L, 0L)) {
            assertFalse(signIn(credentialId, counter), "counter " + counter);
            IdentityAuditFact refusal = audit.facts().get(audit.facts().size() - 1);
            assertEquals("SUPER_ADMIN_LOGIN_FAILED null " + administrator + " false passkey signature-counter "
                + MASKED_ADDRESS, summary(refusal));
        }
        assertEquals("5", passkeyOf(administrator, "signature_count"));
        assertEquals("never", lastLogin(administrator));

        assertTrue(signIn(credentialId, 6));
        assertFalse(signIn(credentialId, 6));
    }

    @Test
    void aSynchronizedPasskeyNeverCountsAndSignsInEachTime() throws SQLException {
        long administrator = administrator();
        String credentialId = passkey(administrator, 0);

        assertTrue(signIn(credentialId, 0));
        assertTrue(signIn(credentialId, 0));

        assertTrue(signIn(credentialId, 1), "it begins to count");
        assertFalse(signIn(credentialId, 0), "and has to go on");
    }

    @Test
    void oneSignatureThatArrivesTwiceAtTheSameTimeSignsInOnce() throws Exception {
        long administrator = administrator();
        String credentialId = passkey(administrator, 5);
        Callable<Boolean> login = () -> signIn(credentialId, 6);

        assertEquals(List.of(true, false), DATABASE.together(administrator, List.of(login, login)));
    }

    @Test
    void onlyAnActiveIdentityWithAnActiveGrantSignsIn() throws SQLException {
        long administrator = administrator();
        String credentialId = passkey(administrator, 0);

        for (String status : List.of("PENDING_SETUP", "LOCKED", "DISABLED")) {
            DATABASE.execute("UPDATE sys_identity SET status = '" + status + "' WHERE id = " + administrator);
            assertFalse(signIn(credentialId, 0), status);
            assertEquals("identity-not-active", audit.facts().get(audit.facts().size() - 1).errorCode());
        }
        DATABASE.execute("UPDATE sys_identity SET status = 'ACTIVE' WHERE id = " + administrator);
        DATABASE.execute("UPDATE sys_platform_admin SET status = 'REVOKED' WHERE identity_id = " + administrator);
        assertFalse(signIn(credentialId, 0));
        assertEquals("grant-not-active", audit.facts().get(audit.facts().size() - 1).errorCode());
        assertEquals("never", lastLogin(administrator));

        DATABASE.execute("UPDATE sys_platform_admin SET status = 'ACTIVE' WHERE identity_id = " + administrator);
        assertTrue(signIn(credentialId, 0));
    }

    @Test
    void whoIsDisabledWhileALoginIsUnderWayIsNotSignedIn() throws Exception {
        long administrator = administrator();
        String credentialId = passkey(administrator, 0);

        assertFalse(DATABASE.whileItChanges(administrator, "status = 'DISABLED'", () -> signIn(credentialId, 0)));
    }

    @Test
    void aPasskeyThatIsGoneSignsNobodyIn() {
        assertFalse(signIn("never-registered", 0));

        assertEquals("SUPER_ADMIN_LOGIN_FAILED null null false passkey passkey-unknown " + MASKED_ADDRESS,
            summary(audit.facts().get(0)));
    }

    /** The login page refuses by itself what is no good signature; the platform audit says whose passkey was named. */
    @Test
    void whatTheLoginPageRefusesIsInTheAudit(CapturedOutput output) throws SQLException {
        long administrator = administrator();
        String credentialId = passkey(administrator, 5);

        owner.recordPlatformLoginRefusal(credentialId, PlatformLoginRefusal.SIGNATURE_INVALID, ADDRESS);
        owner.recordPlatformLoginRefusal(credentialId, PlatformLoginRefusal.CHALLENGE_SPENT, ADDRESS);
        owner.recordPlatformLoginRefusal("never-registered", PlatformLoginRefusal.PASSKEY_UNKNOWN, ADDRESS);
        owner.recordPlatformLoginRefusal(null, PlatformLoginRefusal.CHALLENGE_SPENT, null);

        assertEquals(List.of(
            "SUPER_ADMIN_LOGIN_FAILED null " + administrator + " false passkey signature-invalid " + MASKED_ADDRESS,
            "SUPER_ADMIN_LOGIN_FAILED null " + administrator + " false passkey challenge-spent " + MASKED_ADDRESS,
            "SUPER_ADMIN_LOGIN_FAILED null null false passkey passkey-unknown " + MASKED_ADDRESS,
            "SUPER_ADMIN_LOGIN_FAILED null null false passkey challenge-spent null"),
            audit.facts().stream().skip(1).map(PlatformCredentialsTest::summary).toList());
        assertEquals("5", passkeyOf(administrator, "signature_count"), "and it changes nothing");
        assertEquals("never", lastLogin(administrator));
        assertTrue(output.getAll().contains("platform login refused: identity=" + administrator + " passkey="
            + passkeyOf(administrator, "id") + " reason=signature-invalid source=" + ADDRESS), "the log says it too");
    }

    @Test
    void theAuditSaysWhoSignedOutAndWhichSessionWasStolen() throws SQLException {
        long administrator = administrator();

        owner.recordPlatformSessionEnd(administrator, PlatformSessionEnd.SIGNED_OUT, ADDRESS);
        owner.recordPlatformSessionEnd(administrator, PlatformSessionEnd.REFRESH_TOKEN_REPLAYED, null);

        assertEquals(List.of(
            "SUPER_ADMIN_LOGOUT " + administrator + " " + administrator + " true signed-out null " + MASKED_ADDRESS,
            "SUPER_ADMIN_LOGOUT null " + administrator + " true refresh-token-replayed null null"),
            audit.facts().stream().map(PlatformCredentialsTest::summary).toList());
    }

    @Test
    void anOwnerWithoutPasskeysSignsNobodyIn() {
        IdentityAccountCapabilityImpl without =
            new IdentityAccountCapabilityImpl(identities, administrators, Optional.empty(), unitOfWork);

        assertEquals(Optional.empty(), without.findPlatformPasskey("credential"));
        assertFalse(without.completePlatformPasskeyLogin(new PlatformPasskeyUse("credential", 0, false, ADDRESS, null)));
        assertThrows(UnsupportedOperationException.class, () -> without.recordPlatformLoginRefusal("credential",
            PlatformLoginRefusal.PASSKEY_UNKNOWN, ADDRESS), "what nobody records must not look recorded");
        assertThrows(UnsupportedOperationException.class, () -> without.recordPlatformSessionEnd(7L,
            PlatformSessionEnd.SIGNED_OUT, ADDRESS));
    }

    @Test
    void theDatabaseTheAuditAndTheLogHoldNoRecoveryCode(CapturedOutput output) throws SQLException {
        long administrator = administrator();

        codes(administrator, CODES);
        assertTrue(use(administrator, CODES.get(0)));
        assertFalse(use(administrator, CODES.get(0)));
        assertFalse(assertThrows(IllegalArgumentException.class, () -> codes(administrator, CODES.subList(0, 9)))
            .getMessage().contains("FGHJK"));

        List<String> hashes =
            CODES.stream().map(code -> SecretHashing.sha256Base64Url(code.replace("-", ""))).sorted().toList();
        assertEquals(hashes, List.of(DATABASE.query("SELECT string_agg(code_hash, ' ' ORDER BY code_hash COLLATE \"C\")"
                + " FROM sys_platform_recovery_code WHERE identity_id = " + administrator).split(" ")));
        assertEquals("RECOVERY_CODES_GENERATED " + administrator + " " + administrator
            + " true initial-setup null " + MASKED_ADDRESS, summary(audit.facts().get(0)));
        assertFalse(audit.facts().toString().contains("FGHJK"));
        assertFalse(output.getAll().contains("FGHJK"));
    }

    @Test
    void aRecoveryCodeWorksOnce() throws SQLException {
        long administrator = administrator();
        long other = administrator();
        codes(administrator, CODES);

        assertFalse(use(other, CODES.get(3)), "it is not theirs");
        assertTrue(use(administrator, CODES.get(3)));
        assertFalse(use(administrator, CODES.get(3)));
        assertTrue(use(administrator, " abcde fghjk-mnpqr stvwx yzoo4 "), "it is found however it was typed");
        assertTrue(use(administrator, "ABCDE\u3000FGHJK\u2013MNPQR\u00a0STVWX-YZ005"), "with other spaces and dashes");
        assertTrue(use(administrator, "\ufeffＡＢＣＤＥーＦＧＨＪＫ－MNPQR\u2212STVWX\u200b-ＹＺ００６"),
            "as a Japanese keyboard types it, or with characters that nobody sees");
        assertFalse(use(administrator, "ABCDE-FGHJK-MNPQR-STVWX-YZ999"));
        for (String nothing : new String[] {null, "", "ABCDE", CODES.get(7) + "0", "ABCDE-FGHJK-MNPQR-STVWX-YZ0U7"}) {
            assertFalse(use(administrator, nothing), nothing);
        }

        List<String> accepted = audit.facts().stream().filter(IdentityAuditFact::success).map(
            PlatformCredentialsTest::summary).skip(1).toList();
        assertEquals(Collections.nCopies(4, "RECOVERY_CODE_USED null " + administrator + " true recovery-code null "
            + MASKED_ADDRESS), accepted, "a code signs nobody in, so there is no actor");
        assertEquals(1 + 4 + 8, audit.facts().size(), "whatever the answer, it is audited");
    }

    @Test
    void aRecoveryCodeThatIsBroughtTwiceAtTheSameTimeWorksOnce() throws Exception {
        long administrator = administrator();
        codes(administrator, CODES);
        Callable<Boolean> use = () -> use(administrator, CODES.get(0));

        List<Boolean> used = DATABASE.together(administrator, List.of(use, use));

        assertEquals(1, Collections.frequency(used, true), used.toString());
    }

    /** Anybody can send codes, and the administrator's own login waits for the same row. */
    @Test
    void aWrongRecoveryCodeDoesNotWaitForTheAdministratorsRow() throws Exception {
        long administrator = administrator();
        codes(administrator, CODES);

        try (Connection held = DATABASE.connect(); Statement statement = held.createStatement()) {
            held.setAutoCommit(false);
            statement.execute("SELECT id FROM sys_identity WHERE id = " + administrator + " FOR UPDATE");
            assertFalse(CompletableFuture.supplyAsync(() -> use(administrator, OTHER_CODES.get(0)))
                .get(IdentityPostgres.LIMIT_SECONDS / 4, TimeUnit.SECONDS));
        }
    }

    @Test
    void newRecoveryCodesTakeThePlaceOfTheOldOnes() throws SQLException {
        long administrator = administrator();
        codes(administrator, CODES);
        assertTrue(use(administrator, CODES.get(0)));

        codes(administrator, OTHER_CODES);

        assertFalse(use(administrator, CODES.get(1)));
        assertTrue(use(administrator, OTHER_CODES.get(0)));
        assertEquals("10", DATABASE.query("SELECT count(*) FROM sys_platform_recovery_code WHERE identity_id = "
            + administrator));
    }

    @Test
    void recoveryCodesThatAreTooFewTooShortOrTheSameAreNotTaken() throws SQLException {
        long administrator = administrator();
        codes(administrator, CODES);
        List<List<String>> refused = List.of(CODES.subList(0, 9), Collections.nCopies(10, CODES.get(0)),
            IntStream.range(0, 10).mapToObj(n -> "ABCDE-FGHJK-MNP0" + n).toList());

        for (List<String> codes : refused) {
            assertThrows(IllegalArgumentException.class, () -> codes(administrator, codes), codes.toString());
        }

        assertTrue(use(administrator, CODES.get(9)), "the ones before still work");
    }

    @Test
    void onlyAPlatformAdministratorHasPlatformCredentials() throws SQLException {
        assertHasNoCredentials(identity());
    }

    /** RECOVERY-001: whoever may not sign in may not prepare for a time when they may again, either. */
    @Test
    void anAdministratorWhoseGrantOrIdentityEndedGetsNoNewCredentials() throws SQLException {
        long administrator = administrator();
        codes(administrator, CODES);

        for (String status : List.of("LOCKED", "DISABLED")) {
            DATABASE.execute("UPDATE sys_identity SET status = '" + status + "' WHERE id = " + administrator);
            assertHasNoCredentials(administrator);
        }
        DATABASE.execute("UPDATE sys_identity SET status = 'PENDING_SETUP' WHERE id = " + administrator);
        passkey(administrator, 0);
        DATABASE.execute("UPDATE sys_platform_admin SET status = 'REVOKED' WHERE identity_id = " + administrator);
        assertHasNoCredentials(administrator);

        DATABASE.execute("UPDATE sys_platform_admin SET status = 'ACTIVE' WHERE identity_id = " + administrator);
        assertTrue(use(administrator, CODES.get(0)), "it was not used up");
    }

    private void assertHasNoCredentials(long identity) {
        assertThrows(IllegalStateException.class, () -> unitOfWork.required(() -> credentials.userHandle(identity)));
        assertThrows(IllegalStateException.class, () -> unitOfWork.required(() -> credentials.register(identity,
            newPasskey("credential-of-" + identity, 0), "initial-setup", ADDRESS)));
        assertThrows(IllegalStateException.class, () -> codes(identity, OTHER_CODES));
        assertFalse(use(identity, CODES.get(0)), "the same answer as to a wrong code");
    }

    @Test
    void aPasskeyThatIsMalformedIsNotTaken() {
        assertNotTaken(newPasskey("not base64url!", 0));
        assertNotTaken(newPasskey("A".repeat(1365), 0));
        assertNotTaken(newPasskey("credential", -1));
        assertNotTaken(new NewPlatformPasskey("credential", "not base64url!", List.of(), 0, true, true, "Laptop"));
        for (List<String> transports : List.of(List.of("a,b"), Collections.nCopies(8, "usb"))) {
            assertNotTaken(new NewPlatformPasskey("credential", "attestation", transports, 0, true, true, "Laptop"));
        }
        for (String label : List.of(" ", "A".repeat(65), "Lap\ntop")) {
            assertNotTaken(new NewPlatformPasskey("credential", "attestation", List.of(), 0, true, true, label));
        }
    }

    private void assertNotTaken(NewPlatformPasskey passkey) {
        assertThrows(IllegalArgumentException.class, () -> credentials.register(1, passkey, "initial-setup", ADDRESS));
    }

    /** The action, the actor, the target, the outcome, the reason, the error and the address of an audit fact. */
    private static String summary(IdentityAuditFact fact) {
        return fact.action() + " " + fact.actorIdentityId() + " " + fact.targetId() + " " + fact.success() + " "
            + fact.reasonCode() + " " + fact.errorCode() + " " + fact.sourceIp();
    }

    private PlatformCredentials withIds(IdGenerator ids) {
        return new PlatformCredentials(identities, administrators, passkeys, recoveryCodes, ids, audit.publisher());
    }

    /** The owner on a host whose next id is this one. */
    private PlatformCredentials withIds(long next) {
        IdGenerator ids = mock(IdGenerator.class);
        when(ids.nextId()).thenReturn(next, next + 1_000, next + 2_000, next + 3_000, next + 4_000, next + 5_000,
            next + 6_000, next + 7_000, next + 8_000, next + 9_000);
        return withIds(ids);
    }

    private boolean signIn(String credentialId, long signatureCount) {
        return signIn(credentialId, signatureCount, null);
    }

    private boolean signIn(String credentialId, long signatureCount, Long signedInAs) {
        return owner.completePlatformPasskeyLogin(
            new PlatformPasskeyUse(credentialId, signatureCount, true, ADDRESS, signedInAs));
    }

    private boolean use(long administrator, String code) {
        return unitOfWork.required(() -> credentials.useRecoveryCode("admin-" + administrator + "@example.invalid",
            code, ADDRESS)).filter(owner -> owner == administrator).isPresent();
    }

    private void codes(long administrator, List<String> codes) {
        unitOfWork.required(() -> {
            credentials.replaceRecoveryCodes(administrator, codes, "initial-setup", ADDRESS);
            return null;
        });
    }

    /** Registers a passkey of the administrator with this signature counter and returns its credential id. */
    private String passkey(long administrator, long signatureCount) {
        String credentialId = "credential-" + administrator;
        assertTrue(unitOfWork.required(() -> {
            credentials.userHandle(administrator);
            return credentials.register(administrator, newPasskey(credentialId, signatureCount), "initial-setup",
                ADDRESS);
        }));
        return credentialId;
    }

    private static NewPlatformPasskey newPasskey(String credentialId, long signatureCount) {
        return new NewPlatformPasskey(credentialId, "attestation-object", List.of("internal", "hybrid"),
            signatureCount, true, false, "Laptop");
    }

    private static String passkeyOf(long administrator, String column) throws SQLException {
        return DATABASE.query("SELECT " + column + " FROM sys_platform_passkey WHERE identity_id = " + administrator);
    }

    private static String lastLogin(long identity) throws SQLException {
        return DATABASE.query("SELECT COALESCE(CAST(last_login_at AS TEXT), 'never') FROM sys_identity WHERE id = "
            + identity);
    }

    private static long administrator() throws SQLException {
        long id = identity();
        DATABASE.execute("INSERT INTO sys_platform_admin (id, identity_id, role, status) VALUES (" + id + ", " + id
            + ", 'PLATFORM_SUPER_ADMIN', 'ACTIVE')");
        return id;
    }

    private static long identity() throws SQLException {
        long id = IDS.incrementAndGet();
        DATABASE.execute("INSERT INTO sys_identity (id, username, email, status) VALUES (" + id + ", 'admin', 'admin-"
            + id + "@example.invalid', 'ACTIVE')");
        return id;
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    @EnableJpaRepositories(basePackageClasses = IdentityRepository.class)
    @EntityScan(basePackages = "io.brix.platform.identity.entity")
    static class JpaConfig {
    }
}
