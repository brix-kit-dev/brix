/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 */
package io.brix.platform.identity.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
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

import io.brix.platform.identity.core.SnowflakeIdGenerator;
import io.brix.platform.identity.repository.IdentityRepository;
import io.brix.platform.identity.repository.PlatformAdminRepository;
import io.brix.platform.identity.repository.SetupTokenRepository;
import io.brix.platform.identity.security.PasswordPolicy;
import io.brix.platform.identity.security.SecretHashing;
import io.runtime.sdk.capability.FirstOwnerInviteeIdentitySetupCapability;
import io.runtime.sdk.capability.IdentityAccountCapability.CredentialSetupOutcome;
import io.runtime.sdk.capability.NotificationRequest;
import io.runtime.sdk.capability.SecretEncryptionCapability;
import io.runtime.sdk.capability.TotpCapability;
import io.runtime.sdk.capability.UnitOfWork;

/**
 * What staff's credentials are after two requests that meet: a code of the second factor works once (RFC 6238 §5.2),
 * and a setup neither misses nor undoes what else happens to the account. The setup takes the identity's row before the
 * link's, as the platform administrators' setup does.
 */
@EnabledIfEnvironmentVariable(named = "BRIX_P0_POSTGRES_URL", matches = "jdbc:postgresql:.+")
@DataJpaTest(properties = {"spring.jpa.hibernate.ddl-auto=none", "spring.datasource.hikari.maximum-pool-size=10"})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ContextConfiguration(classes = StaffCredentialsTogetherTest.JpaConfig.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DirtiesContext
class StaffCredentialsTogetherTest {

    private static final IdentityPostgres DATABASE = new IdentityPostgres();
    /** The right code of the time step 42. */
    private static final String CODE = "000042";
    private static final String LINK = "link";

    @Autowired
    private IdentityRepository identities;

    @Autowired
    private PlatformAdminRepository administrators;

    @Autowired
    private SetupTokenRepository links;

    @Autowired
    private PlatformTransactionManager transactions;

    private final RecordedAuditFacts audit = new RecordedAuditFacts();
    private final List<NotificationRequest> mails = new CopyOnWriteArrayList<>();
    private IdentityAccountCapabilityImpl owner;
    private IdentityFirstOwnerInviteeSetupCapabilityImpl invitees;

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
        TotpCapability totp = mock(TotpCapability.class);
        when(totp.matchTimeStep("SECRET", CODE)).thenReturn(OptionalLong.of(42));
        when(totp.generateSecret()).thenReturn("SECRET");
        when(totp.buildOtpauthUri("staff@example.invalid", "SECRET")).thenReturn("otpauth://totp/Brix:staff");
        SecretEncryptionCapability encryption = mock(SecretEncryptionCapability.class);
        when(encryption.decryptSecret("encrypted")).thenReturn("SECRET");
        when(encryption.encryptSecret("SECRET")).thenReturn("encrypted");
        UnitOfWork unitOfWork = new TransactionTemplateUnitOfWork(transactions, IdentityPostgres.LIMIT_SECONDS);
        owner = new IdentityAccountCapabilityImpl(identities, administrators, Optional.of(audit.publisher()), unitOfWork,
            Optional.of(totp), Optional.of(encryption),
            new IdentityAccountCapabilityImpl.CredentialSetup(links, new PasswordPolicy(), audit), null, null, null);
        invitees = new IdentityFirstOwnerInviteeSetupCapabilityImpl(
            AnotherAdministratorTest.asTheHostGivesThem(identities), administrators, links,
            Optional.of(mails::add), new SnowflakeIdGenerator(1), "https://id.example.test/auth/setup", unitOfWork);
    }

    @Test
    void aCodeSentTwiceAtTheSameTimeIsAcceptedOnce() throws Exception {
        DATABASE.execute("INSERT INTO sys_identity (id, username, email, password_hash, status, mfa_enabled,"
            + " mfa_secret_encrypted, mfa_last_used_step) VALUES (7, 'staff', 'staff@example.invalid', 'hash', 'ACTIVE',"
            + " TRUE, 'encrypted', 41)");
        Callable<Boolean> login = () -> owner.verifyTotp(7L, CODE);

        assertEquals(List.of(true, false), DATABASE.together(7, List.of(login, login)));

        assertEquals("42", DATABASE.query("SELECT CAST(mfa_last_used_step AS TEXT) FROM sys_identity WHERE id = 7"));
    }

    @Test
    void whoIsDisabledWhileTheySetUpStaysSo() throws Exception {
        invitee();

        assertEquals(Optional.empty(), DATABASE.whileItChanges(7, "status = 'DISABLED'",
            () -> owner.beginTotpEnrollment(LINK)));
        assertEquals("DISABLED, no password, link open", state());

        DATABASE.execute("UPDATE sys_identity SET status = 'PENDING_SETUP', mfa_secret_encrypted = 'encrypted'");
        assertEquals(CredentialSetupOutcome.INVALID_TOKEN, DATABASE.whileItChanges(7, "status = 'DISABLED'",
            () -> owner.completeCredentialSetup(LINK, "hash", CODE)));
        assertEquals("DISABLED, no password, link open", state());
    }

    /** The operators' guide disables the account first and ends its links after that: the two never wait for each other. */
    @Test
    void whoeverDisablesAnAccountAsTheGuideSaysEndsInNoDeadlock() throws Exception {
        String endLinks = "UPDATE sys_setup_token SET used_at = now() WHERE identity_id = 7 AND used_at IS NULL";
        invitee();
        assertEquals(Optional.empty(), DATABASE.whileItChanges(7, "status = 'DISABLED'",
            () -> owner.beginTotpEnrollment(LINK), endLinks));
        assertEquals("DISABLED, no password, link used", state());

        invitee();
        DATABASE.execute("UPDATE sys_identity SET mfa_secret_encrypted = 'encrypted'");
        assertEquals(CredentialSetupOutcome.INVALID_TOKEN, DATABASE.whileItChanges(7, "status = 'DISABLED'",
            () -> owner.completeCredentialSetup(LINK, "hash", CODE), endLinks));
        assertEquals("DISABLED, no password, link used", state());

        invitee();
        Callable<Object> another = () -> invitees.sendSetupIfRequired(5L, "staff@example.invalid", null, "en");
        ExecutionException refused = assertThrows(ExecutionException.class,
            () -> DATABASE.whileItChanges(7, "status = 'DISABLED'", another, endLinks));
        assertInstanceOf(FirstOwnerInviteeIdentitySetupCapability.IdentitySetupException.class, refused.getCause());
        assertEquals("DISABLED, no password, link used", state());
        assertEquals(0, mails.size());
    }

    /** Whoever administers the platform again since the link was sent is no staff. */
    @Test
    void whoGetsThePlatformBackWhileTheySetUpGetsNoStaffCredentials() throws Exception {
        invitee();
        DATABASE.execute("UPDATE sys_identity SET mfa_secret_encrypted = 'encrypted'");
        DATABASE.execute("INSERT INTO sys_platform_admin (id, identity_id, role, status)"
            + " VALUES (9, 7, 'PLATFORM_SUPER_ADMIN', 'REVOKED')");

        assertEquals(CredentialSetupOutcome.INVALID_TOKEN, DATABASE.whileItChanges(7, "updated_at = now()",
            () -> owner.completeCredentialSetup(LINK, "hash", CODE),
            "UPDATE sys_platform_admin SET status = 'ACTIVE' WHERE identity_id = 7"));

        assertEquals("PENDING_SETUP, no password, link open", state());
    }

    @Test
    void aSetupThatIsCompletedMeetsANewLink() throws Exception {
        invitee();
        DATABASE.execute("UPDATE sys_identity SET mfa_secret_encrypted = 'encrypted'");
        Callable<Object> complete = () -> owner.completeCredentialSetup(LINK, "hash", CODE);
        Callable<Object> another = () -> invitees.sendSetupIfRequired(5L, "Staff@example.invalid", null, "en");

        assertEquals(List.of(CredentialSetupOutcome.COMPLETED, false), DATABASE.together(7, List.of(complete, another)));
        assertEquals("ACTIVE, password, link used", state());
        assertEquals(0, mails.size(), "whoever has just set up needs no other link");

        invitee();
        DATABASE.execute("UPDATE sys_identity SET mfa_secret_encrypted = 'encrypted'");
        assertEquals(List.of(true, CredentialSetupOutcome.INVALID_TOKEN),
            DATABASE.together(7, List.of(another, complete)));
        assertEquals("PENDING_SETUP, no password, link used", state());
        assertEquals(1, mails.size());
    }

    /** A setup that goes on after the wait keeps what the other has written. */
    @Test
    void aSetupKeepsWhatElseHasChanged() throws Exception {
        invitee();
        assertEquals(Optional.of("otpauth://totp/Brix:staff"), DATABASE.whileItChanges(7, "username = 'renamed'",
            () -> owner.beginTotpEnrollment(LINK)));
        assertEquals("renamed 1", nameAndTokenVersion());

        assertEquals(CredentialSetupOutcome.COMPLETED, DATABASE.whileItChanges(7,
            "username = 'renamed again', token_version = token_version + 1",
            () -> owner.completeCredentialSetup(LINK, "hash", CODE)));
        assertEquals("ACTIVE, password, link used", state());
        assertEquals("renamed again 3", nameAndTokenVersion());
    }

    /** The account that had the address has another one now: the link goes to the address that was invited, for a new account. */
    @Test
    void aLinkGoesToTheAddressThatIsInvited() throws Exception {
        invitee();

        assertEquals(true, DATABASE.whileItChanges(7, "email = 'moved@example.invalid'",
            () -> invitees.sendSetupIfRequired(5L, "staff@example.invalid", null, "en")));

        assertEquals(List.of("staff@example.invalid"), mails.stream().map(NotificationRequest::recipientEmail).toList());
        assertEquals("PENDING_SETUP, no password, link open", state(), "whoever has moved keeps their own link");
        assertEquals("1", DATABASE.query("SELECT CAST(count(*) AS TEXT) FROM sys_identity i JOIN sys_setup_token t"
            + " ON t.identity_id = i.id WHERE i.email = 'staff@example.invalid' AND t.used_at IS NULL"));
    }

    /** Two tenants invite one new address: the second finds the account that the first has made, and its link counts. */
    @Test
    void whoIsInvitedTwiceAtOneMomentHasOneAccount() throws Exception {
        invitee();

        assertEquals(true, DATABASE.whileItChanges(7, "email = 'new@example.invalid'",
            () -> invitees.sendMemberSetupIfRequired(6L, "Clinic", "new@example.invalid")));

        assertEquals("PENDING_SETUP, no password, link used", state());
        assertEquals("7 1", DATABASE.query("SELECT min(i.id) || ' ' || count(*) FROM sys_identity i JOIN sys_setup_token t"
            + " ON t.identity_id = i.id WHERE i.email = 'new@example.invalid' AND t.used_at IS NULL"));
        assertEquals(1, mails.size());
    }

    private static String nameAndTokenVersion() throws SQLException {
        return DATABASE.query("SELECT username || ' ' || token_version FROM sys_identity WHERE id = 7");
    }

    private static void invitee() throws SQLException {
        DATABASE.execute("DELETE FROM sys_identity");
        DATABASE.execute("INSERT INTO sys_identity (id, username, email, status) VALUES (7, 'staff',"
            + " 'staff@example.invalid', 'PENDING_SETUP')");
        DATABASE.execute("INSERT INTO sys_setup_token (id, identity_id, purpose, token_hash, expires_at) VALUES (8, 7,"
            + " 'TENANT_FIRST_OWNER_SETUP', '" + SecretHashing.sha256Base64Url(LINK) + "', now() + INTERVAL '1 hour')");
    }

    private static String state() throws SQLException {
        return DATABASE.query("SELECT i.status || CASE WHEN i.password_hash IS NULL THEN ', no password' ELSE"
            + " ', password' END || CASE WHEN t.used_at IS NULL THEN ', link open' ELSE ', link used' END"
            + " FROM sys_identity i JOIN sys_setup_token t ON t.id = 8 AND t.identity_id = i.id");
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    @EnableJpaRepositories(basePackageClasses = IdentityRepository.class)
    @EntityScan(basePackages = "io.brix.platform.identity.entity")
    static class JpaConfig {
    }
}
