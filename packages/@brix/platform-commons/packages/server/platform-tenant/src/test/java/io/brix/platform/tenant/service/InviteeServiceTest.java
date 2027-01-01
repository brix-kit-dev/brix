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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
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
import io.brix.platform.tenant.enums.InvitationInviterType;
import io.brix.platform.tenant.repository.BizUserProfileRepository;
import io.brix.platform.tenant.repository.InstallationQuotaRepository;
import io.brix.platform.tenant.repository.TenantAuditLogRepository;
import io.brix.platform.tenant.repository.TenantInvitationRepository;
import io.brix.platform.tenant.repository.TenantMemberRepository;
import io.brix.platform.tenant.repository.TenantRepository;
import io.brix.platform.tenant.security.SecretHashing;
import io.brix.platform.tenant.support.TenantDatabaseTest;
import io.brix.platform.tenant.support.TransactionTemplateUnitOfWork;
import io.runtime.sdk.capability.EventBusCapability;
import io.runtime.sdk.capability.FirstOwnerInviteeIdentitySetupCapability;
import io.runtime.sdk.capability.NotificationException;
import io.runtime.sdk.capability.NotificationRequest;
import io.runtime.sdk.capability.NotificationTemplateKeys;

/**
 * The invitations of somebody who has just set up their account (multi-tenant §5.7, §6.4): the mail with the link had
 * to wait for that, and goes out now, whoever has invited them and into however many tenants.
 */
@EnabledIfEnvironmentVariable(named = "BRIX_P0_POSTGRES_URL", matches = "jdbc:postgresql:.+")
class InviteeServiceTest extends TenantDatabaseTest {

    private static final String PAGE = "https://id.example.test/auth/invitation";
    private static final long INVITEE = 500;
    private static final String ADDRESS = "new@example.test";

    @Autowired
    private TenantInvitationRepository invitations;

    @Autowired
    private TenantRepository tenants;

    @Autowired
    private TenantMemberRepository members;

    @Autowired
    private InstallationQuotaRepository quotas;

    @Autowired
    private BizUserProfileRepository profiles;

    @Autowired
    private TenantAuditLogRepository audits;

    @Autowired
    private PlatformTransactionManager transactions;

    private final FirstOwnerInviteeIdentitySetupCapability identities =
        mock(FirstOwnerInviteeIdentitySetupCapability.class);
    private final List<NotificationRequest> mails = new CopyOnWriteArrayList<>();
    private int mailServerDownAfter = Integer.MAX_VALUE;
    private InviteeService service;

    /** Two tenants in use, the first with a tab in its name, and a third that waits for its first owner. */
    @BeforeEach
    void threeTenants() throws SQLException {
        when(identities.requireActiveIdentityEmail(INVITEE)).thenReturn(ADDRESS);
        FirstOwnerInvitationService firstOwners = new FirstOwnerInvitationService(invitations, tenants, members,
            identities, quotas, profiles, mock(EventBusCapability.class), audits, Optional.of(this::mail),
            new SnowflakeIdGenerator(7), new ObjectMapper(), PAGE);
        service = new InviteeServiceImpl(invitations, tenants, identities, firstOwners, Optional.of(this::mail), PAGE);
        DATABASE.execute("""
            TRUNCATE sys_tenant CASCADE;
            INSERT INTO sys_tenant (id, code, name) VALUES (1, 'acme', E'Acme\\tClinic'), (2, 'other', 'Other'),
                (3, 'third', 'Third');
            INSERT INTO sys_tenant_member (id, tenant_id, identity_id, context_id, member_type, status) VALUES
                (101, 1, 11, gen_random_uuid(), 'OWNER', 'ACTIVE'),
                (201, 2, 21, gen_random_uuid(), 'OWNER', 'ACTIVE');
            UPDATE sys_tenant SET status = 'ACTIVE' WHERE id = 1;
            UPDATE sys_tenant SET status = 'TRIAL' WHERE id = 2;
            """);
    }

