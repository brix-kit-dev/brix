/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.tenant.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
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
import org.springframework.transaction.support.TransactionTemplate;

import tools.jackson.databind.ObjectMapper;

import io.brix.platform.tenant.core.IdGenerator;
import io.brix.platform.tenant.entity.Tenant;
import io.brix.platform.tenant.entity.TenantInvitation;
import io.brix.platform.tenant.enums.InvitationInviterType;
import io.brix.platform.tenant.enums.InvitationPurpose;
import io.brix.platform.tenant.enums.InvitationStatus;
import io.brix.platform.tenant.enums.TenantMemberType;
import io.brix.platform.tenant.internal.CreateFirstOwnerInvitationCommand;
import io.brix.platform.tenant.internal.ResendFirstOwnerInvitationCommand;
import io.brix.platform.tenant.internal.RevokeFirstOwnerInvitationCommand;
import io.brix.platform.tenant.internal.TenantAdministrationException;
import io.brix.platform.tenant.repository.BizUserProfileRepository;
import io.brix.platform.tenant.repository.InstallationQuotaRepository;
import io.brix.platform.tenant.repository.OrganizationRepository;
import io.brix.platform.tenant.repository.TenantAuditLogRepository;
import io.brix.platform.tenant.repository.TenantInvitationRepository;
import io.brix.platform.tenant.repository.TenantMemberRepository;
import io.brix.platform.tenant.repository.TenantRepository;
import io.brix.platform.tenant.security.SecretHashing;
import io.runtime.sdk.capability.EventBusCapability;
import io.runtime.sdk.capability.FirstOwnerInviteeIdentitySetupCapability;
import io.runtime.sdk.capability.NotificationCapability;
import io.runtime.sdk.event.IntegrationEvent;

/**
 * The FIRST_OWNER flows two at a time on one tenant: an administrator creates, resends or revokes an invitation while
 * its invitee accepts it, or while the delivery after the invitee's setup sends its link; and a change of the tenant's
 * status beside them. Every flow locks the invitation, the tenant and the installation quota in this order
 * (multi-tenant §5.7), so the second waits for the first and each gets its answer; with two orders PostgreSQL ended
 * one of them as a deadlock, SQL state 40P01 (standard-link queue item 43, 43a, D274).
 *
 * <p>The meeting is arranged, not hoped for: the test holds the tenant's row, which every flow needs, starts the first
 * flow, waits until PostgreSQL shows it waiting for a lock, does the same with the second and lets the row go. Each
 * pair runs in both orders.</p>
 *
 * <p>Row locks, what a locking read finds after it waited, and the deadlock check are PostgreSQL's, so this runs only
 * when {@code BRIX_P0_POSTGRES_URL}, {@code BRIX_P0_POSTGRES_USER} and {@code BRIX_P0_POSTGRES_PASSWORD} name a
 * throwaway PostgreSQL database, as they do in CI. The tables are the owner's own, from its migrations, in a schema
 * that is dropped at the end.</p>
 */
