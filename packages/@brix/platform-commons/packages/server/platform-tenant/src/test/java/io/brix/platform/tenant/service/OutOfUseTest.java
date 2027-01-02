/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.tenant.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;

import io.brix.platform.tenant.core.SnowflakeIdGenerator;
import io.brix.platform.tenant.enums.InvitationInviterType;
import io.brix.platform.tenant.enums.InvitationStatus;
import io.brix.platform.tenant.enums.MemberStatus;
import io.brix.platform.tenant.enums.PrincipalStatus;
import io.brix.platform.tenant.enums.TenantStatus;
import io.brix.platform.tenant.repository.TenantAuditLogRepository;
import io.brix.platform.tenant.repository.TenantInvitationRepository;
import io.brix.platform.tenant.repository.TenantMemberRepository;
import io.brix.platform.tenant.repository.TenantPrincipalRepository;
import io.brix.platform.tenant.repository.TenantRepository;
import io.brix.platform.tenant.security.SecretHashing;
import io.brix.platform.tenant.support.TenantDatabaseTest;
import io.brix.platform.tenant.support.TenantPostgres;
import io.brix.platform.tenant.support.TransactionTemplateUnitOfWork;
import io.runtime.sdk.capability.TenantAccessCapability.DiscoveryContext;
import io.runtime.sdk.capability.TenantAccessCapability.InvitationKind;
import io.runtime.sdk.capability.TenantAccessCapability.PendingInvitationRecord;

/**
 * A member or a tenant out of use gets in nowhere, as soon as the status is committed, and nobody else notices: every
 * status that the database allows is one that the code knows, so a row with it is read like any other (multi-tenant
 * §1.2, §5.2, §8.1). Tested are the lookups, which the login, the renewal of a session and the check of every token ask
 * each time.
 *
 * <p>The statuses are set in the tables that the owner's own migrations make, so this runs only when
 * {@code BRIX_P0_POSTGRES_URL} names a throwaway PostgreSQL database, as it does in CI.</p>
 */
@EnabledIfEnvironmentVariable(named = "BRIX_P0_POSTGRES_URL", matches = "jdbc:postgresql:.+")
class OutOfUseTest extends TenantDatabaseTest {

    private static final long ACME = 1;
    private static final long OTHER = 2;
    /** Three identities, each of them in both tenants. */
    private static final long OWNER = 11;
    private static final long MEMBER = 12;
    private static final long CUSTOMER = 13;

    private static final Set<String> IN_USE = Set.of("ACTIVE", "TRIAL");

    @Autowired
    private TenantRepository tenants;

    @Autowired
    private TenantMemberRepository members;

    @Autowired
    private TenantPrincipalRepository principals;

    @Autowired
    private TenantInvitationRepository invitations;

    @Autowired
    private TenantAuditLogRepository audits;

    @Autowired
    private PlatformTransactionManager transactions;

    private TenantAccessCapabilityImpl lookups;

    @BeforeEach
    void twoTenantsInUse() throws SQLException {
        lookups = new TenantAccessCapabilityImpl(
            members, principals, tenants, invitations, audits, new SnowflakeIdGenerator(7),
            new TransactionTemplateUnitOfWork(transactions));
        DATABASE.execute("TRUNCATE sys_tenant CASCADE;" + tenantInUse(ACME) + tenantInUse(OTHER));
    }

    private static String tenantInUse(long tenant) {
        return """
            INSERT INTO sys_tenant (id, code, name) VALUES (%1$d, 't%1$d', 'Tenant %1$d');
            INSERT INTO sys_tenant_member (id, tenant_id, identity_id, context_id, member_type) VALUES
                (%1$d11, %1$d, 11, '%2$s', 'OWNER'), (%1$d12, %1$d, 12, '%3$s', 'MEMBER');
            INSERT INTO sys_tenant_principal (id, tenant_id, identity_id, context_id, principal_type) VALUES
                (%1$d13, %1$d, 13, '%4$s', 'CUSTOMER');
            UPDATE sys_tenant SET status = 'ACTIVE' WHERE id = %1$d;
            """.formatted(tenant, context(tenant, OWNER), context(tenant, MEMBER), context(tenant, CUSTOMER));
    }