    private void mail(NotificationRequest request) {
        if (mails.size() >= mailServerDownAfter) {
            throw new NotificationException(NotificationException.Code.DELIVERY_FAILED, Map.of());
        }
        mails.add(request);
    }

    @Test
    void theLinkOfEachTenantThatHasInvitedThemGoesOut() throws SQLException {
        memberInvitation(10, 1, ADDRESS);
        firstOwnerInvitation(11, 3, ADDRESS);
        memberInvitation(12, 2, ADDRESS);
        memberInvitation(13, 1, "somebody.else@example.test");
        String ofSomebodyElse = stateOf(13);

        afterTheSetup();

        assertEquals(List.of(
                ADDRESS + " 1 " + NotificationTemplateKeys.TENANT_MEMBER_INVITATION + " Acme Clinic 7",
                ADDRESS + " 3 " + NotificationTemplateKeys.TENANT_OWNER_INVITATION_INITIAL + " null null",
                ADDRESS + " 2 " + NotificationTemplateKeys.TENANT_MEMBER_INVITATION + " Other 7"),
            mails.stream().map(mail -> mail.recipientEmail() + " " + mail.tenantId() + " " + mail.templateKey() + " "
                + mail.variables().get("tenantName") + " " + mail.variables().get("days")).toList());
        List<Integer> hours = List.of(7 * 24, 24, 7 * 24);
        for (int sent = 0; sent < 3; sent++) {
            assertEquals("PENDING " + hash(mails.get(sent)) + " " + hours.get(sent), row("""
                SELECT concat_ws(' ', status, token_hash,
                    round(extract(epoch FROM expires_at - clock_timestamp()) / 3600)::int)
                  FROM sys_tenant_invitation WHERE id = """ + (10 + sent)), "a new token, and its whole time");
        }
        assertEquals(ofSomebodyElse, stateOf(13));
    }

    /** An invitation that nobody can accept does not hold up the others, nor does any come back to life. */
    @Test
    void whatIsOverIsLeftAlone() throws SQLException {
        memberInvitation(10, 1, ADDRESS);
        DATABASE.execute("UPDATE sys_tenant_invitation SET status = 'REVOKED'");
        memberInvitation(11, 1, ADDRESS);
        DATABASE.execute("UPDATE sys_tenant_invitation SET status = 'ACCEPTED' WHERE id = 11");
        memberInvitation(12, 1, ADDRESS);
        DATABASE.execute("UPDATE sys_tenant_invitation SET expires_at = now() - interval '1 second' WHERE id = 12");
        DATABASE.execute("""
            INSERT INTO sys_tenant (id, code, name) VALUES (4, 'closed', 'Closed'), (5, 'taken', 'Taken'),
                (6, 'late', 'Late');
            INSERT INTO sys_tenant_member (id, tenant_id, identity_id, context_id, member_type, status) VALUES
                (401, 4, 41, gen_random_uuid(), 'OWNER', 'ACTIVE'), (501, 5, 51, gen_random_uuid(), 'OWNER', 'ACTIVE');
            UPDATE sys_tenant SET status = 'DISABLED' WHERE id = 4;
            UPDATE sys_tenant SET status = 'ACTIVE' WHERE id = 5;
            """);
        memberInvitation(13, 4, ADDRESS);
        firstOwnerInvitation(14, 5, ADDRESS);
        // Their own link to the setup had run out with it: another tenant's invitation brought them a later one.
        firstOwnerInvitation(16, 6, ADDRESS);
        DATABASE.execute("UPDATE sys_tenant_invitation SET expires_at = now() - interval '1 second' WHERE id = 16");
        memberInvitation(15, 2, ADDRESS);
        String before = rowsBut(15);

        afterTheSetup();

        assertEquals(List.of(2L), mails.stream().map(NotificationRequest::tenantId).toList());
        assertEquals(before, rowsBut(15));
        assertEquals("PENDING", row("SELECT status FROM sys_tenant_invitation WHERE id = 15"));
    }

