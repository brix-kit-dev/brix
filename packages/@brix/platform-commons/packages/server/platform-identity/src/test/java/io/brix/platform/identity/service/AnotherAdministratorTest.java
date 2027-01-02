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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.SQLException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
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
import org.springframework.dao.DataIntegrityViolationException;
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
import io.brix.platform.identity.entity.Identity;
import io.brix.platform.identity.event.IdentityAuditFact;
import io.brix.platform.identity.internal.CreatePlatformAdminCommand;
import io.brix.platform.identity.internal.PlatformAdminCreationView;
import io.brix.platform.identity.internal.PlatformAdminView;
import io.brix.platform.identity.internal.PlatformIdentityAdministrationException;
import io.brix.platform.identity.internal.PlatformPageRequest;
import io.brix.platform.identity.internal.ResetPlatformAdminCommand;
import io.brix.platform.identity.internal.RevokePlatformAdminCommand;
import io.brix.platform.identity.repository.BootstrapStateRepository;
import io.brix.platform.identity.repository.IdentityRepository;
import io.brix.platform.identity.repository.PlatformAdminRepository;
import io.brix.platform.identity.repository.PlatformPasskeyRepository;
import io.brix.platform.identity.repository.PlatformRecoveryCodeRepository;
import io.brix.platform.identity.repository.SetupTokenRepository;
import io.runtime.sdk.capability.IdentityAccountCapability.NewPlatformPasskey;
import io.runtime.sdk.capability.IdentityAccountCapability.OperatorSetupRequest;
import io.runtime.sdk.capability.IdentityAccountCapability.PlatformPasskeyUse;
import io.runtime.sdk.capability.IdentityAccountCapability.PlatformSetupCompletion;
import io.runtime.sdk.capability.IdentityAccountCapability.PlatformSetupOutcome;
import io.runtime.sdk.capability.IdentityAccountCapability.PlatformSetupRecord;
import io.runtime.sdk.capability.NotificationCapability;
import io.runtime.sdk.capability.NotificationRequest;
import io.runtime.sdk.capability.PersistenceCapabilityException;
import io.runtime.sdk.capability.UnitOfWork;

/**
 * Another platform administrator, added, reset and revoked by one who is there already (super-admin §8.2, §15.4,
 * {@code BRX-SA-SEC-006}, {@code BRX-SA-TENANT-002}, {@code BRX-SA-NOTIFY-001}; identity-auth
 * {@code BRX-IA-RECOVERY-001}; M1 slice 4, points 22 and 23): on PostgreSQL, because it is about what one transaction
 * changes and about requests that meet.
 */
