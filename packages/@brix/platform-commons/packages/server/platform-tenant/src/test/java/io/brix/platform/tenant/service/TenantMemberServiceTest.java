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
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.function.Executable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;

import tools.jackson.databind.ObjectMapper;

import io.brix.platform.tenant.core.SnowflakeIdGenerator;
import io.brix.platform.tenant.enums.MemberStatus;
import io.brix.platform.tenant.enums.TenantMemberType;
import io.brix.platform.tenant.repository.TenantAuditLogRepository;
import io.brix.platform.tenant.repository.TenantMemberRepository;
import io.brix.platform.tenant.repository.TenantRepository;
import io.brix.platform.tenant.service.TenantMemberException.Code;
import io.brix.platform.tenant.support.TenantDatabaseTest;
import io.brix.platform.tenant.support.TransactionTemplateUnitOfWork;
import io.runtime.sdk.capability.FirstOwnerInviteeIdentitySetupCapability;
import io.runtime.sdk.page.Page;
import io.runtime.sdk.page.PageRequest;
import io.runtime.sdk.plugin.AccessScope;

/**
 * Who is on the list of a tenant's members (multi-tenant §9.8.2, BRX-TENANT-AUTHZ-006): the scope decides what the
 * query reads, so nobody of another tenant, and nobody else for somebody who sees only themselves, ever leaves the
 * database. And who gives whom another role (§8.2, BRX-TENANT-AUTHZ-007, -008, -010).
 */
@EnabledIfEnvironmentVariable(named = "BRIX_P0_POSTGRES_URL", matches = "jdbc:postgresql:.+")
class TenantMemberServiceTest extends TenantDatabaseTest {

    private static final long ACME = 1;
    private static final long OWNER = 101;
    private static final long MEMBER = 103;
    private static final StaffCaller ADMINISTRATOR = new StaffCaller(ACME, 102, TenantMemberType.ADMIN, false);
    private static final StaffCaller APPOINTS_OWNERS = new StaffCaller(ACME, OWNER, TenantMemberType.OWNER, true);
    private static final StaffCaller OTHER_OWNER = new StaffCaller(ACME, 102, TenantMemberType.OWNER, true);

    @Autowired
    private TenantMemberRepository members;

    @Autowired
    private TenantRepository tenants;

    @Autowired
    private TenantAuditLogRepository audits;

    @Autowired
    private PlatformTransactionManager transactions;

    private TenantMemberService service;

    @BeforeEach
    void twoTenants() throws SQLException {
        FirstOwnerInviteeIdentitySetupCapability identities = mock(FirstOwnerInviteeIdentitySetupCapability.class);
        when(identities.findIdentityEmails(anyCollection())).thenAnswer(call -> call.<Collection<Long>>getArgument(0)
            .stream().filter(identity -> identity != 16)
            .collect(Collectors.toMap(identity -> identity, identity -> identity + "@example.test")));
        service = new TenantMemberServiceImpl(tenants, members, audits, identities, new SnowflakeIdGenerator(7),
            new ObjectMapper());
        DATABASE.execute("""
            TRUNCATE sys_tenant CASCADE;
            INSERT INTO sys_tenant (id, code, name) VALUES (1, 'acme', 'Acme'), (2, 'other', 'Other');
            INSERT INTO sys_tenant_member (id, tenant_id, identity_id, context_id, member_type, status) VALUES
                (106, 1, 16, gen_random_uuid(), 'MEMBER', 'REVOKED'),
                (201, 2, 11, gen_random_uuid(), 'OWNER', 'ACTIVE'),
                (101, 1, 11, gen_random_uuid(), 'OWNER', 'ACTIVE'),
                (102, 1, 12, gen_random_uuid(), 'ADMIN', 'ACTIVE'),
                (103, 1, 13, gen_random_uuid(), 'MEMBER', 'ACTIVE'),
                (104, 1, 14, gen_random_uuid(), 'MEMBER', 'DISABLED'),
                (105, 1, 15, gen_random_uuid(), 'MEMBER', 'INVITED'),
                (203, 2, 13, gen_random_uuid(), 'MEMBER', 'ACTIVE');
            """);
    }

