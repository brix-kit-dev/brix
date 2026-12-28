/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 */
package io.brix.platform.identity.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;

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

import io.brix.platform.identity.internal.CompletePlatformSetupCommand;
import io.brix.platform.identity.internal.SetupLinkRefusedException;
import io.brix.platform.identity.repository.BootstrapStateRepository;
import io.brix.platform.identity.repository.IdentityRepository;
import io.brix.platform.identity.repository.PlatformAdminRepository;
import io.brix.platform.identity.repository.SetupTokenRepository;
import io.brix.platform.identity.security.SecretHashing;
import io.runtime.sdk.capability.PasswordCapability;
import io.runtime.sdk.capability.SecretEncryptionCapability;
import io.runtime.sdk.capability.TotpCapability;
import io.runtime.sdk.capability.UnitOfWork;

/**
 * Requests with one setup link that arrive together, from two tabs, two people or sent again: one of them finishes the
 * setup, and what comes after it changes nothing. Nobody could sign in with what a late one would leave behind, and the
 * link is used up by then (super-admin BRX-SA-SETUP-003, root BRX-RS-DATA-030; standard-link plan, convergence list,
 * point 45c-4, D289).
 */
@EnabledIfEnvironmentVariable(named = "BRIX_P0_POSTGRES_URL", matches = "jdbc:postgresql:.+")
@DataJpaTest(properties = "spring.jpa.hibernate.ddl-auto=none")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ContextConfiguration(classes = PlatformSetupRequestsTogetherTest.JpaConfig.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DirtiesContext
class PlatformSetupRequestsTogetherTest {

    private static final IdentityPostgres DATABASE = new IdentityPostgres();
    private static final String LINK = "setup-token";
    private static final String USED = "setup token is invalid";

    @Autowired
    private IdentityRepository identities;

    @Autowired
    private PlatformAdminRepository administrators;

    @Autowired
    private SetupTokenRepository setupTokens;

    @Autowired
    private BootstrapStateRepository bootstrap;

    @Autowired
    private PlatformTransactionManager transactions;

    private final RecordedAuditFacts audit = new RecordedAuditFacts();
    private PlatformIdentityAdministrationService owner;
    private UnitOfWork calls;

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

    /** The first administrator has opened the link and scanned the secret. */
    @BeforeEach
    void aSetupUnderWay() throws SQLException {
        DATABASE.execute("DELETE FROM sys_identity");
        DATABASE.execute("UPDATE sys_bootstrap_state SET completed_at = NULL, completed_by_identity_id = NULL");
        DATABASE.execute("INSERT INTO sys_identity (id, username, email, status, mfa_secret_encrypted)"
            + " VALUES (1, 'Admin', 'admin@example.invalid', 'PENDING_SETUP', 'encrypted SECRET')");
        DATABASE.execute("INSERT INTO sys_platform_admin (id, identity_id, role) VALUES (2, 1, 'PLATFORM_SUPER_ADMIN')");
        DATABASE.execute("INSERT INTO sys_setup_token (id, identity_id, purpose, token_hash, expires_at)"
            + " VALUES (3, 1, 'INITIAL_SETUP', '" + SecretHashing.sha256Base64Url(LINK) + "', now() + INTERVAL '1 hour')");

        PasswordCapability password = mock(PasswordCapability.class);
        when(password.hash(any())).thenAnswer(call -> "hash of " + call.getArgument(0));
        TotpCapability totp = mock(TotpCapability.class);
        when(totp.generateSecret()).thenReturn("ANOTHER");
        when(totp.matchTimeStep("SECRET", "123456")).thenReturn(OptionalLong.of(42));
        SecretEncryptionCapability encryption = mock(SecretEncryptionCapability.class);
        when(encryption.encryptSecret(any())).thenAnswer(call -> "encrypted " + call.getArgument(0));
        when(encryption.decryptSecret("encrypted SECRET")).thenReturn("SECRET");
        owner = new PlatformIdentityAdministrationService(setupTokens, identities, administrators,
            Optional.of(password), Optional.of(totp), Optional.of(encryption),
            new BootstrapCompletionListener(bootstrap, identities, administrators, audit.publisher()), audit.publisher());
        calls = new TransactionTemplateUnitOfWork(transactions, IdentityPostgres.LIMIT_SECONDS);
    }

    @Test
    void whoeverStartsTheSetupAgainWhileItIsFinishedDoesNotUndoIt() throws Exception {
        List<String> answers = DATABASE.together(1, List.of(finish("first"), start()));

        assertEquals("ACTIVE, hash of first, encrypted SECRET, version 2, step 42, used, closed", setup());
        assertEquals(List.of("finished", USED), answers);
    }

    @Test
    void ofTwoThatFinishTheSetupTogetherOneDoes() throws Exception {
        List<String> answers = DATABASE.together(1, List.of(finish("first"), finish("second")));

        assertEquals("ACTIVE, hash of first, encrypted SECRET, version 2, step 42, used, closed", setup());
        assertEquals(List.of("finished", USED), answers);
        assertEquals(1, audit.actions().stream().filter("IDENTITY_ACTIVATED"::equals).count());
    }

    /** An operator's change must not be undone by a request that read the row before it. */
    @Test
    void whoIsDisabledOrRevokedWhileTheSetupIsFinishedStaysSo() throws Exception {
        assertThrows(ExecutionException.class,
            () -> DATABASE.whileItsGrantChanges(1, "status = 'REVOKED'", finish("first")));
        assertEquals("REVOKED", DATABASE.query("SELECT status FROM sys_platform_admin"));
        DATABASE.execute("UPDATE sys_platform_admin SET status = 'ACTIVE'");

        for (Callable<String> request : List.of(finish("first"), start())) {
            assertEquals("identity is not pending setup",
                DATABASE.whileItChanges(1, "status = 'DISABLED'", request));
            assertEquals("DISABLED, no password, encrypted SECRET, version 1, step none, open, open", setup());
            DATABASE.execute("UPDATE sys_identity SET status = 'PENDING_SETUP'");
        }
        assertEquals("finished", finish("first").call());
    }

    private Callable<String> start() {
        return () -> answer(() -> owner.initTotp(LINK), "started");
    }

    private Callable<String> finish(String password) {
        return () -> answer(() -> owner.completeSetup(new CompletePlatformSetupCommand(
            LINK, SecretHashing.sha256Base64Url(LINK + ":1"), password, "123456")), "finished");
    }

    /** One call of an endpoint: the runtime opens the owner's unit of work around it. */
    private String answer(Runnable call, String done) {
        try {
            return calls.required(() -> {
                call.run();
                return done;
            });
        } catch (SetupLinkRefusedException refused) {
            return refused.getMessage();
        }
    }

    private static String setup() throws SQLException {
        return DATABASE.query("SELECT i.status || ', ' || coalesce(i.password_hash, 'no password') || ', '"
            + " || i.mfa_secret_encrypted || ', version ' || i.token_version || ', step '"
            + " || coalesce(i.mfa_last_used_step::text, 'none')"
            + " || CASE WHEN t.used_at IS NULL THEN ', open' ELSE ', used' END"
            + " || CASE WHEN b.completed_at IS NULL THEN ', open' ELSE ', closed' END"
            + " FROM sys_identity i, sys_setup_token t, sys_bootstrap_state b");
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    @EnableJpaRepositories(basePackageClasses = IdentityRepository.class)
    @EntityScan(basePackages = "io.brix.platform.identity.entity")
    static class JpaConfig {
    }
}