@ExtendWith(OutputCaptureExtension.class)
@EnabledIfEnvironmentVariable(named = "BRIX_P0_POSTGRES_URL", matches = "jdbc:postgresql:.+")
@DataJpaTest(properties = {"spring.jpa.hibernate.ddl-auto=validate", "spring.datasource.hikari.maximum-pool-size=10"})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ContextConfiguration(classes = AnotherAdministratorTest.JpaConfig.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DirtiesContext
class AnotherAdministratorTest {

    private static final IdentityPostgres DATABASE = new IdentityPostgres();
    private static final String ADDRESS = "203.0.113.9";
    private static final String PAGE = "https://id.example.test/auth/platform/setup";
    private static final long ACTOR = 10;
    private static final long COLLEAGUE = 20;
    private static final long EMPLOYEE = 30;
    private static final long THIRD = 40;
    private static final long ACTORS_GRANT = 11;
    private static final long COLLEAGUES_GRANT = 21;
    private static final long THIRDS_GRANT = 41;
    private static final String COLLEAGUES_ADDRESS = "admin-20@example.invalid";
    private static final String NEW = "new@example.invalid";
    private static final String WHY = "lost the phone";
    private static final String HOW = "called them on their extension";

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
    private final SnowflakeIdGenerator ids = new SnowflakeIdGenerator(1);
    private volatile boolean mailServerDown;
    private UnitOfWork calls;
    private PlatformCredentials credentials;
    private PlatformIdentityAdministrationService administration;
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

    /** Two administrators who can sign in, and an employee of a tenant. */
    @BeforeEach
    void people() throws SQLException {
        DATABASE.execute("DELETE FROM sys_identity");
        administrator(ACTOR);
        administrator(COLLEAGUE);
        DATABASE.execute("INSERT INTO sys_identity (id, username, email, status, password_hash) VALUES (" + EMPLOYEE
            + ", 'Employee', 'Employee@example.invalid', 'ACTIVE', 'hash')");
        calls = new TransactionTemplateUnitOfWork(transactions, IdentityPostgres.LIMIT_SECONDS);
        credentials = new PlatformCredentials(identities, administrators, passkeys, recoveryCodes, ids,
            audit.publisher());
        PlatformSetupLinks mail = linksTo(PAGE);
        administration = administration(mail, Optional.of(this::mail));
        owner = new IdentityAccountCapabilityImpl(identities, administrators, Optional.of(audit.publisher()), calls,
            Optional.empty(), Optional.empty(), null, credentials, new PlatformSetup(links, identities, administrators,
                credentials, new BootstrapCompletionListener(bootstrap, identities, administrators, links,
                    audit.publisher()), mail, audit.publisher()),
            new PlatformAccount(credentials, links, audit.publisher()));
    }

    /** One who has set up an hour ago and can sign in. */
    private static void administrator(long id) throws SQLException {
        DATABASE.execute("INSERT INTO sys_identity (id, username, email, status) VALUES (" + id + ", 'Admin', 'admin-" + id
            + "@example.invalid', 'ACTIVE')");
        DATABASE.execute("INSERT INTO sys_platform_admin (id, identity_id, role, mfa_enabled) VALUES (" + (id + 1) + ", "
            + id + ", 'PLATFORM_SUPER_ADMIN', TRUE)");
        DATABASE.execute("INSERT INTO sys_platform_passkey (id, identity_id, credential_id, attestation_object,"
            + " transports, signature_count, backup_eligible, backed_up, label, created_at) VALUES (" + (id + 2) + ", "
            + id + ", 'passkey-" + id + "', 'attestation-object', 'internal', 0, TRUE, TRUE, 'Laptop',"
            + " now() - INTERVAL '1 hour')");
    }

    private PlatformSetupLinks linksTo(String page) {
        return new PlatformSetupLinks(links, ids, () -> this::mail, page, audit.publisher());
    }

    private PlatformIdentityAdministrationService administration(PlatformSetupLinks setupLinks,
            Optional<NotificationCapability> notifications) {
        return new PlatformIdentityAdministrationService(asTheHostGivesThem(identities), administrators, credentials,
            setupLinks, ids, notifications, audit.publisher());
    }

    /** A plugin gets a violated constraint as the platform's own failure, not as Spring's. */
    static IdentityRepository asTheHostGivesThem(IdentityRepository repository) {
        return (IdentityRepository) Proxy.newProxyInstance(IdentityRepository.class.getClassLoader(),
            new Class<?>[] {IdentityRepository.class}, (proxy, method, arguments) -> {
                try {
                    return method.invoke(repository, arguments);
                } catch (InvocationTargetException failed) {
                    if (failed.getCause() instanceof DataIntegrityViolationException violated) {
                        throw new PersistenceCapabilityException(
                            PersistenceCapabilityException.Code.UNIQUE_CONSTRAINT_VIOLATION, Map.of(), violated);
                    }
                    throw failed.getCause();
                }
            });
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
    void theNewOneHasALinkInTheMailAndNothingElse(CapturedOutput log) throws Exception {
        PlatformAdminCreationView added = calls.required(() -> administration.createAdministrator(
            new CreatePlatformAdminCommand(ACTOR, " Newcomer ", "New@Example.invalid", "looks after the hospital")));

        long newcomer = added.identityId();
        assertTrue(added.setupLinkSent());
        assertEquals("Newcomer new@example.invalid PENDING_SETUP, no password, no factor", DATABASE.query(
            "SELECT username || ' ' || email || ' ' || status || CASE WHEN password_hash IS NULL THEN ', no password'"
                + " ELSE '' END || CASE WHEN mfa_enabled THEN '' ELSE ', no factor' END FROM sys_identity WHERE id = "
                + newcomer));
        assertEquals("PLATFORM_SUPER_ADMIN ACTIVE false 10 looks after the hospital", DATABASE.query("SELECT role || ' '"
            + " || status || ' ' || mfa_enabled || ' ' || created_by || ' ' || notes FROM sys_platform_admin WHERE id = "
            + added.id() + " AND identity_id = " + newcomer));

        assertEquals(1, mails.size());
        assertEquals(NEW + " platform.admin.setup.initial 24", mails.get(0).recipientEmail() + " "
            + mails.get(0).templateKey() + " " + mails.get(0).variables().get("hours"));
        assertEquals(Set.of("setupUrl", "hours", "time"), mails.get(0).variables().keySet());
        assertEquals("INITIAL_SETUP true", DATABASE.query("SELECT purpose || ' ' || (expires_at BETWEEN now()"
            + " + INTERVAL '1439 minutes' AND now() + INTERVAL '24 hours') FROM sys_setup_token WHERE identity_id = "
            + newcomer));

        IdentityAuditFact issued = audit.facts().get(0);
        assertEquals("SETUP_TOKEN_ISSUED 10 IDENTITY " + newcomer + " initial-setup true", issued.action() + " "
            + issued.actorIdentityId() + " " + issued.targetType() + " " + issued.targetId() + " " + issued.reasonCode()
            + " " + issued.success());
        assertEquals(1, audit.facts().size());
        String token = token(NEW);
        assertFalse((added + audit.facts().toString() + everything()).contains(token),
            "the link is in the mail and nowhere else");
        assertTrue(log.getAll().contains("insert into sys_setup_token"), "the log is there to be read");
        assertFalse(log.getAll().contains(token) || log.getAll().toLowerCase(Locale.ROOT).contains(NEW), log.getAll());
    }

    @Test
    void theNewOneSetsUpAndSignsInBesideTheOthers() throws Exception {
        assertEquals("added", add(ACTOR, NEW).call());

        PlatformSetupRecord opened = owner.openPlatformSetup(token(NEW), null, ADDRESS).orElseThrow();
        assertEquals(NEW + " true false", opened.email() + " " + opened.firstSetup() + " " + opened.recoveryCodeNeeded());
        assertEquals("PENDING_SETUP ACTIVE", state(NEW));
        assertEquals(PlatformSetupOutcome.COMPLETED, complete(NEW));

        assertEquals("ACTIVE ACTIVE", state(NEW));
        assertTrue(signIn("passkey-of-new"));
        assertTrue(signIn("passkey-" + ACTOR), "and whoever added them still does");
        assertEquals("added", add(identity(NEW), "third@example.invalid").call(), "they add others themselves");
    }

    /**
     * The grant of whoever had set up with a password and an authenticator app says that they have a second factor, and so
     * does that of somebody whose passkeys an operator has deleted. Neither of them can sign in.
     */
    @Test
    void theListSaysWhoHasAPasskeyWhateverTheirGrantSays() throws Exception {
        assertEquals("added", add(ACTOR, NEW).call());
        DATABASE.execute("DELETE FROM sys_platform_passkey WHERE identity_id = " + COLLEAGUE);

        assertEquals(Map.of(ACTOR, true, COLLEAGUE, false, identity(NEW), false), havePasskeys("ACTIVE"));
        assertEquals(Map.of(), havePasskeys("REVOKED"), "a page with nobody on it");
    }

    @Test
    void whoHasNotSetUpForThePlatformDoesNotCountWhateverTheyHaveAsAnEmployee() throws Exception {
        assertEquals(2, administrators.countCompletedFormalSuperAdmins());
        DATABASE.execute("UPDATE sys_platform_admin SET mfa_enabled = FALSE WHERE id = " + COLLEAGUES_GRANT);
        DATABASE.execute("UPDATE sys_identity SET password_hash = 'hash', mfa_enabled = TRUE, mfa_secret_encrypted ="
            + " 'encrypted' WHERE id = " + COLLEAGUE);

        assertEquals(1, administrators.countCompletedFormalSuperAdmins());
    }

    /** Whoever can act, and somebody who has to set up again still reads their mail: they are told of a new one. */
    @Test
    void administratorsInForceAreThoseWhoseGrantAndAccountAreOpen() throws Exception {
        for (long id : List.of(THIRD, 50L, 60L, 5L)) {
            administrator(id);
        }
        assertEquals("done", revoke(ACTOR, THIRDS_GRANT).call());
        DATABASE.execute("UPDATE sys_identity SET status = 'DISABLED' WHERE id = 50");
        DATABASE.execute("UPDATE sys_identity SET status = 'LOCKED' WHERE id = 60");
        assertEquals("done", reset(ACTOR, COLLEAGUES_GRANT).call());
        assertEquals("added", add(ACTOR, NEW).call());

        List<String> inForce = List.of("admin-5@example.invalid", "admin-10@example.invalid", COLLEAGUES_ADDRESS);
        assertEquals(inForce, inForce());

        assertEquals(PlatformSetupOutcome.COMPLETED, complete(NEW));
        assertEquals(Stream.concat(inForce.stream(), Stream.of(NEW)).toList(), inForce());
    }

    /** The mail says so: whoever lets the link expire asks the operators for another. */
    @Test
    void anOperatorSendsAnotherLinkWhenTheFirstHasExpired() throws Exception {
        assertEquals("added", add(ACTOR, NEW).call());
        DATABASE.execute("UPDATE sys_setup_token SET expires_at = now()");
        assertEquals(PlatformSetupOutcome.INVALID_TOKEN, complete(NEW));

        assertTrue(owner.sendPlatformSetupLink(new OperatorSetupRequest(NEW, "alice", "the link expired", "by phone")));

        assertEquals(PlatformSetupOutcome.COMPLETED, complete(NEW));
        assertEquals("ACTIVE ACTIVE", state(NEW));
    }

    /** BRX-SA-TENANT-002: always a new account. An employee's stays the employee's, and nobody gets their grant back so. */
    @Test
    void whoeverHasAnAccountIsNotAdded() throws Exception {
        DATABASE.execute("UPDATE sys_platform_admin SET status = 'REVOKED', revoked_at = now() WHERE identity_id = "
            + COLLEAGUE);
        String before = everything();

        for (String address : List.of("employee@example.invalid", "EMPLOYEE@EXAMPLE.INVALID", "admin-20@example.invalid",
                "Admin-10@example.invalid")) {
            assertEquals("EMAIL_REGISTERED", add(ACTOR, address).call(), address);
        }

        assertEquals(before, everything());
        assertEquals("0 0", mails.size() + " " + audit.facts().size());
    }

    /** A token says for some minutes more what somebody may; the rows say whether they still administer the platform. */
    @Test
    void whoeverIsNoAdministratorAnyMoreAddsResetsAndRevokesNobody() throws Exception {
        assertEquals("added", add(COLLEAGUE, "third@example.invalid").call());
        long third = grant("third@example.invalid");
        assertEquals("ACTOR_NOT_ACTIVE", DATABASE.whileItChanges(ACTOR, "status = 'DISABLED'", add(ACTOR, NEW)),
            "an operator keeps them out at this very moment");
        DATABASE.execute("UPDATE sys_identity SET status = 'LOCKED' WHERE id = " + ACTOR);
        assertEquals("ACTOR_NOT_ACTIVE", add(ACTOR, NEW).call());
        DATABASE.execute("UPDATE sys_identity SET status = 'ACTIVE' WHERE id = " + ACTOR);
        DATABASE.execute("UPDATE sys_platform_admin SET status = 'REVOKED' WHERE identity_id = " + ACTOR);
        DATABASE.execute("DELETE FROM sys_platform_passkey WHERE identity_id = " + COLLEAGUE);

        String before = everything();
        for (long nobody : List.of(ACTOR, COLLEAGUE, EMPLOYEE, 99L)) {
            for (Callable<String> call : List.of(add(nobody, NEW), reset(nobody, third), revoke(nobody, third))) {
                assertEquals("ACTOR_NOT_ACTIVE", call.call(), String.valueOf(nobody));
            }
        }

        assertEquals(before, everything());
        assertEquals(1, mails.size());
    }

    @Test
    void ofTwoWhoAreAddedWithOneAddressAtTheSameTimeOneIs() throws Exception {
        assertEquals(List.of("added", "EMAIL_REGISTERED"),
            DATABASE.together(ACTOR, List.of(add(ACTOR, NEW), add(ACTOR, NEW.toUpperCase(Locale.ROOT)))));
        assertEquals("1 1", DATABASE.query("SELECT count(*) FROM sys_identity WHERE lower(email) = '" + NEW + "'") + " "
            + mails.size());

        // Nobody's lock is in the way here: the account that takes the address is not there yet when they look.
        String taken = "taken@example.invalid";
        assertEquals("EMAIL_REGISTERED",
            DATABASE.whileItChanges(EMPLOYEE, "email = '" + taken + "'", add(COLLEAGUE, taken)));
        assertEquals("30 1", DATABASE.query("SELECT string_agg(CAST(id AS TEXT), ',') FROM sys_identity WHERE email = '"
            + taken + "'") + " " + mails.size());
    }

    /** ERROR-017 and RECOVERY-001: no account without its link, and no link that the platform audit does not have. */
    @Test
    void withoutTheMailOrTheRecordNobodyIsAdded() throws Exception {
        String before = everything();

        mailServerDown = true;
        assertThrows(IllegalStateException.class, () -> add(ACTOR, NEW).call());
        mailServerDown = false;
        assertEquals(before, everything());
        audit.failing = true;
        assertThrows(IllegalStateException.class, () -> add(ACTOR, NEW).call());
        audit.failing = false;

        assertEquals(before, everything());
        assertEquals(0, mails.size());
        assertEquals("added", add(ACTOR, NEW).call(), "and nothing is in the way of the next try");
    }

    @Test
    void aHostThatSendsNoSetupLinksSaysSoAndAddsNobody() throws Exception {
        String before = everything();

        administration = administration(linksTo(PAGE), Optional.empty());
        assertEquals("NOTIFICATION_PROVIDER_MISSING", add(ACTOR, NEW).call());
        administration = administration(linksTo("https://id.example.test/auth/setup"), Optional.of(this::mail));
        assertEquals("SETUP_BASE_URL_NOT_CONFIGURED", add(ACTOR, NEW).call());

        assertEquals(before, everything());
    }

    /**
     * BRX-IA-RECOVERY-001, the second way: what they signed in and recovered with is over at once. What the same person
     * has as an employee stays (super-admin §8.2).
     */
    @Test
    void whoIsResetHasALinkAndNothingElseButStaysTheEmployeeThatTheyAre(CapturedOutput log) throws Exception {
        String code = theColleagueIsAnEmployeeTooAndHasAskedForALinkWithTheOtherOfTwoCodes();
        String linkBefore = token(COLLEAGUES_ADDRESS);
        String employee = employee(COLLEAGUE);
        int factsBefore = audit.facts().size();

        assertEquals("done", reset(ACTOR, COLLEAGUES_GRANT).call());

        assertEquals("ACTIVE false, 0 passkeys, 0 codes", DATABASE.query("SELECT status || ' ' || mfa_enabled || ', '"
            + " || (SELECT count(*) FROM sys_platform_passkey WHERE identity_id = 20) || ' passkeys, '"
            + " || (SELECT count(*) FROM sys_platform_recovery_code WHERE identity_id = 20) || ' codes'"
            + " FROM sys_platform_admin WHERE identity_id = 20"));
        assertEquals("ADMINISTRATOR_RESET true", DATABASE.query("SELECT string_agg(purpose || ' ' || (expires_at"
            + " BETWEEN now() + INTERVAL '719 minutes' AND now() + INTERVAL '12 hours'), ',') FROM sys_setup_token"
            + " WHERE identity_id = 20 AND used_at IS NULL"));
        NotificationRequest mail = mails.get(mails.size() - 1);
        assertEquals(COLLEAGUES_ADDRESS + " platform.admin.setup.administrator 12 Admin", mail.recipientEmail() + " "
            + mail.templateKey() + " " + mail.variables().get("hours") + " " + mail.variables().get("administrator"));
        assertEquals(Set.of("setupUrl", "hours", "time", "administrator"), mail.variables().keySet());

        List<IdentityAuditFact> facts = audit.facts().subList(factsBefore, audit.facts().size());
        assertEquals(List.of(
            "SUPER_ADMIN_PASSWORD_RESET 10 PLATFORM_ADMIN 21 null platform-operation " + WHY + ", " + HOW,
            "PASSKEY_REMOVED 10 PASSKEY 22 Laptop administrator-reset",
            "SETUP_TOKEN_ISSUED 10 IDENTITY 20 null administrator-reset"), facts.stream().map(this::told).toList());
        String token = token(COLLEAGUES_ADDRESS);
        assertFalse((facts + everything() + log.getAll()).contains(token), "the link is in the mail and nowhere else");
        assertFalse(log.getAll().contains(COLLEAGUES_ADDRESS), log.getAll());

        assertFalse(signIn("passkey-20"));
        assertFalse(owner.sendPlatformSetupLink(COLLEAGUES_ADDRESS, code, ADDRESS), "the other code");
        assertEquals(Optional.empty(), owner.openPlatformSetup(linkBefore, null, ADDRESS));
        assertEquals(employee, employee(COLLEAGUE));

        PlatformSetupRecord opened = owner.openPlatformSetup(token(COLLEAGUES_ADDRESS), null, ADDRESS).orElseThrow();
        assertEquals("false false", opened.firstSetup() + " " + opened.recoveryCodeNeeded());
        assertEquals(PlatformSetupOutcome.COMPLETED, complete(COLLEAGUES_ADDRESS));
        assertTrue(signIn("passkey-of-admin-20"));
        assertEquals(employee, employee(COLLEAGUE));
        assertTrue(signIn("passkey-10"), "and nothing of whoever asked for it has changed");
    }

    /** The mail did not arrive, or the link expired: another administrator has another one sent. */
    @Test
    void whoNeverFinishedTheFirstSetupGetsAnotherLink() throws Exception {
        assertEquals("added", add(ACTOR, NEW).call());
        String first = token(NEW);

        assertEquals("done", reset(COLLEAGUE, grant(NEW)).call());

        assertEquals("PENDING_SETUP ACTIVE", state(NEW));
        assertEquals(Optional.empty(), owner.openPlatformSetup(first, null, ADDRESS));
        assertEquals(PlatformSetupOutcome.COMPLETED, complete(NEW));
        assertEquals("ACTIVE ACTIVE", state(NEW));
    }

    /** The mail names whoever asked for it. Any text may be a name, and a mail takes no control characters. */
    @Test
    void whoeverHasANameThatNoMailTakesResetsOthersToo() throws Exception {
        DATABASE.execute("UPDATE sys_identity SET username = 'Ada' || chr(9) || 'L.' || chr(133) || 'K.' WHERE id = 10");
        assertEquals("done", reset(ACTOR, COLLEAGUES_GRANT).call());
        DATABASE.execute("UPDATE sys_identity SET username = chr(7) WHERE id = 10");
        assertEquals("done", reset(ACTOR, COLLEAGUES_GRANT).call());

        assertEquals(List.of("Ada L. K.", "-"),
            mails.stream().map(mail -> mail.variables().get("administrator")).toList());
    }

    /** ERROR-017 and RECOVERY-001: they lose nothing when the link cannot be sent or the audit does not have it. */
    @Test
    void withoutTheMailOrTheRecordNobodyIsReset() throws Exception {
        String before = everything();

        mailServerDown = true;
        assertThrows(IllegalStateException.class, () -> reset(ACTOR, COLLEAGUES_GRANT).call());
        mailServerDown = false;
        assertEquals(before, everything());
        for (String action : List.of("SUPER_ADMIN_PASSWORD_RESET", "PASSKEY_REMOVED", "SETUP_TOKEN_ISSUED")) {
            audit.failingAction = action;
            assertThrows(IllegalStateException.class, () -> reset(ACTOR, COLLEAGUES_GRANT).call());
            assertEquals(before, everything(), action);
        }
        audit.failingAction = null;
        administration = administration(linksTo(PAGE), Optional.empty());
        assertEquals("NOTIFICATION_PROVIDER_MISSING", reset(ACTOR, COLLEAGUES_GRANT).call());
        administration = administration(linksTo("https://id.example.test/auth/setup"), Optional.of(this::mail));
        assertEquals("SETUP_BASE_URL_NOT_CONFIGURED", reset(ACTOR, COLLEAGUES_GRANT).call());

        assertEquals(before, everything());
        assertEquals(0, mails.size());
        assertTrue(signIn("passkey-20"));
    }

    /** Super-admin §8.2 and acceptance 13. It takes neither the mail server nor a finished setup. */
    @Test
    void whoIsRevokedAdministersNothingAnyMoreAndStaysTheEmployeeThatTheyAre() throws Exception {
        String code = theColleagueIsAnEmployeeTooAndHasAskedForALinkWithTheOtherOfTwoCodes();
        String linkBefore = token(COLLEAGUES_ADDRESS);
        String employee = employee(COLLEAGUE);
        assertEquals("added", add(ACTOR, NEW).call());
        int factsBefore = audit.facts().size();
        int mailsBefore = mails.size();
        mailServerDown = true;

        assertEquals("done", revoke(ACTOR, COLLEAGUES_GRANT).call());
        assertEquals("done", revoke(ACTOR, grant(NEW)).call());

        assertEquals("REVOKED 10 " + WHY + " true", DATABASE.query("SELECT status || ' ' || revoked_by || ' '"
            + " || revoke_reason || ' ' || (revoked_at > now() - INTERVAL '1 minute') FROM sys_platform_admin"
            + " WHERE identity_id = 20"));
        assertEquals(List.of("SUPER_ADMIN_REVOKED 10 PLATFORM_ADMIN 21 null platform-operation " + WHY,
            "SUPER_ADMIN_REVOKED 10 PLATFORM_ADMIN " + grant(NEW) + " null platform-operation " + WHY),
            audit.facts().subList(factsBefore, audit.facts().size()).stream().map(this::told).toList());
        assertEquals(mailsBefore, mails.size(), "what tells them of it goes out after the commit");
        assertFalse(signIn("passkey-20"));
        assertFalse(owner.sendPlatformSetupLink(COLLEAGUES_ADDRESS, code, ADDRESS), "the other code");
        assertFalse(owner.sendPlatformSetupLink(new OperatorSetupRequest(COLLEAGUES_ADDRESS, "alice", WHY, HOW)));
        assertEquals(Optional.empty(), owner.openPlatformSetup(linkBefore, null, ADDRESS));
        assertEquals("0", DATABASE.query("SELECT count(*) FROM sys_setup_token WHERE used_at IS NULL"));
        assertEquals(employee, employee(COLLEAGUE));
        assertEquals("PENDING_SETUP REVOKED", state(NEW));
        assertEquals("ACTOR_NOT_ACTIVE", add(COLLEAGUE, "third@example.invalid").call());
    }

    @Test
    void withoutTheRecordNobodyIsRevoked() throws Exception {
        assertTrue(owner.sendPlatformSetupLink(new OperatorSetupRequest(COLLEAGUES_ADDRESS, "alice", WHY, HOW)));
        String before = everything();

        audit.failing = true;
        assertThrows(IllegalStateException.class, () -> revoke(ACTOR, COLLEAGUES_GRANT).call());
        audit.failing = false;

        assertEquals(before, everything());
        assertTrue(signIn("passkey-20"));
    }

    /** BRX-SA-SEC-006. */
    @Test
    void nobodyDoesItToThemselvesAndTheLastOneStays() throws Exception {
        String before = everything();
        assertEquals("OWN_ACCOUNT", reset(ACTOR, ACTORS_GRANT).call());
        assertEquals("OWN_ACCOUNT", revoke(ACTOR, ACTORS_GRANT).call());
        assertEquals(before, everything());
        assertEquals("done", revoke(COLLEAGUE, ACTORS_GRANT).call());
        String alone = everything();

        assertEquals("LAST_ADMINISTRATOR", revoke(COLLEAGUE, COLLEAGUES_GRANT).call());
        assertEquals("OWN_ACCOUNT", reset(COLLEAGUE, COLLEAGUES_GRANT).call());

        assertEquals(alone, everything());
        assertEquals(List.of("SUPER_ADMIN_REVOKED"), audit.actions());
        assertTrue(signIn("passkey-20"));
    }

    @Test
    void whoeverCannotSignInAnyMoreIsNotResetAndNobodyIsRevokedTwice() throws Exception {
        assertEquals("ADMINISTRATOR_NOT_FOUND ADMINISTRATOR_NOT_FOUND",
            reset(ACTOR, 99).call() + " " + revoke(ACTOR, 99).call());
        for (String status : List.of("DISABLED", "LOCKED")) {
            assertEquals("ADMINISTRATOR_NOT_ACTIVE", DATABASE.whileItChanges(COLLEAGUE, "status = '" + status + "'",
                reset(ACTOR, COLLEAGUES_GRANT)), status);
        }
        DATABASE.execute("UPDATE sys_identity SET status = 'ACTIVE' WHERE id = 20");
        assertEquals("ADMINISTRATOR_NOT_ACTIVE", DATABASE.whileItsGrantChanges(COLLEAGUE, "status = 'REVOKED'",
            reset(ACTOR, COLLEAGUES_GRANT)), "an operator ends the grant at this very moment");
        assertEquals("REVOKED true", DATABASE.query("SELECT status || ' ' || mfa_enabled FROM sys_platform_admin"
            + " WHERE identity_id = 20"));
        DATABASE.execute("UPDATE sys_platform_admin SET status = 'ACTIVE' WHERE identity_id = 20");
        DATABASE.execute("UPDATE sys_identity SET status = 'LOCKED' WHERE id = 20");
        assertEquals("done", revoke(ACTOR, COLLEAGUES_GRANT).call(), "an operator kept them out at once");
        String before = everything();

        assertEquals("ADMINISTRATOR_NOT_ACTIVE", revoke(ACTOR, COLLEAGUES_GRANT).call());
        assertEquals("ADMINISTRATOR_NOT_ACTIVE", reset(ACTOR, COLLEAGUES_GRANT).call());

        assertEquals(before, everything());
        assertEquals("1 0", audit.facts().size() + " " + mails.size());
    }

    /** Each has their own row and wants the other's: they take turns, and whoever comes second finds that they are out. */
    @Test
    void ofTwoWhoDoItToEachOtherAtTheSameTimeOneStays() throws Exception {
        assertEquals(List.of("done", "ACTOR_NOT_ACTIVE"),
            DATABASE.together(ACTOR, List.of(revoke(ACTOR, COLLEAGUES_GRANT), revoke(COLLEAGUE, ACTORS_GRANT))));
        assertTrue(signIn("passkey-10"));

        people();
        assertEquals(List.of("done", "ACTOR_NOT_ACTIVE"),
            DATABASE.together(ACTOR, List.of(reset(COLLEAGUE, ACTORS_GRANT), revoke(ACTOR, COLLEAGUES_GRANT))));
        assertTrue(signIn("passkey-20"));

        people();
        assertEquals(List.of("done", "ACTOR_NOT_ACTIVE"),
            DATABASE.together(ACTOR, List.of(reset(COLLEAGUE, ACTORS_GRANT), reset(ACTOR, COLLEAGUES_GRANT))));
        assertTrue(signIn("passkey-20"));
        assertEquals("ACTIVE ACTIVE", state("admin-10@example.invalid"), "is one still, and has a link to a new setup");
    }

    /** The first revokes the second, the second the third, the third the first. */
    @Test
    void ofThreeInARingOneStays() throws Exception {
        administrator(THIRD);

        assertEquals(List.of("done", "ACTOR_NOT_ACTIVE", "done"), DATABASE.together(COLLEAGUE, List.of(
            revoke(ACTOR, COLLEAGUES_GRANT), revoke(COLLEAGUE, THIRDS_GRANT), revoke(THIRD, ACTORS_GRANT))));

        assertEquals("40", DATABASE.query("SELECT string_agg(CAST(identity_id AS TEXT), ',') FROM sys_platform_admin"
            + " WHERE status = 'ACTIVE'"));
        assertTrue(signIn("passkey-40"));
    }

    @Test
    void ofTwoLinksThatTwoOthersAskForAtTheSameTimeTheLastOneWorks() throws Exception {
        administrator(THIRD);

        assertEquals(List.of("done", "done"),
            DATABASE.together(COLLEAGUE, List.of(reset(ACTOR, COLLEAGUES_GRANT), reset(THIRD, COLLEAGUES_GRANT))));

        assertEquals(2, mails.size());
        String first = mails.get(0).variables().get("setupUrl");
        assertEquals(Optional.empty(),
            owner.openPlatformSetup(first.substring(first.indexOf('=') + 1), null, ADDRESS));
        assertEquals(PlatformSetupOutcome.COMPLETED, complete(COLLEAGUES_ADDRESS));
    }

    @Test
    void whatTheyWereDoingWhenItHappenedIsOver() throws Exception {
        assertEquals(List.of("done", "false"), DATABASE.together(COLLEAGUE,
            List.of(revoke(ACTOR, COLLEAGUES_GRANT), () -> String.valueOf(signIn("passkey-20")))));

        people();
        assertEquals(List.of("done", "false"), DATABASE.together(COLLEAGUE,
            List.of(reset(ACTOR, COLLEAGUES_GRANT), () -> String.valueOf(signIn("passkey-20")))));

        people();
        String code = theColleagueIsAnEmployeeTooAndHasAskedForALinkWithTheOtherOfTwoCodes();
        assertEquals(List.of("done", "false"), DATABASE.together(COLLEAGUE, List.of(reset(ACTOR, COLLEAGUES_GRANT),
            () -> String.valueOf(owner.sendPlatformSetupLink(COLLEAGUES_ADDRESS, code, ADDRESS)))));

        people();
        assertEquals(List.of("done", "ACTOR_NOT_ACTIVE"),
            DATABASE.together(COLLEAGUE, List.of(revoke(ACTOR, COLLEAGUES_GRANT), add(COLLEAGUE, NEW))));
        assertEquals("0", DATABASE.query("SELECT count(*) FROM sys_identity WHERE email = '" + NEW + "'"));

        people();
        assertEquals(List.of("done", "NOT_VERIFIED"), DATABASE.together(COLLEAGUE,
            List.of(reset(ACTOR, COLLEAGUES_GRANT), () -> owner.addPlatformPasskey("passkey-20", new NewPlatformPasskey(
                "a-stranger's", "attestation-object", List.of("usb"), 0, false, false, "Key"), ADDRESS).name())),
            "somebody has their account page open");

        people();
        assertTrue(owner.sendPlatformSetupLink(new OperatorSetupRequest(COLLEAGUES_ADDRESS, "alice", WHY, HOW)));
        owner.openPlatformSetup(token(COLLEAGUES_ADDRESS), null, ADDRESS);
        assertEquals(List.of("done", "INVALID_TOKEN"), DATABASE.together(COLLEAGUE,
            List.of(reset(ACTOR, COLLEAGUES_GRANT), setUp(token(COLLEAGUES_ADDRESS)))));

        people();
        assertTrue(owner.sendPlatformSetupLink(new OperatorSetupRequest(COLLEAGUES_ADDRESS, "alice", WHY, HOW)));
        owner.openPlatformSetup(token(COLLEAGUES_ADDRESS), null, ADDRESS);
        assertEquals(List.of("COMPLETED", "done"), DATABASE.together(COLLEAGUE,
            List.of(setUp(token(COLLEAGUES_ADDRESS)), reset(ACTOR, COLLEAGUES_GRANT))));
        assertEquals("0", DATABASE.query("SELECT count(*) FROM sys_platform_passkey WHERE identity_id = 20"));
    }

    /** What the console asks before it uses a session. The time of a login has no fractions of a second. */
    @Test
    void aLoginStandsUntilItIsResetReplacedOrRevoked() throws Exception {
        Instant login = Instant.now().minusSeconds(5).truncatedTo(ChronoUnit.SECONDS);
        assertTrue(owner.platformLoginStands(COLLEAGUE, login));
        assertFalse(owner.platformLoginStands(COLLEAGUE, login.minusSeconds(3600)), "none of their passkeys is so old");
        assertFalse(owner.platformLoginStands(EMPLOYEE, login));

        assertEquals("done", reset(ACTOR, COLLEAGUES_GRANT).call());
        assertFalse(owner.platformLoginStands(COLLEAGUE, login));
        assertEquals(PlatformSetupOutcome.COMPLETED, complete(COLLEAGUES_ADDRESS));
        assertFalse(owner.platformLoginStands(COLLEAGUE, login), "not again, either");
        assertTrue(owner.platformLoginStands(COLLEAGUE, Instant.now().truncatedTo(ChronoUnit.SECONDS)),
            "but the login with the new passkey, also in the second in which it was made");
        assertTrue(owner.platformLoginStands(ACTOR, login));

        for (String status : List.of("DISABLED", "LOCKED")) {
            DATABASE.execute("UPDATE sys_identity SET status = '" + status + "' WHERE id = 10");
            assertFalse(owner.platformLoginStands(ACTOR, login), status);
        }
        DATABASE.execute("UPDATE sys_identity SET status = 'ACTIVE' WHERE id = 10");
        assertEquals("done", revoke(COLLEAGUE, ACTORS_GRANT).call());
        assertFalse(owner.platformLoginStands(ACTOR, login));
    }

    private Callable<String> add(long actor, String email) {
        return () -> {
            try {
                calls.required(() -> administration.createAdministrator(
                    new CreatePlatformAdminCommand(actor, "Newcomer", email, null)));
                return "added";
            } catch (PlatformIdentityAdministrationException refused) {
                return refused.code().name();
            }
        };
    }

    /** Opens the last link that this person was sent, as the page does, and completes the setup. */
    private PlatformSetupOutcome complete(String email) {
        owner.openPlatformSetup(token(email), null, ADDRESS);
        return owner.completePlatformSetup(new PlatformSetupCompletion(token(email), null, List.of(
            new NewPlatformPasskey("passkey-of-" + email.split("@")[0], "attestation-object", List.of("internal"), 0, true,
                true, "Laptop")), owner.newPlatformRecoveryCodes(), ADDRESS));
    }

    private boolean signIn(String passkey) {
        return owner.completePlatformPasskeyLogin(new PlatformPasskeyUse(passkey, 0, true, ADDRESS, null));
    }

    /** They have a password and a second factor for the staff console, and two recovery codes; one is used for a link. */
    private String theColleagueIsAnEmployeeTooAndHasAskedForALinkWithTheOtherOfTwoCodes() throws SQLException {
        DATABASE.execute("UPDATE sys_identity SET password_hash = 'hash', mfa_enabled = TRUE, mfa_secret_encrypted ="
            + " 'secret', mfa_bound_at = now(), token_version = 7 WHERE id = 20");
        List<String> codes = owner.newPlatformRecoveryCodes();
        calls.required(() -> credentials.replaceRecoveryCodes(COLLEAGUE, codes, "platform-account", ADDRESS));
        assertTrue(owner.sendPlatformSetupLink(COLLEAGUES_ADDRESS, codes.get(0), ADDRESS));
        return codes.get(1);
    }

    /** Everything of the identity itself, without its last login, which signing in changes. */
    private static String employee(long identity) throws SQLException {
        return DATABASE.query("SELECT CAST(to_jsonb(i) - 'last_login_at' - 'last_login_ip' - 'updated_at' AS TEXT)"
            + " FROM sys_identity i WHERE id = " + identity);
    }

    private String told(IdentityAuditFact fact) {
        String request = fact.administratorRequest() == null ? "" : " " + fact.administratorRequest().reason()
            + (fact.administratorRequest().confirmation() == null ? ""
                : ", " + fact.administratorRequest().confirmation());
        assertTrue(fact.success());
        return fact.action() + " " + fact.actorIdentityId() + " " + fact.targetType() + " " + fact.targetId() + " "
            + fact.targetName() + " " + fact.reasonCode() + request;
    }

    private Callable<String> reset(long actor, long administrator) {
        return done(() -> administration.resetAdministrator(
            new ResetPlatformAdminCommand(actor, administrator, WHY, HOW)));
    }

    private Callable<String> revoke(long actor, long administrator) {
        return done(() -> administration.revokeAdministrator(
            new RevokePlatformAdminCommand(actor, administrator, WHY)));
    }

    private Callable<String> done(Runnable change) {
        return () -> {
            try {
                return calls.required(() -> {
                    change.run();
                    return "done";
                });
            } catch (PlatformIdentityAdministrationException refused) {
                return refused.code().name();
            }
        };
    }

    private Callable<String> setUp(String token) {
        PlatformSetupCompletion setup = new PlatformSetupCompletion(token, null, List.of(new NewPlatformPasskey(
            "another-passkey", "attestation-object", List.of("internal"), 0, true, true, "Phone")),
            owner.newPlatformRecoveryCodes(), ADDRESS);
        return () -> owner.completePlatformSetup(setup).name();
    }

    private List<String> inForce() {
        return calls.required(() -> administrators.findSuperAdminsInForce().stream().map(Identity::getEmail).toList());
    }

    private Map<Long, Boolean> havePasskeys(String status) {
        return calls.required(() -> administration.listPlatformAdmins(
                new PlatformPageRequest(0, 20, "createdAt", true, status, null)))
            .content().stream().collect(Collectors.toMap(PlatformAdminView::identityId, PlatformAdminView::mfaEnabled));
    }

    private static long grant(String email) throws SQLException {
        return Long.parseLong(DATABASE.query("SELECT a.id FROM sys_platform_admin a JOIN sys_identity i"
            + " ON i.id = a.identity_id WHERE i.email = '" + email + "'"));
    }

    /** The token of the last mail to this person, which is in the link's fragment and nowhere else. */
    private String token(String email) {
        String url = mails.stream().filter(mail -> email.equals(mail.recipientEmail()))
            .reduce((earlier, later) -> later).orElseThrow().variables().get("setupUrl");
        assertTrue(url.matches(Pattern.quote(PAGE) + "#token=[A-Za-z0-9_-]{43}"), url);
        return url.substring(url.indexOf('=') + 1);
    }

    private static long identity(String email) throws SQLException {
        return Long.parseLong(DATABASE.query("SELECT id FROM sys_identity WHERE email = '" + email + "'"));
    }

    /** The status of the identity and that of the platform grant. */
    private static String state(String email) throws SQLException {
        return DATABASE.query("SELECT i.status || ' ' || a.status FROM sys_identity i JOIN sys_platform_admin a"
            + " ON a.identity_id = i.id WHERE i.email = '" + email + "'");
    }

    /** Every row that adding, resetting or revoking an administrator may write. */
    private static String everything() throws SQLException {
        StringBuilder rows = new StringBuilder();
        for (String table : List.of("sys_identity", "sys_platform_admin", "sys_platform_passkey",
                "sys_platform_recovery_code", "sys_setup_token")) {
            rows.append(DATABASE.query("SELECT coalesce(string_agg(CAST(to_jsonb(r) AS TEXT), ',' ORDER BY id), '')"
                + " FROM " + table + " r")).append('\n');
        }
        return rows.toString();
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    @EnableJpaRepositories(basePackageClasses = IdentityRepository.class)
    @EntityScan(basePackages = "io.brix.platform.identity.entity")
    static class JpaConfig {
    }
}