    private static String context(long tenant, long identity) {
        return "00000000-0000-4000-8000-%010d%02d".formatted(tenant, identity);
    }

    @Test
    void aMemberOutOfUseGetsInNowhereAndNobodyElseNotices() throws SQLException {
        for (String status : allowed("chk_member_status")) {
            DATABASE.execute("UPDATE sys_tenant_member SET status = '%s' WHERE id = 112".formatted(status));

            assertEquals(status.equals("ACTIVE") ? "got in" : "stayed out", entered(MEMBER, ACME), status);
            assertEquals(status, members.findByIdAndTenantId(112L, ACME).orElseThrow().getStatus().name());
            assertEquals("got in", entered(OWNER, ACME), "the owner, beside a member who is " + status);
            assertEquals("got in", entered(MEMBER, OTHER), "another tenant of somebody who is " + status + " here");
        }
        DATABASE.execute("UPDATE sys_tenant_member SET status = 'ACTIVE' WHERE id = 112");
        assertEquals("got in", entered(MEMBER, ACME));
    }

    /**
     * Identity-auth BRX-IA-AUDIT-001, multi-tenant §10.1: who confirmed who they are, in the audit of the tenant that
     * they are signed in to. A confirmation of somebody who gets in no more is none.
     */
    @Test
    void whoConfirmsWhoTheyAreIsOnRecordInTheirTenantWhileTheyGetIn() throws SQLException {
        assertEquals(lookups.findMembership(MEMBER, ACME), lookups.recordReverification(MEMBER, ACME));

        String records = "SELECT string_agg(concat_ws(' ', tenant_id, actor_ref_id, action, resource_type, resource_id,"
            + " success, context), ';') FROM biz_tenant_audit_log";
        assertEquals("1 112 MEMBER_REVERIFIED TENANT_MEMBER 112 t", DATABASE.query(records));

        DATABASE.execute("UPDATE sys_tenant_member SET status = 'DISABLED' WHERE id = 112;"
            + " UPDATE sys_tenant SET status = 'DISABLED' WHERE id = 2");
        assertEquals(Optional.empty(), lookups.recordReverification(MEMBER, ACME), "a member out of use");
        assertEquals(Optional.empty(), lookups.recordReverification(MEMBER, OTHER), "a tenant out of use");
        assertEquals(Optional.empty(), lookups.recordReverification(CUSTOMER, ACME), "nobody of the staff");
        assertEquals("1 112 MEMBER_REVERIFIED TENANT_MEMBER 112 t", DATABASE.query(records));
    }

    @Test
    void aCustomerOrAnInvitationOutOfUseCanStillBeRead() throws SQLException {
        for (String status : allowed("chk_principal_status")) {
            DATABASE.execute("UPDATE sys_tenant_principal SET status = '%s' WHERE id = 113".formatted(status));
            assertEquals(status, principals.findByIdAndTenantId(113L, ACME).orElseThrow().getStatus().name());
            assertEquals(status.equals("ACTIVE") ? "got in" : "stayed out", enteredAsCustomer(ACME), status);
        }
        DATABASE.execute("""
            INSERT INTO sys_tenant_invitation
                (id, tenant_id, platform_operator_ref, invitee_email, token_hash, expires_at)
            VALUES (9, 1, 'operator-1', 'new@example.com', 'hash', now())""");
        for (String status : allowed("chk_invite_status")) {
            DATABASE.execute("UPDATE sys_tenant_invitation SET status = '%s' WHERE id = 9".formatted(status));
            assertEquals(status, invitations.findById(9L).orElseThrow().getStatus().name());
        }
    }

