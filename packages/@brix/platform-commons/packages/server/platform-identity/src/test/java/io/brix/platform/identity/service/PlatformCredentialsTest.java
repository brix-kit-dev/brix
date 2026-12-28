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

import java.sql.SQLException;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.IntStream;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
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
import io.brix.platform.identity.security.SecretHashing;
import io.brix.platform.identity.service.PlatformCredentials.NewPasskey;
import io.runtime.sdk.capability.IdentityAccountCapability.PlatformPasskeyRecord;
import io.runtime.sdk.capability.IdentityAccountCapability.PlatformPasskeyUse;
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
class PlatformCredentialsTest {

    private static final IdentityPostgres DATABASE = new IdentityPostgres();
    private static final AtomicLong IDS = new AtomicLong();
    private static final String ADDRESS = "203.0.113.9";
    private static final String MASKED_ADDRESS = "203.0.113.0/24";
    /** Ten codes as the hosted page shows them. */
    private static final List<String> CODES =
        IntStream.range(0, 10).mapToObj(n -> "ABCDE-FGHJK-MNPQR-STVWX-YZ00" + n).toList();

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
        credentials = new PlatformCredentials(identities, administrators, passkeys, recoveryCodes,
            new SnowflakeIdGenerator(1), audit.publisher());
        owner = new IdentityAccountCapabilityImpl(identities, administrators, Optional.of(audit.publisher()),
            unitOfWork, Optional.empty(), Optional.empty(), null, credentials);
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

