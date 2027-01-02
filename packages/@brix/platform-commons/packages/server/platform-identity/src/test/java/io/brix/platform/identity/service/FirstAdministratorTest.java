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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.SQLException;
import java.util.List;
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
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import io.brix.platform.identity.bootstrap.SuperAdminBootstrapProperties;
import io.brix.platform.identity.core.SnowflakeIdGenerator;
import io.brix.platform.identity.event.IdentityAuditFact;
import io.brix.platform.identity.internal.CreateFirstPlatformAdminCommand;
import io.brix.platform.identity.internal.PlatformBootstrapAdministrationException;
import io.brix.platform.identity.repository.BootstrapStateRepository;
import io.brix.platform.identity.repository.IdentityRepository;
import io.brix.platform.identity.repository.PlatformAdminRepository;
import io.brix.platform.identity.repository.PlatformPasskeyRepository;
import io.brix.platform.identity.repository.PlatformRecoveryCodeRepository;
import io.brix.platform.identity.repository.SetupTokenRepository;
import io.runtime.sdk.capability.IdentityAccountCapability.NewPlatformPasskey;
import io.runtime.sdk.capability.IdentityAccountCapability.OperatorSetupRequest;
import io.runtime.sdk.capability.IdentityAccountCapability.PlatformSetupCompletion;
import io.runtime.sdk.capability.IdentityAccountCapability.PlatformSetupRecord;
import io.runtime.sdk.capability.JwtIssuerCapability;
import io.runtime.sdk.capability.NotificationRequest;
import io.runtime.sdk.capability.UnitOfWork;

/**
 * The first administrator of an installation, from the bootstrap to the completed setup (super-admin
 * {@code BRX-SA-BOOT-005} and {@code BRX-SA-BOOT-006}): on PostgreSQL, because it is about what one transaction changes
 * and about requests that meet.
 */