    @Test
    void nobodyGetsIntoATenantOutOfUseUntilItIsBackInUse() throws SQLException {
        for (String status : allowed("chk_tenant_status")) {
            DATABASE.execute("UPDATE sys_tenant SET status = '%s' WHERE id = %d".formatted(status, ACME));

            String expected = IN_USE.contains(status) ? "got in" : "stayed out";
            assertEquals(expected, entered(OWNER, ACME), status);
            assertEquals(expected, entered(MEMBER, ACME), status);
            assertEquals(expected, enteredAsCustomer(ACME), status);
            assertEquals("got in", entered(OWNER, OTHER), "another tenant, beside one that is " + status);
            assertEquals("got in", enteredAsCustomer(OTHER), "another tenant, beside one that is " + status);
            assertEquals(status, tenants.findById(ACME).orElseThrow().getStatus().name());
        }
        DATABASE.execute("UPDATE sys_tenant SET status = 'ACTIVE' WHERE id = " + ACME);
        assertEquals("got in", entered(MEMBER, ACME));
    }

    /** Multi-tenant §6.4: a first owner is let into a tenant that waits for them, a later member into one in use. */
    @Test
    void aLinkIsShownWhileItsTenantTakesTheInviteeIn() throws SQLException {
        DATABASE.execute("""
            INSERT INTO sys_tenant (id, code, name) VALUES (3, 'waiting', 'Waiting');
            INSERT INTO sys_tenant_invitation (id, tenant_id, invitation_purpose, inviter_type, platform_operator_ref,
                invited_by_member_id, target_role, invitee_email, token_hash, expires_at) VALUES
                (51, 3, 'FIRST_OWNER', '%1$s', 'platform-identity:9', NULL, 'OWNER', 'first@example.test', '%2$s',
                    now() + interval '1 day'),
                (52, 1, 'TENANT_MEMBER', 'TENANT_MEMBER', NULL, (SELECT min(id) FROM sys_tenant_member
                    WHERE tenant_id = 1), 'MEMBER', 'later@example.test', '%3$s', now() + interval '1 day');
            """.formatted(InvitationInviterType.PLATFORM_ADMIN, SecretHashing.sha256Base64Url("first"),
                SecretHashing.sha256Base64Url("later")));
        PendingInvitationRecord first = new PendingInvitationRecord(3L, "Waiting", "first@example.test",
            InvitationKind.FIRST_OWNER);
        PendingInvitationRecord later = new PendingInvitationRecord(ACME, "Tenant 1", "later@example.test",
            InvitationKind.MEMBER);

        assertEquals(Optional.of(first), lookups.findPendingInvitation("first"));
        assertEquals(Optional.of(later), lookups.findPendingInvitation("later"));
        assertEquals(Optional.empty(), lookups.findPendingInvitation("unknown"));
        assertEquals(Optional.empty(), lookups.findPendingInvitation(" "));
        for (TenantStatus status : TenantStatus.values()) {
            // The tenant without an owner cannot be in use (guard_active_tenant_has_owner).
            DATABASE.execute("UPDATE sys_tenant SET status = '" + status + "' WHERE id = 1");
            assertEquals(status.isInUse() ? Optional.of(later) : Optional.empty(),
                lookups.findPendingInvitation("later"), status.name());
            if (!status.isInUse()) {
                DATABASE.execute("UPDATE sys_tenant SET status = '" + status + "' WHERE id = 3");
                assertEquals(status == TenantStatus.PENDING_ACTIVATION ? Optional.of(first) : Optional.empty(),
                    lookups.findPendingInvitation("first"), status.name());
            }
        }
        DATABASE.execute("UPDATE sys_tenant SET status = 'ACTIVE' WHERE id = 1;"
            + " UPDATE sys_tenant_invitation SET status = 'REVOKED' WHERE id = 52");
        assertEquals(Optional.empty(), lookups.findPendingInvitation("later"));
    }

    @Test
    void theDatabaseAllowsTheStatusesThatTheCodeKnows() throws SQLException {
        assertEquals(names(TenantStatus.values()), allowed("chk_tenant_status"));
        assertEquals(names(MemberStatus.values()), allowed("chk_member_status"));
        assertEquals(names(PrincipalStatus.values()), allowed("chk_principal_status"));
        assertEquals(names(InvitationStatus.values()), allowed("chk_invite_status"));
        SQLException refused = assertThrows(SQLException.class,
            () -> DATABASE.execute("UPDATE sys_tenant SET status = 'Disabled' WHERE id = " + ACME));
        assertTrue(refused.getMessage().contains("chk_tenant_status"), refused.getMessage());
    }