    @Test
    void aPasskeyIsRegisteredOnceWhoeverBringsItAgain() throws SQLException {
        long one = administrator();
        long other = administrator();
        String credentialId = passkey(one, 5);
        unitOfWork.required(() -> credentials.userHandle(other));

        for (long administrator : List.of(one, other)) {
            assertFalse(unitOfWork.required(() -> credentials.register(administrator, newPasskey(credentialId, 9),
                "initial-setup")));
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
        assertEquals("SUPER_ADMIN_LOGIN_SUCCESS " + administrator + " " + administrator + " true passkey null "
            + MASKED_ADDRESS, summary(login));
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

    @Test
    void anOwnerWithoutPasskeysSignsNobodyIn() {
        IdentityAccountCapabilityImpl without =
            new IdentityAccountCapabilityImpl(identities, administrators, Optional.empty(), unitOfWork);

        assertEquals(Optional.empty(), without.findPlatformPasskey("credential"));
        assertFalse(without.completePlatformPasskeyLogin(new PlatformPasskeyUse("credential", 0, false, ADDRESS)));
    }

    @Test
    void theDatabaseAndTheAuditHoldOnlyHashesOfTheRecoveryCodes() throws SQLException {
        long administrator = administrator();

        codes(administrator, CODES);

        List<String> hashes =
            CODES.stream().map(code -> SecretHashing.sha256Base64Url(code.replace("-", ""))).sorted().toList();
        assertEquals(hashes, List.of(DATABASE.query("SELECT string_agg(code_hash, ' ' ORDER BY code_hash COLLATE \"C\")"
                + " FROM sys_platform_recovery_code WHERE identity_id = " + administrator).split(" ")));
        assertEquals("RECOVERY_CODES_GENERATED " + administrator + " " + administrator
            + " true initial-setup null null", summary(audit.facts().get(0)));
        assertFalse(audit.facts().toString().contains("FGHJK"));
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
        assertFalse(use(administrator, "ABCDE-FGHJK-MNPQR-STVWX-YZ999"));
        for (String nothing : new String[] {null, "", "ABCDE", CODES.get(6) + "0", "ABCDE-FGHJK-MNPQR-STVWX-YZ0U6"}) {
            assertFalse(use(administrator, nothing), nothing);
        }

        assertEquals(List.of("RECOVERY_CODES_GENERATED", "RECOVERY_CODE_USED", "RECOVERY_CODE_USED",
            "RECOVERY_CODE_USED"), audit.actions());
        assertEquals("RECOVERY_CODE_USED null " + administrator + " true recovery-code null " + MASKED_ADDRESS,
            summary(audit.facts().get(1)), "a code signs nobody in, so there is no actor");
    }

    @Test
    void aRecoveryCodeThatIsBroughtTwiceAtTheSameTimeWorksOnce() throws Exception {
        long administrator = administrator();
        codes(administrator, CODES);
        Callable<Boolean> use = () -> use(administrator, CODES.get(0));

        List<Boolean> used = DATABASE.together(administrator, List.of(use, use));

        assertEquals(1, Collections.frequency(used, true), used.toString());
    }

    @Test
    void newRecoveryCodesTakeThePlaceOfTheOldOnes() throws SQLException {
        long administrator = administrator();
        List<String> next = IntStream.range(0, 10).mapToObj(n -> "ZZZZZ-ZZZZZ-ZZZZZ-ZZZZZ-ZZ00" + n).toList();
        codes(administrator, CODES);
        assertTrue(use(administrator, CODES.get(0)));

        codes(administrator, next);

        assertFalse(use(administrator, CODES.get(1)));
        assertTrue(use(administrator, next.get(0)));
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
        long identity = identity();

        assertThrows(IllegalArgumentException.class, () -> unitOfWork.required(() -> credentials.userHandle(identity)));
        assertThrows(IllegalArgumentException.class, () -> passkey(identity, 0));
        assertThrows(IllegalArgumentException.class, () -> codes(identity, CODES));
        assertThrows(IllegalArgumentException.class, () -> use(identity, CODES.get(0)));
    }

    @Test
    void aPasskeyThatIsMalformedIsNotTaken() {
        assertThrows(IllegalArgumentException.class, () -> newPasskey("not base64url!", 0));
        assertThrows(IllegalArgumentException.class, () -> newPasskey("A".repeat(1365), 0));
        assertThrows(IllegalArgumentException.class, () -> newPasskey("credential", -1));
        for (List<String> transports : List.of(List.of("a,b"), Collections.nCopies(8, "usb"))) {
            assertThrows(IllegalArgumentException.class,
                () -> new NewPasskey("credential", "attestation", transports, 0, true, true, "Laptop"));
        }
        for (String label : List.of(" ", "A".repeat(65), "Lap\ntop")) {
            assertThrows(IllegalArgumentException.class,
                () -> new NewPasskey("credential", "attestation", List.of(), 0, true, true, label));
        }
    }

    /** The action, the actor, the target, the outcome, the reason, the error and the address of an audit fact. */
    private static String summary(IdentityAuditFact fact) {
        return fact.action() + " " + fact.actorIdentityId() + " " + fact.targetId() + " " + fact.success() + " "
            + fact.reasonCode() + " " + fact.errorCode() + " " + fact.sourceIp();
    }

    private boolean signIn(String credentialId, long signatureCount) {
        return owner.completePlatformPasskeyLogin(new PlatformPasskeyUse(credentialId, signatureCount, true, ADDRESS));
    }

    private boolean use(long administrator, String code) {
        return unitOfWork.required(() -> credentials.useRecoveryCode(administrator, code, ADDRESS));
    }

    private void codes(long administrator, List<String> codes) {
        unitOfWork.required(() -> {
            credentials.replaceRecoveryCodes(administrator, codes, "initial-setup");
            return null;
        });
    }

    /** Registers a passkey of the administrator with this signature counter and returns its credential id. */
    private String passkey(long administrator, long signatureCount) {
        String credentialId = "credential-" + administrator;
        assertTrue(unitOfWork.required(() -> {
            credentials.userHandle(administrator);
            return credentials.register(administrator, newPasskey(credentialId, signatureCount), "initial-setup");
        }));
        return credentialId;
    }

    private static NewPasskey newPasskey(String credentialId, long signatureCount) {
        return new NewPasskey(credentialId, "attestation-object", List.of("internal", "hybrid"), signatureCount, true,
            false, "Laptop");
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