    @Test
    void everybodyInTheTenantIsOnTheListAndNobodyElse() throws SQLException {
        DATABASE.execute("UPDATE sys_tenant_member SET joined_at = '2027-01-01T00:00:00Z' WHERE id = 101");
        Page<TenantMemberView> everybody = list(AccessScope.TENANT, OWNER, 1, 20);

        assertEquals(List.of(
            "101 11@example.test OWNER ACTIVE",
            "102 12@example.test ADMIN ACTIVE",
            "103 13@example.test MEMBER ACTIVE",
            "104 14@example.test MEMBER DISABLED",
            "105 15@example.test MEMBER INVITED",
            "106 null MEMBER REVOKED"), lines(everybody), "the first who joined on top; 16 has no account any more");
        assertEquals(6, everybody.total());
        assertEquals(OffsetDateTime.parse("2027-01-01T00:00:00Z").toInstant(),
            everybody.items().get(0).joinedAt().toInstant());
    }

    @Test
    void whoSeesOnlyThemselvesGetsNobodyElse() {
        for (int size : List.of(20, 1)) {
            Page<TenantMemberView> own = list(AccessScope.SELF, MEMBER, 1, size);
            assertEquals(List.of("103 13@example.test MEMBER ACTIVE"), lines(own));
            assertEquals(1, own.total(), "nor how many others there are; a full page is counted in the database");
        }
        assertEquals(new Page<>(List.of(), 2, 1, 1), list(AccessScope.SELF, MEMBER, 2, 1));
        assertEquals(new Page<>(List.of(), 1, 20, 0), list(AccessScope.SELF, 203, 1, 20), "a member of another tenant");
    }

    @Test
    void thePagesFollowEachOther() {
        List<List<Long>> expected = List.of(List.of(101L, 102L, 103L, 104L), List.of(105L, 106L), List.of());
        for (int page = 1; page <= expected.size(); page++) {
            Page<TenantMemberView> found = list(AccessScope.TENANT, OWNER, page, 4);
            assertEquals(expected.get(page - 1), found.items().stream().map(TenantMemberView::memberId).toList());
            assertEquals(6, found.total(), "those of the other tenant do not count, on page " + page);
        }
    }

    /** Multi-tenant §8.2: with its authorization version goes everything that the member was signed in with. */
    @Test
    void anotherRoleEndsWhatTheMemberWasSignedInWithAndIsInTheAudit() throws SQLException {
        changeRole(ADMINISTRATOR, MEMBER, TenantMemberType.ADMIN);
        assertEquals("ADMIN 2", roleAndVersion(MEMBER));
        assertEquals("MEMBER_ROLE_CHANGED by 102 TENANT_MEMBER 103 {\"to\": \"ADMIN\", \"from\": \"MEMBER\"}",
            audited());
        assertEquals("MEMBER 1", roleAndVersion(203), "the same person in another tenant");

        changeRole(APPOINTS_OWNERS, MEMBER, TenantMemberType.ADMIN);
        assertEquals("ADMIN 2", roleAndVersion(MEMBER), "they have it already");
        assertEquals("1", row("SELECT count(*) FROM biz_tenant_audit_log"));

        changeRole(ADMINISTRATOR, ADMINISTRATOR.memberId(), TenantMemberType.MEMBER);
        assertEquals("MEMBER 2", roleAndVersion(ADMINISTRATOR.memberId()), "an administrator may step down");
    }

    @Test
    void whoMayNotAppointOwnersNeitherMakesNorChangesOne() throws SQLException {
        assertRefused(Code.OWNER_ONLY, () -> changeRole(ADMINISTRATOR, OWNER, TenantMemberType.MEMBER));
        assertRefused(Code.OWNER_ONLY, () -> changeRole(ADMINISTRATOR, MEMBER, TenantMemberType.OWNER));
        assertEquals("OWNER 1", roleAndVersion(OWNER));
        assertEquals("MEMBER 1", roleAndVersion(MEMBER));
        assertEquals("0", row("SELECT count(*) FROM biz_tenant_audit_log"));
    }