    /** Versions up to the sixth had other names for a tenant out of use, and the database took any. */
    @Test
    void theOlderNamesOfATenantOutOfUseAreReplaced() throws SQLException {
        TenantPostgres older = new TenantPostgres();
        older.migrate("6");
        try {
            older.execute("""
                INSERT INTO sys_tenant (id, code, name, status) VALUES
                    (1, 'a', 'A', 'SUSPENDED'), (2, 'b', 'B', 'TERMINATED'), (3, 'c', 'C', 'PENDING_ACTIVATION')""");

            older.migrate();

            assertEquals("DISABLED,DELETED,PENDING_ACTIVATION",
                older.query("SELECT string_agg(status, ',' ORDER BY id) FROM sys_tenant"));
        } finally {
            older.drop();
        }
    }

    /** Nobody can tell what such a tenant is, so the migration names it and waits for an operator who can. */
    @Test
    void aTenantWithAnyOtherNameStopsTheMigrationWhichNamesIt() throws SQLException {
        TenantPostgres older = new TenantPostgres();
        older.migrate("6");
        try {
            older.execute("""
                INSERT INTO sys_tenant (id, code, name, status) VALUES
                    (1, 'a', 'A', 'SUSPENDED'), (2, 'b', 'B', 'INACTIVE'), (3, 'c', 'C', 'Disabled')""");

            String refused = assertThrows(FlywayException.class, older::migrate).getMessage();

            assertTrue(refused.contains("sys_tenant has 2 rows"), refused);
            assertTrue(refused.contains("2 'INACTIVE', 3 'Disabled'"), refused);
            assertEquals("SUSPENDED,INACTIVE,Disabled",
                older.query("SELECT string_agg(status, ',' ORDER BY id) FROM sys_tenant"));

            older.execute("UPDATE sys_tenant SET status = 'DISABLED' WHERE id IN (2, 3)");
            older.migrate();
            assertEquals("DISABLED,DISABLED,DISABLED",
                older.query("SELECT string_agg(status, ',' ORDER BY id) FROM sys_tenant"));
        } finally {
            older.drop();
        }
    }

    /** Whether the identity gets into the tenant: at the login, and by the context of a session it has. */
    private String entered(long identity, long tenant) {
        DiscoveryContext login = new DiscoveryContext("198.51.100.7", DiscoveryContext.Purpose.LOGIN, "hosted-login");
        return answer(
            lookups.getActiveMemberships(identity, login).stream().anyMatch(found -> found.tenantId() == tenant),
            lookups.findMembership(identity, tenant).isPresent(),
            lookups.findMembershipByContext(tenant, context(tenant, identity)).isPresent());
    }

    private String enteredAsCustomer(long tenant) {
        return answer(lookups.findPrincipalshipByContext(tenant, context(tenant, CUSTOMER)).isPresent());
    }

    private static String answer(Boolean... lookups) {
        Set<Boolean> answers = Set.copyOf(List.of(lookups));
        return answers.size() > 1 ? "the lookups differ: " + Arrays.toString(lookups)
            : answers.contains(true) ? "got in" : "stayed out";
    }

    /** The names that a CHECK of the database lists. */
    private static Set<String> allowed(String constraint) throws SQLException {
        String definition = Optional.ofNullable(DATABASE.query("SELECT max(pg_get_constraintdef(oid)) FROM pg_constraint"
            + " WHERE conname = '" + constraint + "' AND connamespace = current_schema()::regnamespace")).orElse("");
        Set<String> names = new TreeSet<>();
        for (Matcher name = Pattern.compile("'([^']+)'").matcher(definition); name.find(); ) {
            names.add(name.group(1));
        }
        assertTrue(!names.isEmpty(), "the database has no " + constraint);
        return names;
    }

    private static Set<String> names(Enum<?>[] values) {
        Set<String> names = new TreeSet<>();
        for (Enum<?> value : values) {
            names.add(value.name());
        }
        return names;
    }
}
