/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.tenant.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.ObjectMapper;

import io.brix.platform.tenant.core.SnowflakeIdGenerator;
import io.brix.platform.tenant.internal.ChangeTenantStatusCommand;
import io.brix.platform.tenant.internal.TenantAdministration;
import io.brix.platform.tenant.internal.TenantAdministrationException;
import io.brix.platform.tenant.internal.TenantAdministrationException.Code;
import io.brix.platform.tenant.repository.BizUserProfileRepository;
import io.brix.platform.tenant.repository.InstallationQuotaRepository;
import io.brix.platform.tenant.repository.OrganizationRepository;
import io.brix.platform.tenant.repository.TenantAuditLogRepository;
import io.brix.platform.tenant.repository.TenantMemberRepository;
import io.brix.platform.tenant.repository.TenantRepository;
import io.brix.platform.tenant.support.TenantDatabaseTest;
import io.brix.platform.tenant.support.TransactionTemplateUnitOfWork;

/**
 * The platform takes a tenant out of use and puts it back (multi-tenant §1.2, §8.1, §10.1): its status, its place in the
 * installation's quota and its audit go together. What its people notice is in {@link OutOfUseTest}.
 */
@EnabledIfEnvironmentVariable(named = "BRIX_P0_POSTGRES_URL", matches = "jdbc:postgresql:.+")
class TenantStatusTest extends TenantDatabaseTest {

    private static final long ACME = 1;
    private static final long OTHER = 2;
    private static final long WAITS = 3;
    private static final long DELETED = 4;

    @Autowired
    private TenantRepository tenants;
    @Autowired
    private TenantMemberRepository members;
    @Autowired
    private InstallationQuotaRepository quotas;
    @Autowired
    private OrganizationRepository organizations;
    @Autowired
    private BizUserProfileRepository profiles;
    @Autowired
    private TenantAuditLogRepository audits;
    @Autowired
    private PlatformTransactionManager transactions;

    private TenantAdministration administration;

    @BeforeEach
    void fourTenantsAndTwoPlaces() throws SQLException {
        administration = new TenantAdministrationService(
            new TenantProvisioningServiceImpl(tenants, members, quotas, organizations, profiles,
                new SnowflakeIdGenerator(7), audits, new ObjectMapper()),
            mock(FirstOwnerInvitationService.class), tenants, mock(TenantQuotaService.class));
        DATABASE.execute("""
            TRUNCATE sys_tenant, sys_installation_quota CASCADE;
            INSERT INTO sys_tenant (id, code, name) VALUES
                (1, 'acme', 'Acme'), (2, 'other', 'Other'), (3, 'waits', 'Waits'), (4, 'deleted', 'Deleted');
            INSERT INTO sys_tenant_member (id, tenant_id, identity_id, context_id, member_type, status) VALUES
                (101, 1, 11, gen_random_uuid(), 'OWNER', 'ACTIVE'), (201, 2, 12, gen_random_uuid(), 'OWNER', 'ACTIVE');
            UPDATE sys_tenant SET status = 'ACTIVE' WHERE id IN (1, 2);
            UPDATE sys_tenant SET status = 'DELETED' WHERE id = 4;
            INSERT INTO sys_installation_quota (installation_id, quota, used) VALUES ('default', 2, 2);
            """);
    }

    @Test
    void aTenantGoesOutOfUseAndComesBackWithItsPlaceAndItsAudit() throws SQLException {
        change(ACME, false, "the contract ended");
        assertEquals("DISABLED 1", statusAndPlaces(ACME));
        assertEquals("ACTIVE 1", statusAndPlaces(OTHER));
        assertEquals("TENANT_DISABLED by nobody here TENANT 1 {\"by\": \"PLATFORM\", \"reason\": \"the contract ended\"}",
            lastAudited());

        change(ACME, false, "once more");
        assertEquals("DISABLED 1", statusAndPlaces(ACME), "it is out of use already, and frees no second place");

        change(ACME, true, "a new contract");
        assertEquals("ACTIVE 2", statusAndPlaces(ACME));
        assertEquals("TENANT_ENABLED by nobody here TENANT 1 {\"by\": \"PLATFORM\", \"reason\": \"a new contract\"}",
            lastAudited());

        change(ACME, true, "once more");
        assertEquals("ACTIVE 2", statusAndPlaces(ACME), "nor does it take one");
        assertEquals("2", DATABASE.query("SELECT count(*) FROM biz_tenant_audit_log"));
    }