    @Test
    void aMemberOfAnotherTenantIsNotFound() throws SQLException {
        assertRefused(Code.MEMBER_NOT_FOUND, () -> changeRole(APPOINTS_OWNERS, 203, TenantMemberType.ADMIN));
        assertRefused(Code.MEMBER_NOT_FOUND, () -> changeRole(APPOINTS_OWNERS, 999, TenantMemberType.ADMIN));
        assertEquals("MEMBER 1", roleAndVersion(203));
    }

    /** Two at once: whoever comes second finds what the first has made of it, and neither change loses its version. */
    @Test
    void theSecondChangeWaitsForTheFirst() throws Exception {
        ExecutorService staff = Executors.newSingleThreadExecutor();
        try (Connection first = DATABASE.connect(); Statement statement = first.createStatement()) {
            first.setAutoCommit(false);
            statement.execute("UPDATE sys_tenant_member SET member_type = 'ADMIN', authz_version = 2 WHERE id = 103");
            Future<?> second = staff.submit(() -> changeRole(APPOINTS_OWNERS, MEMBER, TenantMemberType.MEMBER));
            DATABASE.awaitSessionsWaitingForALock(1);
            first.commit();
            second.get(20, TimeUnit.SECONDS);
        } finally {
            staff.shutdownNow();
        }
        assertEquals("MEMBER 3", roleAndVersion(MEMBER));
    }

    /** Somebody puts an administrator down or out of use while a call of theirs, let in before, waits for the row. */
    @Test
    void whatIsDoneToSomebodyIsNotUndoneByACallOfTheirsThatWasOnItsWay() throws Exception {
        long administrator = ADMINISTRATOR.memberId();
        whileTheirCallWaits("member_type = 'MEMBER'",
            () -> changeRole(ADMINISTRATOR, administrator, TenantMemberType.ADMIN));
        assertEquals("MEMBER ACTIVE 2", roleStatusAndVersion(administrator));
        whileTheirCallWaits("member_type = 'ADMIN', status = 'DISABLED'",
            () -> changeStatus(ADMINISTRATOR, administrator, MemberStatus.ACTIVE));
        assertEquals("ADMIN DISABLED 3", roleStatusAndVersion(administrator));
        assertRefused(Code.CALLER_CHANGED, () -> changeRole(ADMINISTRATOR, MEMBER, TenantMemberType.ADMIN));
        assertEquals("0", row("SELECT count(*) FROM biz_tenant_audit_log"));
    }

    private static void whileTheirCallWaits(String change, Executable call) throws Exception {
        ExecutorService staff = Executors.newSingleThreadExecutor();
        try (Connection first = DATABASE.connect(); Statement statement = first.createStatement()) {
            first.setAutoCommit(false);
            statement.execute("UPDATE sys_tenant_member SET " + change + ", authz_version = authz_version + 1"
                + " WHERE id = 102");
            Future<?> theirs = staff.submit(() -> assertRefused(Code.CALLER_CHANGED, call));
            DATABASE.awaitSessionsWaitingForALock(1);
            first.commit();
            theirs.get(20, TimeUnit.SECONDS);
        } finally {
            staff.shutdownNow();
        }
    }

    /** Multi-tenant §8.2: no access token of before lets them in, also once they are back. */
    @Test
    void aMemberGoesOutOfUseAndComesBackInTheRoleThatTheyHad() throws SQLException {
        changeStatus(ADMINISTRATOR, MEMBER, MemberStatus.DISABLED);
        assertEquals("MEMBER DISABLED 2", roleStatusAndVersion(MEMBER));
        assertEquals("MEMBER_DISABLED by 102 TENANT_MEMBER 103 {}", audited());
        assertEquals("MEMBER ACTIVE 1", roleStatusAndVersion(203), "the same person in another tenant");

        changeStatus(ADMINISTRATOR, MEMBER, MemberStatus.DISABLED);
        assertEquals("MEMBER DISABLED 2", roleStatusAndVersion(MEMBER), "they are out of use already");
        assertEquals("1", row("SELECT count(*) FROM biz_tenant_audit_log"));

        changeStatus(ADMINISTRATOR, MEMBER, MemberStatus.ACTIVE);
        assertEquals("MEMBER ACTIVE 3", roleStatusAndVersion(MEMBER));
        assertEquals("1", row("SELECT count(*) FROM biz_tenant_audit_log WHERE action = 'MEMBER_ENABLED'"));
    }