    /** The staff takes an invitation back while the delivery is on its way: no mail brings it back to life. */
    @Test
    void whatIsTakenBackAtThatMomentIsNotSent() throws Exception {
        memberInvitation(10, 1, ADDRESS);

        ExecutorService delivery = Executors.newSingleThreadExecutor();
        try (Connection revoking = DATABASE.connect(); Statement statement = revoking.createStatement()) {
            revoking.setAutoCommit(false);
            statement.execute("UPDATE sys_tenant_invitation SET status = 'REVOKED' WHERE id = 10");
            Future<?> sent = delivery.submit(this::afterTheSetup);
            DATABASE.awaitSessionsWaitingForALock(1);
            revoking.commit();
            sent.get(20, TimeUnit.SECONDS);
        } finally {
            delivery.shutdownNow();
        }

        assertEquals(List.of(), mails);
        assertEquals("REVOKED hash-10", row("SELECT concat_ws(' ', status, token_hash) FROM sys_tenant_invitation"));
    }

    /** The runtime delivers the fact again; until then the earlier link, which nobody has, stays as it was. */
    @Test
    void withoutTheMailNothingHasChanged() throws SQLException {
        memberInvitation(10, 1, ADDRESS);
        memberInvitation(11, 2, ADDRESS);
        String before = stateOf(10) + stateOf(11);

        for (int mailsUntilThen : List.of(0, 1)) {
            mailServerDownAfter = mailsUntilThen;
            assertThrows(NotificationException.class, this::afterTheSetup);
            assertEquals(before, stateOf(10) + stateOf(11));
        }

        mails.clear();
        mailServerDownAfter = Integer.MAX_VALUE;
        afterTheSetup();
        assertEquals(2, mails.size());
    }

    private void afterTheSetup() {
        // As the runtime opens one around every handler.
        new TransactionTemplateUnitOfWork(transactions).required(() -> {
            service.sendPendingAfterSetup(INVITEE);
            return null;
        });
    }

    private static void memberInvitation(long id, long tenant, String email) throws SQLException {
        DATABASE.execute("""
            INSERT INTO sys_tenant_invitation (id, tenant_id, invitation_purpose, inviter_type, invited_by_member_id,
                target_role, invitee_email, token_hash, expires_at)
            VALUES (%1$d, %2$d, 'TENANT_MEMBER', 'TENANT_MEMBER', %2$d01, 'MEMBER', '%3$s', 'hash-%1$d',
                now() + interval '1 day')
            """.formatted(id, tenant, email));
    }

    private static void firstOwnerInvitation(long id, long tenant, String email) throws SQLException {
        DATABASE.execute("""
            INSERT INTO sys_tenant_invitation (id, tenant_id, invitation_purpose, inviter_type, platform_operator_ref,
                target_role, invitee_email, token_hash, expires_at)
            VALUES (%1$d, %2$d, 'FIRST_OWNER', '%4$s', 'platform-identity:9', 'OWNER', '%3$s', 'hash-%1$d',
                now() + interval '1 hour')
            """.formatted(id, tenant, email, InvitationInviterType.PLATFORM_ADMIN));
    }

    private static String hash(NotificationRequest mail) {
        String link = mail.variables().get("inviteUrl");
        assertTrue(link.startsWith(PAGE + "#token="), link);
        return SecretHashing.sha256Base64Url(link.substring((PAGE + "#token=").length()));
    }

    private static String stateOf(long invitation) throws SQLException {
        return row("SELECT i::text FROM sys_tenant_invitation i WHERE id = " + invitation);
    }

    private static String rowsBut(long invitation) throws SQLException {
        return row("SELECT string_agg(i::text, '; ' ORDER BY id) FROM sys_tenant_invitation i WHERE id <> " + invitation);
    }

    private static String row(String sql) throws SQLException {
        return DATABASE.query(sql);
    }
}
