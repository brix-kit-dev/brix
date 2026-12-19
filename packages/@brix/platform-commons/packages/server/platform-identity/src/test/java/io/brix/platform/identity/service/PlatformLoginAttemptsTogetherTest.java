/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 */
package io.brix.platform.identity.service;

import static io.runtime.sdk.capability.IdentityAccountCapability.PlatformLoginDecision.FAILED;
import static io.runtime.sdk.capability.IdentityAccountCapability.PlatformLoginDecision.LOCKED;
import static io.runtime.sdk.capability.IdentityAccountCapability.PlatformLoginDecision.PASSED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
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

import io.brix.platform.identity.repository.IdentityRepository;
import io.brix.platform.identity.repository.PlatformAdminRepository;
import io.runtime.sdk.capability.IdentityAccountCapability.PlatformLoginDecision;
import io.runtime.sdk.capability.SecretEncryptionCapability;
import io.runtime.sdk.capability.TotpCapability;

/**
 * Attempts at the platform login that arrive together are decided one after the other, so together they get no more
 * tries than one by one, and what others change in the identity meanwhile stays (standard-link plan, convergence list,
 * point 45c-3, D288).
 *
 * <p>The meeting is arranged, not hoped for: the test holds the identity's row, starts the attempts, waits until
 * PostgreSQL shows them waiting for a lock and lets the row go.</p>
 */