@EnabledIfEnvironmentVariable(named = "BRIX_P0_POSTGRES_URL", matches = "jdbc:postgresql:.+")
@DataJpaTest(properties = {"spring.jpa.hibernate.ddl-auto=validate", "spring.datasource.hikari.maximum-pool-size=10"})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ContextConfiguration(classes = FirstAdministratorTest.JpaConfig.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DirtiesContext
class FirstAdministratorTest {

    private static final IdentityPostgres DATABASE = new IdentityPostgres();
    private static final String CODE = "9f86d081884c7d659a2feaa0c55ad015";
    private static final String ADDRESS = "203.0.113.9";
    private static final String PAGE = "https://id.example.test/auth/platform/setup";
    private static final String WRONG = "wrong@example.invalid";
    private static final String RIGHT = "right@example.invalid";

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
    private UnitOfWork calls;
    private PlatformBootstrapAdministrationService bootstrapping;
    private BootstrapSessions sessions;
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
        SnowflakeIdGenerator ids = new SnowflakeIdGenerator(1);
        calls = new TransactionTemplateUnitOfWork(transactions, IdentityPostgres.LIMIT_SECONDS);
        PlatformSetupLinks mail = new PlatformSetupLinks(links, ids, () -> this::mail, PAGE, audit.publisher());
        PlatformCredentials credentials = new PlatformCredentials(identities, administrators, passkeys, recoveryCodes,
            ids, audit.publisher());
        owner = new IdentityAccountCapabilityImpl(identities, administrators, Optional.of(audit.publisher()), calls,
            Optional.empty(), Optional.empty(), null, credentials, new PlatformSetup(links, identities, administrators,
                credentials, new BootstrapCompletionListener(bootstrap, identities, administrators, links,
                    audit.publisher()), mail, audit.publisher()), null);
        JwtIssuerCapability issuer = mock(JwtIssuerCapability.class);
        when(issuer.issueBootstrapSetupToken(any())).thenReturn("token");
        SuperAdminBootstrapProperties properties = new SuperAdminBootstrapProperties();
        properties.setEnabled(true);
        properties.setSetupCode(CODE);
        bootstrapping = new PlatformBootstrapAdministrationService(properties, bootstrap, identities, administrators,
            links, mail, ids, Optional.of(this::mail), audit.publisher());
        sessions = new BootstrapSessions(properties, bootstrap, administrators, Optional.of(issuer), audit.publisher(),
            calls);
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
    void theLinkOpensTheHostedPageAndThePasskeyClosesTheBootstrap() throws Exception {
        create(RIGHT).call();

        String administrator = identity(RIGHT);
        assertEquals(List.of("BOOTSTRAP_SESSION_OPENED null null", "BOOTSTRAP_ADMIN_CREATED null " + administrator,
            "SETUP_TOKEN_ISSUED null " + administrator), audited(0));
        assertTrue(audit.facts().stream().allMatch(fact -> "bootstrap".equals(fact.reasonCode()) && fact.success()));
        assertEquals(RIGHT + " platform.admin.setup.initial",
            mails.get(0).recipientEmail() + " " + mails.get(0).templateKey());
        assertEquals(Set.of("setupUrl", "hours", "time"), mails.get(0).variables().keySet());
        assertEquals("24", mails.get(0).variables().get("hours"));
        assertEquals("INITIAL_SETUP true", DATABASE.query("SELECT purpose || ' ' || (expires_at BETWEEN now()"
            + " + INTERVAL '1439 minutes' AND now() + INTERVAL '24 hours') FROM sys_setup_token"));
        assertFalse(audit.facts().toString().contains(token(RIGHT)));

        PlatformSetupRecord opened = owner.openPlatformSetup(token(RIGHT), null, ADDRESS).orElseThrow();
        assertEquals(RIGHT + " true false",
            opened.email() + " " + opened.firstSetup() + " " + opened.recoveryCodeNeeded());
        assertEquals("open", bootstrap());
        assertEquals("COMPLETED", complete(RIGHT).call());
        assertEquals("closed by " + administrator, bootstrap());
        assertEquals("BOOTSTRAP_CLOSED " + administrator + " null", audited(audit.facts().size() - 1).get(0));
        assertEquals("ACTIVE ACTIVE", state(RIGHT));
        assertEquals("t", DATABASE.query("SELECT bootstrap_session_jti IS NULL FROM sys_bootstrap_state"));
    }

    /** A mistyped address, noticed at once: nobody who reads that mailbox becomes an administrator, then or later. */
    @Test
    void onlyWhoeverWasCreatedLastMaySetUp() throws Exception {
        create(WRONG).call();
        Callable<String> pageThatIsOpen = complete(WRONG);
        int recorded = audit.facts().size();
        create(RIGHT).call();

        assertEquals("PENDING_SETUP REVOKED", state(WRONG));
        assertEquals("t", DATABASE.query("SELECT revoked_at IS NOT NULL AND revoked_by IS NULL AND revoke_reason <> ''"
            + " FROM sys_platform_admin WHERE identity_id = " + identity(WRONG)));
        assertEquals(List.of("BOOTSTRAP_SESSION_OPENED null null", "SUPER_ADMIN_REVOKED null " + identity(WRONG),
            "BOOTSTRAP_ADMIN_CREATED null " + identity(RIGHT), "SETUP_TOKEN_ISSUED null " + identity(RIGHT)),
            audited(recorded));
        assertEquals(Optional.empty(), owner.openPlatformSetup(token(WRONG), null, ADDRESS));
        assertEquals("INVALID_TOKEN", pageThatIsOpen.call());
        assertFalse(owner.sendPlatformSetupLink(ofAnOperator(WRONG)), "no operator helps them either");

        assertEquals("COMPLETED", complete(RIGHT).call());
        assertEquals("INVALID_TOKEN", pageThatIsOpen.call());
        assertEquals(RIGHT, DATABASE.query("SELECT string_agg(i.email, ', ') FROM sys_identity i"
            + " JOIN sys_platform_admin a ON a.identity_id = i.id WHERE i.status = 'ACTIVE' OR a.status = 'ACTIVE'"));
    }

    /** The runbook's way to keep somebody out leaves the grant; whoever lets them back in later must find it gone. */
    @Test
    void oneWhoWasKeptOutMeanwhileIsReplacedAsWell() throws Exception {
        create(WRONG).call();
        DATABASE.execute("UPDATE sys_identity SET status = 'DISABLED'");

        assertEquals("created", create(RIGHT).call());

        assertEquals("DISABLED REVOKED", state(WRONG));
    }

    @Test
    void whoeverIsNotReplacedKeepsTheLink() throws Exception {
        create(WRONG).call();

        assertEquals("BOOTSTRAP_EMAIL_REGISTERED", create(WRONG).call(), "the same address again");
        Callable<String> withoutMail = create(RIGHT);
        String before = everything();
        mailServerDown = true;
        assertThrows(IllegalStateException.class, withoutMail::call);
        mailServerDown = false;

        assertEquals(before, everything(), "nothing of the call is kept, and the session is not spent");
        assertEquals("PENDING_SETUP ACTIVE", state(WRONG));
        assertEquals("COMPLETED", complete(WRONG).call());
        assertEquals("BOOTSTRAP_CLOSED", withoutMail.call());
    }

    /** An older version left several unfinished ones, each with a link of their own. */
    @Test
    void theBootstrapEndsWithEveryLinkThatItHasSent() throws Exception {
        create("one@example.invalid").call();
        create("two@example.invalid").call();
        create("three@example.invalid").call();
        DATABASE.execute("UPDATE sys_platform_admin SET status = 'ACTIVE', revoked_at = NULL");
        DATABASE.execute("UPDATE sys_setup_token SET used_at = NULL");
        DATABASE.execute("INSERT INTO sys_setup_token (id, identity_id, purpose, token_hash, expires_at) SELECT 1, id,"
            + " 'TENANT_FIRST_OWNER_SETUP', 'staff', now() + INTERVAL '1 hour' FROM sys_identity"
            + " WHERE email = 'one@example.invalid'");

        List<Callable<String>> others = List.of(complete("one@example.invalid"), complete("three@example.invalid"));
        assertEquals("COMPLETED", complete("two@example.invalid").call());

        assertEquals("TENANT_FIRST_OWNER_SETUP", DATABASE.query("SELECT string_agg(purpose, ', ') FROM sys_setup_token"
            + " WHERE used_at IS NULL"));
        for (Callable<String> other : others) {
            assertEquals("INVALID_TOKEN", other.call());
        }
        assertEquals(Optional.empty(), owner.openPlatformSetup(token("one@example.invalid"), null, ADDRESS));
    }

    /** They take their turns at the bootstrap's row, so neither waits for what the other holds. */
    @Test
    void aSetupThatIsCompletedMeetsTheCreationOfAnother() throws Exception {
        create(WRONG).call();
        assertEquals(List.of("created", "INVALID_TOKEN"),
            DATABASE.atTheBootstrap(List.of(create(RIGHT), complete(WRONG))));
        assertEquals("PENDING_SETUP REVOKED", state(WRONG));

        assertEquals(List.of("COMPLETED", "BOOTSTRAP_CLOSED"),
            DATABASE.atTheBootstrap(List.of(complete(RIGHT), create("third@example.invalid"))));
        assertEquals("closed by " + identity(RIGHT), bootstrap());
        assertEquals("ACTIVE ACTIVE", state(RIGHT));
    }

    @Test
    void anOperatorsLinkEndsWithTheOneWhoIsReplaced() throws Exception {
        create(WRONG).call();

        assertEquals(List.of("true", "created"), DATABASE.together(Long.parseLong(identity(WRONG)), List.of(
            () -> String.valueOf(owner.sendPlatformSetupLink(ofAnOperator(WRONG))), create(RIGHT))));

        assertEquals("0", DATABASE.query("SELECT count(*) FROM sys_setup_token WHERE used_at IS NULL AND identity_id = "
            + identity(WRONG)));
        assertEquals("INVALID_TOKEN", complete(WRONG).call());
        assertEquals("COMPLETED", complete(RIGHT).call());
    }

    /** Creates a first administrator under a session of its own, which is open already when this returns. */
    private Callable<String> create(String email) throws SQLException {
        sessions.open(CODE, null);
        String session = DATABASE.query("SELECT bootstrap_session_jti FROM sys_bootstrap_state");
        return () -> {
            try {
                calls.required(() -> bootstrapping.createFirstAdmin(
                    new CreateFirstPlatformAdminCommand(session, "Admin", email, null)));
                return "created";
            } catch (PlatformBootstrapAdministrationException refused) {
                return refused.code().name();
            }
        };
    }

    /** Completes the setup of the last link that this person was sent; its page is open already when this returns. */
    private Callable<String> complete(String email) {
        String token = token(email);
        owner.openPlatformSetup(token, null, ADDRESS);
        return () -> owner.completePlatformSetup(new PlatformSetupCompletion(token, null, List.of(
            new NewPlatformPasskey("passkey-of-" + email.split("@")[0], "attestation-object", List.of("internal"), 0,
                true, true, "Laptop")), owner.newPlatformRecoveryCodes(), ADDRESS)).name();
    }

    private static OperatorSetupRequest ofAnOperator(String email) {
        return new OperatorSetupRequest(email, "alice", "ticket 4711", "met in person");
    }

    /** The token of the last mail to this person, which is in the link's fragment and nowhere else. */
    private String token(String email) {
        String url = mails.stream().filter(mail -> email.equals(mail.recipientEmail()))
            .reduce((earlier, later) -> later).orElseThrow().variables().get("setupUrl");
        assertTrue(url.matches(Pattern.quote(PAGE) + "#token=[A-Za-z0-9_-]{43}"), url);
        return url.substring(url.indexOf('=') + 1);
    }

    /** What the audit has from this fact on, with who did it and to whom. */
    private List<String> audited(int from) {
        List<IdentityAuditFact> facts = audit.facts();
        return facts.subList(from, facts.size()).stream()
            .map(fact -> fact.action() + " " + fact.actorIdentityId() + " " + fact.targetId()).toList();
    }

    private static String identity(String email) throws SQLException {
        return DATABASE.query("SELECT id FROM sys_identity WHERE email = '" + email + "'");
    }

    /** The status of the identity and that of the platform grant. */
    private static String state(String email) throws SQLException {
        return DATABASE.query("SELECT i.status || ' ' || a.status FROM sys_identity i JOIN sys_platform_admin a"
            + " ON a.identity_id = i.id WHERE i.email = '" + email + "'");
    }

    /** Every row that the creation of an administrator may write. */
    private static String everything() throws SQLException {
        return DATABASE.query("SELECT (SELECT string_agg(CAST(to_jsonb(i) AS TEXT), ',') FROM sys_identity i)"
            + " || (SELECT string_agg(CAST(to_jsonb(a) AS TEXT), ',') FROM sys_platform_admin a)"
            + " || (SELECT string_agg(CAST(to_jsonb(t) AS TEXT), ',') FROM sys_setup_token t)"
            + " || (SELECT CAST(to_jsonb(b) AS TEXT) FROM sys_bootstrap_state b)");
    }

    private static String bootstrap() throws SQLException {
        return DATABASE.query("SELECT coalesce('closed by ' || completed_by_identity_id, 'open')"
            + " FROM sys_bootstrap_state");
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    @EnableJpaRepositories(basePackageClasses = IdentityRepository.class)
    @EntityScan(basePackages = "io.brix.platform.identity.entity")
    static class JpaConfig {
    }
}