    @Test
    void aTenantDoesNotComeBackWhenItsPlaceIsTaken() throws SQLException {
        change(ACME, false, "the contract ended");
        DATABASE.execute("UPDATE sys_installation_quota SET used = 2");

        assertRefused(Code.INSTALLATION_QUOTA_EXCEEDED, ACME, true);

        assertEquals("DISABLED 2", statusAndPlaces(ACME));
        assertEquals("1", DATABASE.query("SELECT count(*) FROM biz_tenant_audit_log"));
    }

    /** Two platform administrators at once: without the lock on the quota both would see the last place as free. */
    @Test
    void ofTwoTenantsThatComeBackTogetherOneGetsTheLastPlace() throws Exception {
        change(ACME, false, "the contract ended");
        change(OTHER, false, "the contract ended");
        DATABASE.execute("UPDATE sys_installation_quota SET used = 1");
        ExecutorService administrators = Executors.newFixedThreadPool(2);
        try (Connection quota = DATABASE.connect(); Statement statement = quota.createStatement()) {
            quota.setAutoCommit(false);
            statement.execute("SELECT used FROM sys_installation_quota FOR UPDATE");
            List<Future<?>> both = List.of(administrators.submit(() -> change(ACME, true, "a new contract")),
                administrators.submit(() -> change(OTHER, true, "a new contract")));
            DATABASE.awaitSessionsWaitingForALock(2);
            quota.commit();
            List<Object> refusals = new ArrayList<>();
            for (Future<?> call : both) {
                try {
                    call.get(20, TimeUnit.SECONDS);
                } catch (ExecutionException refused) {
                    refusals.add(assertInstanceOf(TenantAdministrationException.class, refused.getCause()).code());
                }
            }
            assertEquals(List.of(Code.INSTALLATION_QUOTA_EXCEEDED), refusals);
        } finally {
            administrators.shutdownNow();
        }
        assertEquals("1 2", DATABASE.query("SELECT count(*) FILTER (WHERE status = 'ACTIVE') || ' ' || max(used)"
            + " FROM sys_tenant, sys_installation_quota"));
    }

    /** Nothing sets these two statuses yet; the blueprint's table of them (§1.2) says what becomes of each. */
    @Test
    void aTenantOnTrialGoesOutOfUseAndAnArchivedOneComesBack() throws SQLException {
        DATABASE.execute("UPDATE sys_tenant SET status = 'TRIAL' WHERE id = 1");
        change(ACME, false, "the trial ended");
        assertEquals("DISABLED 1", statusAndPlaces(ACME));

        DATABASE.execute("UPDATE sys_tenant SET status = 'ARCHIVED' WHERE id = 1");
        assertRefused(Code.TENANT_STATUS_NOT_CHANGEABLE, ACME, false);
        change(ACME, true, "a new contract");
        assertEquals("ACTIVE 2", statusAndPlaces(ACME));
    }

    @Test
    void whatIsNoTenantOutOfUseOrInUseStaysAsItIs() throws SQLException {
        for (boolean inUse : List.of(true, false)) {
            assertRefused(Code.TENANT_STATUS_NOT_CHANGEABLE, WAITS, inUse);
            assertRefused(Code.TENANT_STATUS_NOT_CHANGEABLE, DELETED, inUse);
            assertRefused(Code.TENANT_NOT_FOUND, 999, inUse);
        }
        assertEquals("PENDING_ACTIVATION 2", statusAndPlaces(WAITS), "only its first owner brings it into use");
        assertEquals("DELETED 2", statusAndPlaces(DELETED));
        assertEquals("0", DATABASE.query("SELECT count(*) FROM biz_tenant_audit_log"));
    }

    private void change(long tenant, boolean inUse, String reason) {
        new TransactionTemplateUnitOfWork(transactions).required(() -> {
            administration.changeTenantStatus(new ChangeTenantStatusCommand(tenant, inUse, reason));
            return null;
        });
    }

    private void assertRefused(Code code, long tenant, boolean inUse) {
        assertEquals(code, assertThrows(TenantAdministrationException.class, () -> change(tenant, inUse, "a try")).code());
    }

    private static String statusAndPlaces(long tenant) throws SQLException {
        return DATABASE.query("SELECT status || ' ' || used FROM sys_tenant, sys_installation_quota WHERE id = " + tenant);
    }

    private static String lastAudited() throws SQLException {
        return DATABASE.query("SELECT concat_ws(' ', action, 'by', coalesce(actor_ref_id::text, 'nobody here'),"
            + " resource_type, resource_id, context) FROM biz_tenant_audit_log ORDER BY id DESC LIMIT 1");
    }
}