    @Test
    void whoMayNotAppointOwnersTakesNoneOutOfUse() throws SQLException {
        assertRefused(Code.OWNER_ONLY, () -> changeStatus(ADMINISTRATOR, OWNER, MemberStatus.DISABLED));
        assertEquals("OWNER ACTIVE 1", roleStatusAndVersion(OWNER));
    }

    @Test
    void onlyWhoIsInTheTenantGoesOutOfUseOrComesBack() throws SQLException {
        for (long nobody : List.of(203L, 999L, 105L, 106L)) {
            for (MemberStatus status : List.of(MemberStatus.ACTIVE, MemberStatus.DISABLED)) {
                assertRefused(Code.MEMBER_NOT_FOUND, () -> changeStatus(APPOINTS_OWNERS, nobody, status));
            }
        }
        assertEquals("MEMBER ACTIVE 1", roleStatusAndVersion(203));
        assertEquals("MEMBER INVITED 1", roleStatusAndVersion(105));
        assertEquals("MEMBER REVOKED 1", roleStatusAndVersion(106));
        assertEquals("0", row("SELECT count(*) FROM biz_tenant_audit_log"));
    }

    /** Multi-tenant §9.8.2: somebody new is appointed first, and whoever was it can step down then. */
    @Test
    void anOwnerAppointsAnotherAndStepsDown() throws SQLException {
        changeRole(APPOINTS_OWNERS, MEMBER, TenantMemberType.OWNER);
        assertEquals("OWNER 2", roleAndVersion(MEMBER));
        assertEquals("MEMBER_ROLE_CHANGED by 101 TENANT_MEMBER 103 {\"to\": \"OWNER\", \"from\": \"MEMBER\"}", audited());

        changeRole(APPOINTS_OWNERS, OWNER, TenantMemberType.ADMIN);
        assertEquals("ADMIN 2", roleAndVersion(OWNER));
        StaffCaller successor = new StaffCaller(ACME, MEMBER, TenantMemberType.OWNER, true);
        assertRefused(Code.LAST_OWNER_PROTECTED, () -> changeRole(successor, MEMBER, TenantMemberType.ADMIN));
    }

    /** Multi-tenant §5.6, T-18. An owner who is out of use helps nobody. */
    @Test
    void theLastOwnerInUseStaysOne() throws SQLException {
        DATABASE.execute("UPDATE sys_tenant_member SET member_type = 'OWNER' WHERE id = 104");
        assertRefused(Code.LAST_OWNER_PROTECTED, () -> changeRole(APPOINTS_OWNERS, OWNER, TenantMemberType.MEMBER));
        assertRefused(Code.LAST_OWNER_PROTECTED, () -> changeStatus(APPOINTS_OWNERS, OWNER, MemberStatus.DISABLED));
        assertEquals("OWNER ACTIVE 1", roleStatusAndVersion(OWNER));
        assertEquals("0", row("SELECT count(*) FROM biz_tenant_audit_log"));

        changeStatus(APPOINTS_OWNERS, 104, MemberStatus.ACTIVE);
        changeStatus(new StaffCaller(ACME, 104, TenantMemberType.OWNER, true), OWNER, MemberStatus.DISABLED);
        assertEquals("OWNER DISABLED 2", roleStatusAndVersion(OWNER));
        changeRole(new StaffCaller(ACME, 104, TenantMemberType.OWNER, true), OWNER, TenantMemberType.MEMBER);
        assertEquals("MEMBER DISABLED 3", roleStatusAndVersion(OWNER), "one who is out of use is no owner to keep");
    }