@EnabledIfEnvironmentVariable(named = "BRIX_P0_POSTGRES_URL", matches = "jdbc:postgresql:.+")
@DataJpaTest(properties = {"spring.jpa.hibernate.ddl-auto=none", "spring.datasource.hikari.maximum-pool-size=10"})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ContextConfiguration(classes = PlatformLoginAttemptsTogetherTest.JpaConfig.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DirtiesContext
class PlatformLoginAttemptsTogetherTest {

    private static final IdentityPostgres DATABASE = new IdentityPostgres();
    private static final AtomicLong IDS = new AtomicLong();
    /** Right codes of the time steps 42 and 43; a new identity has used 41. */
    private static final String CODE_42 = "000042";
    private static final String CODE_43 = "000043";
    private static final String WRONG_CODE = "999999";
    private static final String NEW_PASSWORD =
        "password_hash = 'new-hash', token_version = token_version + 1, mfa_last_used_step = 42";

    @Autowired
    private IdentityRepository identities;

    @Autowired
    private PlatformAdminRepository administrators;

    @Autowired
    private PlatformTransactionManager transactions;

    private final ExecutorService callers = Executors.newFixedThreadPool(8);
    private final RecordedAuditFacts audit = new RecordedAuditFacts();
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
        TotpCapability totp = mock(TotpCapability.class);
        when(totp.matchTimeStep("SECRET", CODE_42)).thenReturn(OptionalLong.of(42));
        when(totp.matchTimeStep("SECRET", CODE_43)).thenReturn(OptionalLong.of(43));
        SecretEncryptionCapability encryption = mock(SecretEncryptionCapability.class);
        when(encryption.decryptSecret("encrypted")).thenReturn("SECRET");
        owner = new IdentityAccountCapabilityImpl(identities, administrators, Optional.of(audit.publisher()),
            new TransactionTemplateUnitOfWork(transactions, IdentityPostgres.LIMIT_SECONDS),
            Optional.of(totp), Optional.of(encryption));
    }

    @AfterEach
    void callersEnd() throws InterruptedException {
        callers.shutdown();
        assertTrue(callers.awaitTermination(2 * IdentityPostgres.LIMIT_SECONDS, TimeUnit.SECONDS), "an attempt never ended");
    }

    @Test
    void ofEightWrongAttemptsAtBothStepsThatArriveTogetherFiveAreTried() throws Exception {
        long identity = identity(0);
        List<Callable<PlatformLoginDecision>> attempts = new ArrayList<>(Collections.nCopies(4, password(identity, false)));
        attempts.addAll(Collections.nCopies(4, code(identity, WRONG_CODE)));

        List<PlatformLoginDecision> decisions = together(identity, attempts);

        // Which of them come first is PostgreSQL's choice.
        assertEquals(5, Collections.frequency(decisions, FAILED), decisions.toString());
        assertEquals(3, Collections.frequency(decisions, LOCKED), decisions.toString());
        assertEquals("5 locked", failures(identity));
        assertEquals(List.of("IDENTITY_LOCKED"), audit.actions());
    }

    @Test
    void theRightPasswordOrCodeBehindTheFailureThatLocksTheLoginIsRefusedLikeAWrongOne() throws Exception {
        long one = identity(4);
        assertEquals(List.of(FAILED, LOCKED), together(one, List.of(password(one, false), password(one, true))));
        assertEquals("5 locked", failures(one));

        long other = identity(4);
        assertEquals(List.of(FAILED, LOCKED), together(other, List.of(password(other, false), code(other, CODE_42))));
        assertEquals("5 locked", failures(other));
        assertEquals("old-hash 1 41", changed(other), "the code is not used up");
    }

    @Test
    void theRightPasswordBeforeThatFailureIsLetThroughAndDoesNotPutItOff() throws Exception {
        long identity = identity(4);

        assertEquals(List.of(PASSED, FAILED), together(identity, List.of(password(identity, true), password(identity, false))));
        assertEquals("5 locked", failures(identity));
    }

    /** What fails after the right code belongs to the new count; completing the login must not forget it. */
    @Test
    void aFailureBehindTheRightCodeIsTheFirstOfTheNewCount() throws Exception {
        long identity = identity(4);

        assertEquals(List.of(PASSED, FAILED), together(identity, List.of(code(identity, CODE_42), password(identity, false))));
        assertEquals("1 open", failures(identity));
    }

    @Test
    void aPasswordChangedWhileAnAttemptFailsStaysChanged() throws Exception {
        long identity = identity(1);

        assertEquals(FAILED, whileItChanges(identity, NEW_PASSWORD, password(identity, false)));

        assertEquals("2 open", failures(identity));
        assertEquals("new-hash 2 42", changed(identity));
    }

    @Test
    void aPasswordChangedWhileALoginCompletesStaysChanged() throws Exception {
        long identity = identity(1);

        assertEquals(PASSED, whileItChanges(identity, NEW_PASSWORD, code(identity, CODE_43)));

        assertEquals("0 open", failures(identity));
        assertEquals("new-hash 2 43", changed(identity));
    }

    /** A code is checked before the row is locked, so it must still be one of the second factor that is there then. */
    @Test
    void aCodeOfASecondFactorThatGoesMeanwhileIsWrong() throws Exception {
        for (String change : List.of("mfa_secret_encrypted = 'another'", "mfa_enabled = FALSE", "status = 'DISABLED'")) {
            long identity = identity(0);

            assertEquals(FAILED, whileItChanges(identity, change, code(identity, CODE_42)), change);

            assertEquals("1 open", failures(identity), change);
            assertEquals("old-hash 1 41", changed(identity), change);
        }
    }

    /** RFC 6238 §5.2: a code works once, also when it is sent twice at the same time, be it to the hosted login. */
    @Test
    void aCodeSentTwiceAtTheSameTimeIsAcceptedOnce() throws Exception {
        for (int pair = 0; pair < 4; pair++) {
            long identity = identity(0);
            Callable<Boolean> console = () -> code(identity, CODE_42).call() == PASSED;
            Callable<Boolean> hosted = () -> owner.verifyTotp(identity, CODE_42);

            List<Boolean> accepted = together(identity,
                List.of(pair < 2 ? console : hosted, pair % 2 == 0 ? console : hosted));

            assertEquals(1, Collections.frequency(accepted, true), "pair " + pair + ": " + accepted);
            assertEquals("old-hash 1 42", changed(identity));
        }
    }

    private Callable<PlatformLoginDecision> password(long identity, boolean right) {
        return () -> owner.decidePlatformLogin(identity, right, 5, 15, "203.0.113.9");
    }

    private Callable<PlatformLoginDecision> code(long identity, String code) {
        return () -> owner.completePlatformLogin(identity, code, 5, 15, "203.0.113.9");
    }

    /** What these calls answer, in the order in which they arrived; all wait for the identity's row before one goes on. */
    private <T> List<T> together(long identity, List<Callable<T>> calls) throws Exception {
        List<Future<T>> answers = new ArrayList<>();
        try (Connection held = DATABASE.connect(); Statement statement = held.createStatement()) {
            held.setAutoCommit(false);
            statement.execute("SELECT id FROM sys_identity WHERE id = " + identity + " FOR UPDATE");
            for (Callable<T> call : calls) {
                answers.add(callers.submit(call));
                DATABASE.awaitSessionsWaitingForALock(answers.size());
            }
            held.rollback();
        }
        List<T> given = new ArrayList<>();
        for (Future<T> answer : answers) {
            given.add(answer.get(2 * IdentityPostgres.LIMIT_SECONDS, TimeUnit.SECONDS));
        }
        return given;
    }

    /** What the call answers when somebody else's change of the same identity is under way, which commits before it. */
    private <T> T whileItChanges(long identity, String change, Callable<T> call) throws Exception {
        Future<T> answer;
        try (Connection other = DATABASE.connect(); Statement statement = other.createStatement()) {
            other.setAutoCommit(false);
            statement.execute("UPDATE sys_identity SET " + change + " WHERE id = " + identity);
            answer = callers.submit(call);
            DATABASE.awaitSessionsWaitingForALock(1);
            other.commit();
        }
        return answer.get(2 * IdentityPostgres.LIMIT_SECONDS, TimeUnit.SECONDS);
    }

    /** An active identity with a second factor and so many failed platform logins. */
    private static long identity(int failures) throws SQLException {
        long id = IDS.incrementAndGet();
        DATABASE.execute("INSERT INTO sys_identity (id, username, email, password_hash, status, failed_login_count,"
            + " mfa_enabled, mfa_secret_encrypted, mfa_last_used_step) VALUES (" + id + ", 'admin', 'admin-" + id
            + "@example.invalid', 'old-hash', 'ACTIVE', " + failures + ", TRUE, 'encrypted', 41)");
        return id;
    }

    private static String failures(long identity) throws SQLException {
        return DATABASE.query("SELECT failed_login_count || CASE WHEN locked_until > now() THEN ' locked' ELSE ' open' END"
            + " FROM sys_identity WHERE id = " + identity);
    }

    private static String changed(long identity) throws SQLException {
        return DATABASE.query("SELECT password_hash || ' ' || token_version || ' ' || mfa_last_used_step"
            + " FROM sys_identity WHERE id = " + identity);
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    @EnableJpaRepositories(basePackageClasses = IdentityRepository.class)
    @EntityScan(basePackages = "io.brix.platform.identity.entity")
    static class JpaConfig {
    }
}