@EnabledIfEnvironmentVariable(named = "BRIX_P0_POSTGRES_URL", matches = "jdbc:postgresql:.+")
@DataJpaTest(properties = {
    "spring.jpa.hibernate.ddl-auto=none",
    "spring.flyway.enabled=false",
    "spring.datasource.hikari.maximum-pool-size=4"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ContextConfiguration(classes = FirstOwnerInvitationLockOrderTest.JpaConfig.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DirtiesContext
class FirstOwnerInvitationLockOrderTest {

    private static final String SCHEMA =
        "first_owner_locks_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    private static final String OPERATOR = "platform-identity:9";
    private static final String PAGE = "https://console.example.test/invite";
    private static final long INVITEE = 500L;
    private static final int LIMIT_SECONDS = 20;

    @Autowired
    private TenantRepository tenants;

    @Autowired
    private TenantInvitationRepository invitations;

    @Autowired
    private TenantMemberRepository members;

    @Autowired
    private OrganizationRepository organizations;

    @Autowired
    private InstallationQuotaRepository quotas;

    @Autowired
    private BizUserProfileRepository profiles;

    @Autowired
    private TenantAuditLogRepository audits;

    @Autowired
    private PlatformTransactionManager transactions;

    private final AtomicLong ids = new AtomicLong(System.nanoTime());
    private final ExecutorService flows = Executors.newFixedThreadPool(2);
    private volatile String inviteeEmail;

    @BeforeAll
    static void migrate() throws SQLException {
        Flyway.configure()
            .dataSource(url(), System.getenv("BRIX_P0_POSTGRES_USER"), System.getenv("BRIX_P0_POSTGRES_PASSWORD"))
            .schemas(SCHEMA)
            .locations("classpath:db/migration/platform-tenant")
            .table("flyway_schema_history_platform_tenant")
            .load()
            .migrate();
        try (Connection connection = connect(); Statement statement = connection.createStatement()) {
            statement.execute("UPDATE sys_installation_quota SET quota = 100");
        }
    }

    @AfterAll
    static void dropSchema() throws SQLException {
        try (Connection connection = connect(); Statement statement = connection.createStatement()) {
            statement.execute("SET lock_timeout = '" + LIMIT_SECONDS + "s'");
            statement.execute("DROP SCHEMA " + SCHEMA + " CASCADE");
        }
    }

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", FirstOwnerInvitationLockOrderTest::url);
        registry.add("spring.datasource.username", () -> System.getenv("BRIX_P0_POSTGRES_USER"));
        registry.add("spring.datasource.password", () -> System.getenv("BRIX_P0_POSTGRES_PASSWORD"));
    }

    @AfterEach
    void flowsEnd() throws InterruptedException {
        flows.shutdown();
        assertTrue(flows.awaitTermination(2 * LIMIT_SECONDS, TimeUnit.SECONDS), "a flow never ended");
    }

    @Test
    void aResendWhileTheInviteeAccepts() throws Exception {
        long acceptedFirst = invited("accepts-first@example.com");
        assertEquals(List.of("accepted: ACTIVE", "TENANT_NOT_PENDING_ACTIVATION"),
            together(acceptedFirst, () -> accept(acceptedFirst), () -> resend(acceptedFirst)));
        assertEquals("ACTIVE [ACCEPTED]", left(acceptedFirst));

        long resentFirst = invited("resent-first@example.com");
        assertEquals(List.of("resent", "FIRST_OWNER_INVITATION_NOT_ACCEPTABLE"),
            together(resentFirst, () -> resend(resentFirst), () -> accept(resentFirst)));
        assertEquals("PENDING_ACTIVATION [REVOKED, PENDING]", left(resentFirst));
    }

    @Test
    void aResendWhileTheDeliveryAfterTheSetupSendsTheLink() throws Exception {
        long sentFirst = invited("sent-first@example.com");
        assertEquals(List.of("sent 1", "resent"),
            together(sentFirst, this::deliverAfterSetup, () -> resend(sentFirst)));
        assertEquals("PENDING_ACTIVATION [REVOKED, PENDING]", left(sentFirst));

        long resentFirst = invited("resent-before@example.com");
        assertEquals(List.of("resent", "sent 0"),
            together(resentFirst, () -> resend(resentFirst), this::deliverAfterSetup),
            "the resend has sent the link of the invitation that replaced the one the delivery waited for");
        assertEquals("PENDING_ACTIVATION [REVOKED, PENDING]", left(resentFirst));
    }

    @Test
    void aResendOfOneInvitationWhileTheDeliverySendsTheInviteesTwo() throws Exception {
        long one = invited("owner-of-two@example.com");
        long other = invited("owner-of-two@example.com");

        assertEquals(List.of("sent 2", "resent"),
            together(one, this::deliverAfterSetup, () -> resend(other)));
        assertEquals("PENDING_ACTIVATION [PENDING]", left(one));
        assertEquals("PENDING_ACTIVATION [REVOKED, PENDING]", left(other));
    }

    @Test
    void aCreationWhileTheInviteeAccepts() throws Exception {
        long createdFirst = invited("created-first@example.com");
        assertEquals(List.of("FIRST_OWNER_INVITATION_EXISTS", "accepted: ACTIVE"),
            together(createdFirst, () -> create(createdFirst), () -> accept(createdFirst)));
        assertEquals("ACTIVE [ACCEPTED]", left(createdFirst));

        long acceptedFirst = invited("accepts-before@example.com");
        assertEquals(List.of("accepted: ACTIVE", "TENANT_NOT_PENDING_ACTIVATION"),
            together(acceptedFirst, () -> accept(acceptedFirst), () -> create(acceptedFirst)));
        assertEquals("ACTIVE [ACCEPTED]", left(acceptedFirst));
    }

    @Test
    void aCreationWhileTheDeliveryAfterTheSetupSendsTheLink() throws Exception {
        long createdFirst = invited("created-before@example.com");
        assertEquals(List.of("FIRST_OWNER_INVITATION_EXISTS", "sent 1"),
            together(createdFirst, () -> create(createdFirst), this::deliverAfterSetup));

        long sentFirst = invited("sent-before@example.com");
        assertEquals(List.of("sent 1", "FIRST_OWNER_INVITATION_EXISTS"),
            together(sentFirst, this::deliverAfterSetup, () -> create(sentFirst)));
        assertEquals("PENDING_ACTIVATION [PENDING]", left(sentFirst));
    }

    @Test
    void aRevocationThatWaitedForTheAcceptanceLeavesTheInvitationAccepted() throws Exception {
        long tenant = invited("accepted@example.com");
        long invitation = invitationOf(tenant);

        assertEquals(List.of("accepted: ACTIVE", "FIRST_OWNER_INVITATION_NOT_REVOKABLE"),
            together(tenant, () -> accept(tenant), () -> revoke(tenant, invitation)));
        assertEquals("ACTIVE [ACCEPTED]", left(tenant));
    }

    @Test
    void twoResendsAtOnceLeaveOnePendingInvitation() throws Exception {
        long tenant = invited("resent-twice@example.com");

        assertEquals(List.of("resent", "resent"),
            together(tenant, () -> resend(tenant), () -> resend(tenant)),
            "the second finds the invitation it waited for ended, and takes the one that replaced it");
        assertEquals("PENDING_ACTIVATION [REVOKED, REVOKED, PENDING]", left(tenant));
    }

    @Test
    void anActivationThatWaitedForTheAcceptanceFindsTheTenantActive() throws Exception {
        long tenant = invited("activated-at-once@example.com");
        int slots = slotsUsed();

        assertEquals(List.of("accepted: ACTIVE", "changed"),
            together(tenant, () -> accept(tenant), () -> changed(tenant, TenantProvisioningService::activateTenant)),
            "it is in use already, and takes no second slot");
        assertEquals("ACTIVE [ACCEPTED]", left(tenant));
        assertEquals(slots + 1, slotsUsed());
    }

    @Test
    void aTenantDisabledTwiceAtOnceReleasesOneSlotOfTheInstallationQuota() throws Exception {
        long other = invited("keeps-its-slot@example.com");
        accept(other);
        long tenant = invited("disabled-twice@example.com");
        accept(tenant);
        int slots = slotsUsed();

        assertEquals(List.of("changed", "changed"),
            together(tenant,
                () -> changed(tenant, TenantProvisioningService::disableTenant),
                () -> changed(tenant, TenantProvisioningService::disableTenant)));
        assertEquals(slots - 1, slotsUsed());
    }

    /**
     * Two flows that meet on the tenant, the second behind the first; their answers. The test holds the tenant's row
     * until PostgreSQL shows both waiting for a lock.
     */
    private List<String> together(long tenant, Callable<String> first, Callable<String> second) throws Exception {
        Future<String> one;
        Future<String> other;
        try (Connection held = connect(); Statement statement = held.createStatement()) {
            held.setAutoCommit(false);
            statement.execute("SELECT id FROM sys_tenant WHERE id = " + tenant + " FOR UPDATE");
            one = flows.submit(() -> answer(first));
            awaitSessionsWaitingForALock(1);
            other = flows.submit(() -> answer(second));
            awaitSessionsWaitingForALock(2);
            held.rollback();
        }
        return List.of(one.get(2 * LIMIT_SECONDS, TimeUnit.SECONDS), other.get(2 * LIMIT_SECONDS, TimeUnit.SECONDS));
    }

    private static void awaitSessionsWaitingForALock(int sessions) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(LIMIT_SECONDS / 2);
        int waiting = -1;
        // A connection of its own without a transaction: each statement then sees the sessions as they are now.
        try (Connection watcher = connect(); Statement statement = watcher.createStatement()) {
            while (System.nanoTime() < end) {
                try (ResultSet rows = statement.executeQuery("SELECT count(*) FROM pg_stat_activity"
                        + " WHERE datname = current_database() AND wait_event_type = 'Lock'")) {
                    rows.next();
                    waiting = rows.getInt(1);
                }
                if (waiting == sessions) {
                    return;
                }
                Thread.sleep(10);
            }
        }
        fail(sessions + " sessions should wait for a lock, " + waiting + " do");
    }

    /** What the flow's caller is answered: its result, the owner's code, or the state PostgreSQL ended it with. */
    private static String answer(Callable<String> flow) {
        try {
            return flow.call();
        } catch (TenantAdministrationException refused) {
            return refused.code().name();
        } catch (IllegalStateException refused) {
            return refused.getMessage();
        } catch (Exception failure) {
            for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
                if (cause instanceof SQLException ended && ended.getSQLState() != null) {
                    return "SQL state " + ended.getSQLState();
                }
            }
            return failure.toString();
        }
    }

    private String accept(long tenant) {
        return committed(() -> "accepted: "
            + invitees(Optional.of(mail -> { })).accept(token(tenant), INVITEE).tenantStatus());
    }

    private String create(long tenant) {
        return committed(() -> {
            service().create(new CreateFirstOwnerInvitationCommand(tenant, inviteeEmail, OPERATOR, "en-US"));
            return "created";
        });
    }

    private String resend(long tenant) {
        return committed(() -> {
            service().resend(new ResendFirstOwnerInvitationCommand(tenant, OPERATOR, "en-US"));
            return "resent";
        });
    }

    private String revoke(long tenant, long invitation) {
        return committed(() -> {
            service().revoke(new RevokeFirstOwnerInvitationCommand(tenant, invitation, OPERATOR));
            return "revoked";
        });
    }

    private String deliverAfterSetup() {
        AtomicInteger mails = new AtomicInteger();
        Optional<NotificationCapability> counted = Optional.of(mail -> mails.incrementAndGet());
        return committed(() -> {
            invitees(counted).sendPendingAfterSetup(INVITEE);
            return "sent " + mails;
        });
    }

    private String changed(long tenant, StatusChange change) {
        return committed(() -> {
            change.of(new TenantProvisioningServiceImpl(tenants, members, quotas, organizations, profiles, new Ids(),
                audits, new ObjectMapper()), tenant, "the contract ended");
            return "changed";
        });
    }

    private interface StatusChange {
        void of(TenantProvisioningService service, long tenant, String reason);
    }

    private static int slotsUsed() throws SQLException {
        return Integer.parseInt(query("SELECT used FROM sys_installation_quota"));
    }

    /** A tenant that waits for its first owner, with one pending invitation to this address. */
    private long invited(String email) {
        inviteeEmail = email;
        long tenantId = ids.incrementAndGet();
        committed(() -> {
            Tenant tenant = new Tenant("tenant-" + tenantId, "Tenant " + tenantId);
            tenant.setId(tenantId);
            tenants.saveAndFlush(tenant);
            TenantInvitation invitation = new TenantInvitation();
            invitation.setId(ids.incrementAndGet());
            invitation.setTenantId(tenantId);
            invitation.setTargetType(TenantInvitation.InvitationTargetType.MEMBER);
            invitation.setTargetRole(TenantMemberType.OWNER);
            invitation.setInvitationPurpose(InvitationPurpose.FIRST_OWNER);
            invitation.setInviterType(InvitationInviterType.PLATFORM_ADMIN);
            invitation.setPlatformOperatorRef(OPERATOR);
            invitation.setInviteeEmail(email);
            invitation.setTokenHash(SecretHashing.sha256Base64Url(token(tenantId)));
            invitation.setStatus(InvitationStatus.PENDING);
            invitation.setExpiresAt(OffsetDateTime.now().plusHours(1));
            invitations.save(invitation);
            return null;
        });
        return tenantId;
    }

    private static String token(long tenant) {
        return "token-" + tenant;
    }

    private static long invitationOf(long tenant) throws SQLException {
        return Long.parseLong(query("SELECT id FROM sys_tenant_invitation WHERE tenant_id = " + tenant));
    }

    /** The tenant's status and, oldest first, its invitations'. */
    private static String left(long tenant) throws SQLException {
        return query("SELECT status FROM sys_tenant WHERE id = " + tenant) + " ["
            + query("SELECT string_agg(status, ', ' ORDER BY id) FROM sys_tenant_invitation WHERE tenant_id = " + tenant)
            + "]";
    }

    private static String query(String sql) throws SQLException {
        try (Connection connection = connect(); Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery(sql)) {
            rows.next();
            return rows.getString(1);
        }
    }

    private static String url() {
        String url = System.getenv("BRIX_P0_POSTGRES_URL");
        return url + (url.contains("?") ? "&" : "?") + "currentSchema=" + SCHEMA;
    }

    private static Connection connect() throws SQLException {
        return DriverManager.getConnection(
            url(), System.getenv("BRIX_P0_POSTGRES_USER"), System.getenv("BRIX_P0_POSTGRES_PASSWORD"));
    }

    private FirstOwnerInvitationService service() {
        return service(Optional.of(mail -> { }));
    }

    private InviteeService invitees(Optional<NotificationCapability> mails) {
        return new InviteeServiceImpl(invitations, tenants, members, profiles, audits, new ActiveInvitee(),
            service(mails), mails, PAGE, new Ids(), new ObjectMapper());
    }

    private FirstOwnerInvitationService service(Optional<NotificationCapability> mails) {
        return new FirstOwnerInvitationService(invitations, tenants, members, new ActiveInvitee(), quotas, profiles,
            new NoEvents(), audits, mails, new Ids(), new ObjectMapper(), PAGE);
    }

    private <T> T committed(Callable<T> work) {
        TransactionTemplate unitOfWork = new TransactionTemplate(transactions);
        unitOfWork.setTimeout(LIMIT_SECONDS);
        return unitOfWork.execute(status -> {
            try {
                return work.call();
            } catch (RuntimeException failure) {
                throw failure;
            } catch (Exception failure) {
                throw new IllegalStateException(failure);
            }
        });
    }

    /** The invitee has an active identity already, so the link goes out at once. */
    private final class ActiveInvitee implements FirstOwnerInviteeIdentitySetupCapability {

        @Override
        public boolean sendSetupIfRequired(Long tenantId, String email, String platformOperatorRef, String locale) {
            return false;
        }

        @Override
        public String requireIdentityEmail(Long identityId) {
            return inviteeEmail;
        }

        @Override
        public String requireActiveIdentityEmail(Long identityId) {
            return inviteeEmail;
        }
    }

    private static final class NoEvents implements EventBusCapability {

        @Override
        public void publishIntegration(IntegrationEvent event) {
        }
    }

    private final class Ids implements IdGenerator {

        @Override
        public long nextId() {
            return ids.incrementAndGet();
        }

        @Override
        public long parseTimestamp(long id) {
            return id;
        }

        @Override
        public long parseWorkerId(long id) {
            return 0;
        }
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    @EnableJpaRepositories(basePackages = "io.brix.platform.tenant.repository")
    @EntityScan(basePackages = "io.brix.platform.tenant.entity")
    static class JpaConfig {
    }
}