    /**
     * Multi-tenant §5.6, I8: both are let in as owners, and both wait until one of them has the tenant for itself. Also
     * with a third owner, the second is no owner any more who could put another one down.
     */
    @Test
    void ofTwoOwnersWhoPutEachOtherDownTheSecondIsNoneAnyMore() throws Exception {
        for (String owners : List.of("(101, 102)", "(101, 102, 103)")) {
            DATABASE.execute("UPDATE sys_tenant_member SET member_type = 'OWNER', status = 'ACTIVE' WHERE id IN " + owners);
            assertEquals(List.of(Code.CALLER_CHANGED), refusedTogether(
                () -> changeRole(APPOINTS_OWNERS, 102, TenantMemberType.ADMIN),
                () -> changeStatus(OTHER_OWNER, OWNER, MemberStatus.DISABLED)));
            assertEquals(owners.contains("103") ? "2" : "1", ownersInUse(), owners);
        }
        assertEquals("2", row("SELECT count(*) FROM biz_tenant_audit_log"));
    }

    @Test
    void ofTwoOwnersWhoStepDownTogetherOneStays() throws Exception {
        DATABASE.execute("UPDATE sys_tenant_member SET member_type = 'OWNER' WHERE id = 102");

        assertEquals(List.of(Code.LAST_OWNER_PROTECTED), refusedTogether(
            () -> changeRole(APPOINTS_OWNERS, OWNER, TenantMemberType.ADMIN),
            () -> changeRole(OTHER_OWNER, 102, TenantMemberType.MEMBER)));

        assertEquals("1", ownersInUse());
        assertEquals("1", row("SELECT count(*) FROM biz_tenant_audit_log"));
    }

    /** What is refused of two calls that are let in and then wait for the tenant together. */
    private static List<Object> refusedTogether(Runnable one, Runnable other) throws Exception {
        ExecutorService staff = Executors.newFixedThreadPool(2);
        try (Connection tenant = DATABASE.connect(); Statement statement = tenant.createStatement()) {
            tenant.setAutoCommit(false);
            statement.execute("SELECT id FROM sys_tenant WHERE id = 1 FOR NO KEY UPDATE");
            List<Future<?>> both = List.of(staff.submit(one), staff.submit(other));
            DATABASE.awaitSessionsWaitingForALock(2);
            tenant.commit();
            List<Object> refusals = new ArrayList<>();
            for (Future<?> call : both) {
                try {
                    call.get(20, TimeUnit.SECONDS);
                } catch (ExecutionException refused) {
                    refusals.add(assertInstanceOf(TenantMemberException.class, refused.getCause()).code());
                }
            }
            return refusals;
        } finally {
            staff.shutdownNow();
        }
    }

    private static String ownersInUse() throws SQLException {
        return row("SELECT count(*) FROM sys_tenant_member WHERE tenant_id = 1 AND member_type = 'OWNER' "
            + "AND status = 'ACTIVE'");
    }

    private void changeStatus(StaffCaller caller, long member, MemberStatus status) {
        new TransactionTemplateUnitOfWork(transactions).required(() -> {
            service.changeStatus(caller, member, status);
            return null;
        });
    }

    private static String roleStatusAndVersion(long member) throws SQLException {
        return row("SELECT concat_ws(' ', member_type, status, authz_version) FROM sys_tenant_member WHERE id = "
            + member);
    }

    private void changeRole(StaffCaller caller, long member, TenantMemberType role) {
        new TransactionTemplateUnitOfWork(transactions).required(() -> {
            service.changeRole(caller, member, role);
            return null;
        });
    }

    private static void assertRefused(Code code, Executable call) {
        assertEquals(code, assertThrows(TenantMemberException.class, call).code());
    }

    private static String roleAndVersion(long member) throws SQLException {
        return row("SELECT member_type || ' ' || authz_version FROM sys_tenant_member WHERE id = " + member);
    }

    private static String audited() throws SQLException {
        return row("SELECT concat_ws(' ', action, 'by', actor_ref_id, resource_type, resource_id, context) "
            + "FROM biz_tenant_audit_log");
    }

    private static String row(String sql) throws SQLException {
        return DATABASE.query(sql);
    }

    private Page<TenantMemberView> list(AccessScope scope, long caller, int page, int size) {
        return service.list(ACME, scope, caller, new PageRequest(page, size, List.of()));
    }

    private static List<String> lines(Page<TenantMemberView> page) {
        return page.items().stream().map(member -> member.memberId() + " " + member.email() + " "
            + member.memberType() + " " + member.status()).toList();
    }
}
