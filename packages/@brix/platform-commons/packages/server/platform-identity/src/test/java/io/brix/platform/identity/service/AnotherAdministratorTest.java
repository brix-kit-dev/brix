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
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Pattern;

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
import io.brix.platform.identity.event.IdentityAuditFact;
import io.brix.platform.identity.internal.CreatePlatformAdminCommand;
import io.brix.platform.identity.internal.PlatformAdminCreationView;
import io.brix.platform.identity.internal.PlatformIdentityAdministrationException;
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
 * Another platform administrator, added by one who is there already (super-admin §15.4, {@code BRX-SA-TENANT-002},
 * {@code BRX-SA-NOTIFY-001}; identity-auth M1 slice 4, point 22): on PostgreSQL, because it is about what one
 * transaction changes and about requests that meet.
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
    private static final String NEW = "new@example.invalid";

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
        for (long id : List.of(ACTOR, COLLEAGUE)) {
            DATABASE.execute("INSERT INTO sys_identity (id, username, email, status) VALUES (" + id + ", 'Admin', 'admin-"
                + id + "@example.invalid', 'ACTIVE')");
            DATABASE.execute("INSERT INTO sys_platform_admin (id, identity_id, role, mfa_enabled) VALUES (" + (id + 1)
                + ", " + id + ", 'PLATFORM_SUPER_ADMIN', TRUE)");
            DATABASE.execute("INSERT INTO sys_platform_passkey (id, identity_id, credential_id, attestation_object,"
                + " transports, signature_count, backup_eligible, backed_up, label, created_at) VALUES (" + (id + 2) + ", "
                + id + ", 'passkey-" + id + "', 'attestation-object', 'internal', 0, TRUE, TRUE, 'Laptop', now())");
        }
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
                    audit.publisher()), mail, audit.publisher()), null);
    }

    private PlatformSetupLinks linksTo(String page) {
        return new PlatformSetupLinks(links, ids, () -> this::mail, page, audit.publisher());
    }

    private PlatformIdentityAdministrationService administration(PlatformSetupLinks setupLinks,
            Optional<NotificationCapability> notifications) {
        return new PlatformIdentityAdministrationService(asTheHostGivesThem(identities), administrators, credentials,
            setupLinks, ids, notifications);
    }

    /** A plugin gets a violated constraint as the platform's own failure, not as Spring's. */
    private static IdentityRepository asTheHostGivesThem(IdentityRepository repository) {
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
    void whoeverIsNoAdministratorAnyMoreAddsNobody() throws Exception {
        assertEquals("ACTOR_NOT_ACTIVE", DATABASE.whileItChanges(ACTOR, "status = 'DISABLED'", add(ACTOR, NEW)),
            "an operator keeps them out at this very moment");
        DATABASE.execute("UPDATE sys_identity SET status = 'LOCKED' WHERE id = " + ACTOR);
        assertEquals("ACTOR_NOT_ACTIVE", add(ACTOR, NEW).call());
        DATABASE.execute("UPDATE sys_identity SET status = 'ACTIVE' WHERE id = " + ACTOR);
        DATABASE.execute("UPDATE sys_platform_admin SET status = 'REVOKED' WHERE identity_id = " + ACTOR);
        DATABASE.execute("DELETE FROM sys_platform_passkey WHERE identity_id = " + COLLEAGUE);

        for (long nobody : List.of(ACTOR, COLLEAGUE, EMPLOYEE, 99L)) {
            assertEquals("ACTOR_NOT_ACTIVE", add(nobody, NEW).call(), String.valueOf(nobody));
        }

        assertEquals("3 0", DATABASE.query("SELECT count(*) FROM sys_identity") + " " + mails.size());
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

    /** Every row that adding an administrator may write. */
    private static String everything() throws SQLException {
        return DATABASE.query("SELECT (SELECT string_agg(CAST(to_jsonb(i) AS TEXT), ',' ORDER BY id) FROM sys_identity i)"
            + " || (SELECT string_agg(CAST(to_jsonb(a) AS TEXT), ',' ORDER BY id) FROM sys_platform_admin a)"
            + " || (SELECT coalesce(string_agg(CAST(to_jsonb(t) AS TEXT), ',' ORDER BY id), '') FROM sys_setup_token t)");
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    @EnableJpaRepositories(basePackageClasses = IdentityRepository.class)
    @EntityScan(basePackages = "io.brix.platform.identity.entity")
    static class JpaConfig {
    }
}
