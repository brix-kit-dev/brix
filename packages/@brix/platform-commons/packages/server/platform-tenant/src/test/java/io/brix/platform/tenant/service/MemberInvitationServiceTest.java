/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.tenant.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.function.Executable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import tools.jackson.databind.ObjectMapper;

import io.brix.platform.tenant.core.SnowflakeIdGenerator;
import io.brix.platform.tenant.enums.InvitationInviterType;
import io.brix.platform.tenant.enums.TenantMemberType;
import io.brix.platform.tenant.internal.TenantAdministrationException;
import io.brix.platform.tenant.repository.TenantAuditLogRepository;
import io.brix.platform.tenant.repository.TenantInvitationRepository;
import io.brix.platform.tenant.repository.TenantMemberRepository;
import io.brix.platform.tenant.repository.TenantRepository;
import io.brix.platform.tenant.security.SecretHashing;
import io.brix.platform.tenant.service.TenantMemberException.Code;
import io.brix.platform.tenant.support.TenantDatabaseTest;
import io.brix.platform.tenant.support.TenantPostgres;
import io.brix.platform.tenant.support.TransactionTemplateUnitOfWork;
import io.runtime.sdk.capability.FirstOwnerInviteeIdentitySetupCapability;
import io.runtime.sdk.capability.FirstOwnerInviteeIdentitySetupCapability.IdentitySetupException;
import io.runtime.sdk.capability.NotificationException;
import io.runtime.sdk.capability.NotificationRequest;
import io.runtime.sdk.capability.NotificationTemplateKeys;
import io.runtime.sdk.capability.PersistenceCapabilityException;
import io.runtime.sdk.page.Page;
import io.runtime.sdk.page.PageRequest;
import io.runtime.sdk.plugin.AccessScope;

/**
 * The invitations that a tenant's own staff sends (multi-tenant §5.5, §5.7, §9.8.2): who may send which, one in force
 * for an address, a link that is in the mail alone, and an audit record of every step.
 */
@EnabledIfEnvironmentVariable(named = "BRIX_P0_POSTGRES_URL", matches = "jdbc:postgresql:.+")
class MemberInvitationServiceTest extends TenantDatabaseTest {

    private static final String PAGE = "https://id.example.test/auth/invitation";
    private static final long ACME = 1;
    private static final StaffCaller OWNER = new StaffCaller(ACME, 101, TenantMemberType.OWNER, true);
    private static final StaffCaller ADMIN = new StaffCaller(ACME, 102, TenantMemberType.ADMIN, false);
    private static final StaffCaller OTHER_OWNER = new StaffCaller(2, 201, TenantMemberType.OWNER, true);

    @Autowired
    private TenantInvitationRepository invitations;

    @Autowired
    private TenantRepository tenants;

    @Autowired
    private TenantMemberRepository members;

    @Autowired
    private TenantAuditLogRepository audits;

    @Autowired
    private PlatformTransactionManager transactions;

    private final FirstOwnerInviteeIdentitySetupCapability identities =
        mock(FirstOwnerInviteeIdentitySetupCapability.class);
    private final List<NotificationRequest> mails = new CopyOnWriteArrayList<>();
    private boolean mailServerDown;
    private MemberInvitationService service;

    @BeforeEach
    void twoTenants() throws SQLException {
        when(identities.findIdentityId(anyString())).thenReturn(Optional.empty());
        service = new MemberInvitationServiceImpl(asTheHostGivesThem(invitations), tenants, members, audits, identities,
            Optional.of(this::mail), PAGE, new SnowflakeIdGenerator(7), new ObjectMapper());
        DATABASE.execute("""
            TRUNCATE sys_tenant CASCADE;
            INSERT INTO sys_tenant (id, code, name) VALUES (1, 'acme', 'Acme'), (2, 'other', 'Other');
            INSERT INTO sys_tenant_member (id, tenant_id, identity_id, context_id, member_type, status) VALUES
                (101, 1, 11, gen_random_uuid(), 'OWNER', 'ACTIVE'),
                (102, 1, 12, gen_random_uuid(), 'ADMIN', 'ACTIVE'),
                (103, 1, 13, gen_random_uuid(), 'MEMBER', 'ACTIVE'),
                (104, 1, 14, gen_random_uuid(), 'MEMBER', 'DISABLED'),
                (105, 1, 15, gen_random_uuid(), 'MEMBER', 'REVOKED'),
                (106, 1, 16, gen_random_uuid(), 'MEMBER', 'INVITED'),
                (201, 2, 21, gen_random_uuid(), 'OWNER', 'ACTIVE');
            """);
    }

    /** A plugin gets a violated constraint as the platform's own failure, not as Spring's. */
    private static TenantInvitationRepository asTheHostGivesThem(TenantInvitationRepository repository) {
        return (TenantInvitationRepository) Proxy.newProxyInstance(TenantInvitationRepository.class.getClassLoader(),
            new Class<?>[] {TenantInvitationRepository.class}, (proxy, method, arguments) -> {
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

    /** Like the managed mail: it goes out right before the commit, or prevents it. */
    private void mail(NotificationRequest request) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void beforeCommit(boolean readOnly) {
                if (mailServerDown) {
                    throw new NotificationException(NotificationException.Code.DELIVERY_FAILED, Map.of());
                }
                mails.add(request);
            }
        });
    }

    @Test
    void theLinkIsInTheMailAloneAndHoldsForSevenDays() throws SQLException {
        OffsetDateTime before = OffsetDateTime.now();

        MemberInvitationView sent = invite(ADMIN, "New.Person@Example.test", TenantMemberType.ADMIN);

        NotificationRequest mail = onlyMail();
        assertEquals("new.person@example.test", mail.recipientEmail());
        assertEquals(NotificationTemplateKeys.TENANT_MEMBER_INVITATION, mail.templateKey());
        assertEquals(ACME, mail.tenantId());
        String link = mail.variables().get("inviteUrl");
        assertEquals(Map.of("inviteUrl", link, "tenantName", "Acme", "days", "7"), mail.variables());
        assertTrue(link.startsWith(PAGE + "#token="), "a browser sends no fragment to a server");
        String token = tokenIn(mail);
        assertEquals("TENANT_MEMBER TENANT_MEMBER 102 ADMIN PENDING new.person@example.test " + hash(token),
            row("""
                SELECT concat_ws(' ', invitation_purpose, inviter_type, invited_by_member_id, target_role, status,
                    invitee_email, token_hash) FROM sys_tenant_invitation"""));

        assertEquals("new.person@example.test", sent.email());
        assertEquals(TenantMemberType.ADMIN, sent.role());
        assertFalse(sent.expired());
        assertFalse(sent.toString().contains(token) || sent.toString().contains(hash(token)), "nor its hash");
        Duration holds = Duration.between(before, sent.expiresAt());
        assertTrue(holds.compareTo(Duration.ofDays(7)) >= 0 && holds.compareTo(Duration.ofDays(7).plusMinutes(1)) < 0,
            holds.toString());
        assertEquals("MEMBER_INVITED by 102 TENANT_INVITATION " + sent.invitationId() + " {\"role\": \"ADMIN\"}",
            lastAudit());
    }

    @Test
    void onlyAnOwnerInvitesAnOwnerOrTouchesSuchAnInvitation() throws SQLException {
        assertRefused(Code.OWNER_ONLY, () -> invite(ADMIN, "next@example.test", TenantMemberType.OWNER));
        assertEquals("0", row("SELECT count(*) FROM sys_tenant_invitation"));
        long ofAnOwner = invite(OWNER, "next@example.test", TenantMemberType.OWNER).invitationId();
        String asSent = stateOf(ofAnOwner);

        assertRefused(Code.OWNER_ONLY, () -> resend(ADMIN, ofAnOwner));
        assertRefused(Code.OWNER_ONLY, () -> revoke(ADMIN, ofAnOwner));
        assertEquals(asSent, stateOf(ofAnOwner));
        assertEquals(1, mails.size());
        assertEquals("1", row("SELECT count(*) FROM biz_tenant_audit_log"));

        resend(OWNER, ofAnOwner);
        revoke(OWNER, ofAnOwner);
        assertEquals("REVOKED", row("SELECT status FROM sys_tenant_invitation"));

        long ofAnAdministrator = invite(OWNER, "admin@example.test", TenantMemberType.ADMIN).invitationId();
        resend(ADMIN, ofAnAdministrator);
        revoke(ADMIN, ofAnAdministrator);
    }

    /** It would end the owner's invitation, which an administrator may not touch. */
    @Test
    void onlyAnOwnerInvitesAnAddressThatAnOwnerWasToHaveOnceThatLinkHasRunOut() throws SQLException {
        long runOut = invite(OWNER, "next@example.test", TenantMemberType.OWNER).invitationId();
        runsOut(runOut);

        assertRefused(Code.OWNER_ONLY, () -> invite(ADMIN, "next@example.test", TenantMemberType.MEMBER));
        assertEquals("PENDING OWNER", statusAndRole(runOut));

        invite(OWNER, "next@example.test", TenantMemberType.MEMBER);
        assertEquals("EXPIRED OWNER", statusAndRole(runOut));
    }

    @Test
    void anAddressHasOneInvitationInForce() throws SQLException {
        long first = invite(OWNER, "one@example.test", TenantMemberType.MEMBER).invitationId();

        assertRefused(Code.MEMBER_INVITATION_EXISTS, () -> invite(ADMIN, "ONE@example.test", TenantMemberType.ADMIN));
        invite(OTHER_OWNER, "one@example.test", TenantMemberType.MEMBER);
        assertEquals(2, mails.size(), "another tenant's invitation is another matter");

        runsOut(first);
        long second = invite(ADMIN, "one@example.test", TenantMemberType.ADMIN).invitationId();
        assertEquals("EXPIRED MEMBER", statusAndRole(first));
        assertEquals("PENDING ADMIN", statusAndRole(second));
    }

    /** Both have found nobody invited before either writes: the database takes one, and the other is told so. */
    @Test
    void twoInvitationsOfAnAddressAtOnceLeaveOne() throws Exception {
        CyclicBarrier bothHaveLooked = new CyclicBarrier(2);
        when(identities.findIdentityId("both@example.test")).thenAnswer(call -> {
            bothHaveLooked.await(20, TimeUnit.SECONDS);
            return Optional.empty();
        });

        ExecutorService staff = Executors.newFixedThreadPool(2);
        try {
            Callable<MemberInvitationView> call = () -> invite(OWNER, "both@example.test", TenantMemberType.MEMBER);
            List<Future<MemberInvitationView>> both = List.of(staff.submit(call), staff.submit(call));
            int refused = 0;
            for (Future<MemberInvitationView> one : both) {
                try {
                    one.get(20, TimeUnit.SECONDS);
                } catch (ExecutionException second) {
                    assertEquals(Code.MEMBER_INVITATION_EXISTS,
                        assertInstanceOf(TenantMemberException.class, second.getCause()).code());
                    refused++;
                }
            }
            assertEquals(1, refused);
        } finally {
            staff.shutdownNow();
        }
        assertEquals(1, mails.size());
        assertEquals("1", row("SELECT count(*) FROM sys_tenant_invitation"));
    }

    /** Whoever comes second finds what the first has made of it: no mail brings a revoked invitation back to life. */
    @Test
    void sendingAgainWaitsForTheOneWhoIsTakingItBack() throws Exception {
        long sent = invite(OWNER, "both@example.test", TenantMemberType.MEMBER).invitationId();
        mails.clear();

        ExecutorService staff = Executors.newSingleThreadExecutor();
        try (Connection revoking = DATABASE.connect(); Statement statement = revoking.createStatement()) {
            revoking.setAutoCommit(false);
            statement.execute("UPDATE sys_tenant_invitation SET status = 'REVOKED' WHERE id = " + sent);
            Future<MemberInvitationView> again = staff.submit(() -> resend(ADMIN, sent));
            DATABASE.awaitSessionsWaitingForALock(1);
            revoking.commit();
            ExecutionException refused = assertThrows(ExecutionException.class, () -> again.get(20, TimeUnit.SECONDS));
            assertEquals(Code.MEMBER_INVITATION_NOT_PENDING,
                assertInstanceOf(TenantMemberException.class, refused.getCause()).code());
        } finally {
            staff.shutdownNow();
        }
        assertEquals(List.of(), mails);
        assertEquals("REVOKED MEMBER", statusAndRole(sent));
    }

    /** Root BRX-RS-ERROR-017: what cannot be sent is not made, and what was there stays as it was. */
    @Test
    void withoutTheMailNothingHasHappened() throws SQLException {
        long sent = invite(OWNER, "first@example.test", TenantMemberType.MEMBER).invitationId();
        String asSent = stateOf(sent);

        mailServerDown = true;
        assertThrows(NotificationException.class, () -> invite(OWNER, "second@example.test", TenantMemberType.MEMBER));
        assertThrows(NotificationException.class, () -> resend(OWNER, sent));

        assertEquals("1", row("SELECT count(*) FROM sys_tenant_invitation"));
        assertEquals(asSent, stateOf(sent));
        assertEquals("1", row("SELECT count(*) FROM biz_tenant_audit_log"));
    }

    /** A name pasted from a table has a tab in it, and no mail takes one. */
    @Test
    void theMailNamesATenantWhateverIsBetweenTheWordsOfItsName() throws SQLException {
        DATABASE.execute("UPDATE sys_tenant SET name = E'Acme\\tClinic\\r\\nShanghai' WHERE id = " + ACME);

        invite(OWNER, "new@example.test", TenantMemberType.MEMBER);

        assertEquals("Acme Clinic Shanghai", onlyMail().variables().get("tenantName"));
    }

    @Test
    void whoPrintsATokenSeesNoneOfIt() {
        InvitationMail.Token token = InvitationMail.newToken();

        assertFalse(token.toString().contains(token.raw()) || token.toString().contains(token.hash()));
    }

    /** Somebody of this tenant is on the list of its members anyway. Of anybody else the answer says nothing. */
    @Test
    void whoIsInTheTenantIsNamedAtOnceAndNobodyElseIs() {
        for (long identity : List.of(13L, 14L, 15L, 16L)) {
            when(identities.findIdentityId(identity + "@example.test")).thenReturn(Optional.of(identity));
            assertRefused(Code.ALREADY_MEMBER,
                () -> invite(OWNER, identity + "@EXAMPLE.test", TenantMemberType.MEMBER), "whatever their status");
        }
        assertEquals(List.of(), mails);

        when(identities.findIdentityId("elsewhere@example.test")).thenReturn(Optional.of(21L));
        MemberInvitationView hasAnAccount = invite(OWNER, "elsewhere@example.test", TenantMemberType.MEMBER);
        MemberInvitationView hasNone = invite(OWNER, "nobody@example.test", TenantMemberType.MEMBER);
        assertEquals(withoutWhoAndWhen(hasNone), withoutWhoAndWhen(hasAnAccount));
        assertEquals(List.of(NotificationTemplateKeys.TENANT_MEMBER_INVITATION,
                NotificationTemplateKeys.TENANT_MEMBER_INVITATION),
            mails.stream().map(NotificationRequest::templateKey).toList());
    }

    /**
     * Identity-auth BRX-IA-ONBOARD-002: whoever cannot sign in yet gets the link to set that up, and the invitation's
     * once they have ({@link InviteeServiceTest}). Whoever invites them sees no difference.
     */
    @Test
    void whoCannotSignInYetIsSentTheSetupFirst() throws SQLException {
        when(identities.sendMemberSetupIfRequired(ACME, "Acme", "new@example.test")).thenReturn(true);

        MemberInvitationView waits = invite(OWNER, "New@example.test", TenantMemberType.MEMBER);

        assertEquals(List.of(), mails);
        assertEquals("PENDING MEMBER", statusAndRole(waits.invitationId()));
        assertEquals("MEMBER_INVITED by 101 TENANT_INVITATION " + waits.invitationId() + " {\"role\": \"MEMBER\"}",
            lastAudit());
        MemberInvitationView goesOut = invite(OWNER, "other@example.test", TenantMemberType.MEMBER);
        assertEquals(withoutWhoAndWhen(goesOut), withoutWhoAndWhen(waits));
        assertEquals("other@example.test", onlyMail().recipientEmail());

        mails.clear();
        resend(ADMIN, waits.invitationId());
        verify(identities, times(2)).sendMemberSetupIfRequired(ACME, "Acme", "new@example.test");
        assertEquals(List.of(), mails);
    }

    /** The answer would tell of an account. Whoever opens the link learns that they cannot join. */
    @Test
    void whoMayNotJoinIsInvitedLikeAnybodyElse() {
        MemberInvitationView anybody = invite(OWNER, "anybody@example.test", TenantMemberType.MEMBER);
        for (IdentitySetupException.Code refused : List.of(IdentitySetupException.Code.INVITEE_ACCOUNT_CLOSED,
                IdentitySetupException.Code.INVITEE_ADMINISTERS_PLATFORM)) {
            mails.clear();
            String address = refused.name().toLowerCase(Locale.ROOT) + "@example.test";
            when(identities.sendMemberSetupIfRequired(ACME, "Acme", address))
                .thenThrow(new IdentitySetupException(refused));

            MemberInvitationView sent = invite(OWNER, address, TenantMemberType.MEMBER);

            assertEquals(withoutWhoAndWhen(anybody), withoutWhoAndWhen(sent));
            assertEquals(address, onlyMail().recipientEmail());
        }
    }

    /** What only the operators put right is no matter of the invitee's. */
    @Test
    void aHostThatCannotSendTheSetupSaysWhatIsMissing() throws SQLException {
        for (var missing : Map.of(
                IdentitySetupException.Code.NOTIFICATION_PROVIDER_MISSING,
                TenantAdministrationException.Code.NOTIFICATION_PROVIDER_MISSING,
                IdentitySetupException.Code.BASE_URL_NOT_CONFIGURED,
                TenantAdministrationException.Code.FIRST_OWNER_SETUP_BASE_URL_NOT_CONFIGURED,
                IdentitySetupException.Code.BASE_URL_INVALID,
                TenantAdministrationException.Code.FIRST_OWNER_SETUP_BASE_URL_INVALID).entrySet()) {
            doThrow(new IdentitySetupException(missing.getKey())).when(identities)
                .sendMemberSetupIfRequired(ACME, "Acme", "new@example.test");

            assertEquals(missing.getValue(), assertThrows(TenantAdministrationException.class,
                () -> invite(OWNER, "new@example.test", TenantMemberType.MEMBER)).code());
        }
        assertEquals("0", row("SELECT count(*) FROM sys_tenant_invitation"));
        assertEquals(List.of(), mails);
    }

    @Test
    void sendingAgainMakesTheEarlierLinkWorthless() throws SQLException {
        MemberInvitationView sent = invite(OWNER, "slow@example.test", TenantMemberType.MEMBER);
        String earlier = tokenIn(onlyMail());
        DATABASE.execute("UPDATE sys_tenant_invitation SET expires_at = now() - interval '1 second'");
        assertTrue(open(ACME, AccessScope.TENANT, 1, 20).items().get(0).expired());
        mails.clear();

        MemberInvitationView again = resend(ADMIN, sent.invitationId());

        assertEquals(sent.invitationId(), again.invitationId());
        assertFalse(again.expired());
        assertEquals("slow@example.test", onlyMail().recipientEmail());
        String now = tokenIn(onlyMail());
        assertEquals("PENDING " + hash(now),
            row("SELECT concat_ws(' ', status, token_hash) FROM sys_tenant_invitation"));
        assertFalse(now.equals(earlier));
        assertEquals("MEMBER_INVITATION_RESENT by 102 TENANT_INVITATION " + sent.invitationId()
            + " {\"role\": \"MEMBER\"}", lastAudit());
    }

    @Test
    void aRevokedInvitationIsOverAndTheAddressFree() throws SQLException {
        long revoked = invite(OWNER, "wrong@example.test", TenantMemberType.MEMBER).invitationId();

        revoke(ADMIN, revoked);

        assertEquals("REVOKED t",
            row("SELECT concat_ws(' ', status, revoked_at IS NOT NULL) FROM sys_tenant_invitation"));
        assertEquals("MEMBER_INVITATION_REVOKED by 102 TENANT_INVITATION " + revoked + " {\"role\": \"MEMBER\"}",
            lastAudit());
        assertRefused(Code.MEMBER_INVITATION_NOT_PENDING, () -> revoke(OWNER, revoked));
        assertRefused(Code.MEMBER_INVITATION_NOT_PENDING, () -> resend(OWNER, revoked));
        assertEquals(1, mails.size());
        invite(OWNER, "wrong@example.test", TenantMemberType.MEMBER);
    }

    @Test
    void nobodyReachesAnInvitationOfAnotherTenantOrOfTheFirstOwner() throws SQLException {
        long elsewhere = invite(OTHER_OWNER, "theirs@example.test", TenantMemberType.MEMBER).invitationId();
        DATABASE.execute(
            firstOwnerInvitation(900, InvitationInviterType.PLATFORM_ADMIN, TenantMemberType.OWNER));

        for (long notTheirs : List.of(elsewhere, 900L, 404L)) {
            String before = stateOf(notTheirs);
            assertRefused(Code.MEMBER_INVITATION_NOT_FOUND, () -> resend(OWNER, notTheirs));
            assertRefused(Code.MEMBER_INVITATION_NOT_FOUND, () -> revoke(OWNER, notTheirs));
            assertEquals(before, stateOf(notTheirs));
        }
    }

    @Test
    void theListHasWhatIsStillOpenInTheTenantTheNewestOnTop() throws SQLException {
        long old = invite(OWNER, "old@example.test", TenantMemberType.MEMBER).invitationId();
        long late = invite(OWNER, "late@example.test", TenantMemberType.OWNER).invitationId();
        long gone = invite(OWNER, "gone@example.test", TenantMemberType.MEMBER).invitationId();
        long in = invite(OWNER, "in@example.test", TenantMemberType.MEMBER).invitationId();
        revoke(OWNER, gone);
        invite(OTHER_OWNER, "theirs@example.test", TenantMemberType.MEMBER);
        DATABASE.execute("UPDATE sys_tenant_invitation SET expires_at = now() - interval '1 second' WHERE id = " + late
            + "; UPDATE sys_tenant_invitation SET status = 'ACCEPTED' WHERE id = " + in + ";"
            + firstOwnerInvitation(900, InvitationInviterType.PLATFORM_ADMIN, TenantMemberType.OWNER));

        assertEquals(List.of(late + " late@example.test OWNER expired", old + " old@example.test MEMBER in force"),
            open(ACME, AccessScope.TENANT, 1, 20).items().stream().map(one -> one.invitationId() + " " + one.email()
                + " " + one.role() + (one.expired() ? " expired" : " in force")).toList());
        // A full page of one: how many there are is counted in the database.
        Page<MemberInvitationView> second = open(ACME, AccessScope.TENANT, 2, 1);
        assertEquals(List.of(old), second.items().stream().map(MemberInvitationView::invitationId).toList());
        assertEquals(2, second.total());

        assertEquals(new Page<>(List.of(), 1, 1, 0), open(ACME, AccessScope.SELF, 1, 1), "nor how many there are");
    }

    /** Multi-tenant §5.5, {@code chk_invite_actor}: the purpose says who sends it and which role it gives. */
    @Test
    void theDatabaseTakesNoInvitationThatIsHalfOfOneKindAndHalfOfTheOther() throws SQLException {
        DATABASE.execute(firstOwnerInvitation(1, InvitationInviterType.PLATFORM_ADMIN, TenantMemberType.OWNER));
        for (String mixed : List.of(
                firstOwnerInvitation(2, InvitationInviterType.PLATFORM_ADMIN, TenantMemberType.ADMIN),
                firstOwnerInvitation(3, InvitationInviterType.TENANT_MEMBER, TenantMemberType.OWNER),
                firstOwnerInvitation(4, InvitationInviterType.PLATFORM_ADMIN, TenantMemberType.OWNER)
                    .replace("'FIRST_OWNER'", "'TENANT_MEMBER'"))) {
            SQLException refused = assertThrows(SQLException.class, () -> DATABASE.execute(mixed), mixed);
            assertTrue(refused.getMessage().contains("chk_invite_actor"), refused.getMessage());
        }
    }

    /** No version has written such rows. Whoever has by hand finds them named, and everything as it was until then. */
    @Test
    void theMigrationNamesTheRowsInItsWayAndLeavesEveryOther() throws SQLException {
        TenantPostgres older = new TenantPostgres();
        older.migrate("7");
        try {
            older.execute("""
                INSERT INTO sys_tenant (id, code, name) VALUES (1, 'acme', 'Acme');
                INSERT INTO sys_tenant_member (id, tenant_id, identity_id, member_type) VALUES (101, 1, 11, 'OWNER');
                """
                + firstOwnerInvitation(1, InvitationInviterType.PLATFORM_ADMIN, TenantMemberType.OWNER) + ";"
                + firstOwnerInvitation(2, InvitationInviterType.PLATFORM_ADMIN, TenantMemberType.ADMIN) + ";"
                + staffInvitation(3, "one@example.test", "PENDING")
                + staffInvitation(4, "one@example.test", "REVOKED")
                + staffInvitation(5, "two@example.test", "PENDING")
                + staffInvitation(6, "two@example.test", "PENDING"));
            String rows = "SELECT string_agg(i::text, '; ' ORDER BY id) FROM sys_tenant_invitation i"
                + " WHERE id NOT IN (2, 5)";
            String before = older.query(rows);

            assertStopped(older, "sys_tenant_invitation has 1 rows", "the first: 2\n");
            older.execute("DELETE FROM sys_tenant_invitation WHERE id = 2");
            assertStopped(older, "sys_tenant_invitation has 2 rows", "the first: 5, 6\n");
            older.execute("UPDATE sys_tenant_invitation SET status = 'REVOKED' WHERE id = 5");
            older.migrate();

            assertEquals(before, older.query(rows));
        } finally {
            older.drop();
        }
    }

    private static void assertStopped(TenantPostgres older, String... why) {
        String refused = assertThrows(FlywayException.class, older::migrate).getMessage();
        for (String said : why) {
            assertTrue(refused.contains(said), refused);
        }
        assertFalse(refused.contains("@example.test"), "whom somebody has invited stays out of the log: " + refused);
    }

    private static String staffInvitation(long id, String email, String status) {
        return """
            INSERT INTO sys_tenant_invitation (id, tenant_id, invitation_purpose, inviter_type, invited_by_member_id,
                target_role, invitee_email, token_hash, status, expires_at)
            VALUES (%d, 1, 'TENANT_MEMBER', 'TENANT_MEMBER', 101, 'MEMBER', '%s', 'hash-%1$d', '%s',
                now() + interval '1 day');
            """.formatted(id, email, status);
    }

    /** A row of the first owner's kind, with the reference that goes with its inviter. */
    private static String firstOwnerInvitation(long id, InvitationInviterType inviter, TenantMemberType role) {
        return """
            INSERT INTO sys_tenant_invitation (id, tenant_id, invitation_purpose, inviter_type, platform_operator_ref,
                invited_by_member_id, target_role, invitee_email, token_hash, expires_at)
            VALUES (%d, 1, 'FIRST_OWNER', '%s', %s, '%s', 'first@example.test', 'hash-%1$d',
                now() + interval '1 day')
            """.formatted(id, inviter, inviter == InvitationInviterType.PLATFORM_ADMIN
                ? "'platform-identity:9', NULL" : "NULL, 101", role);
    }

    private MemberInvitationView invite(StaffCaller caller, String email, TenantMemberType role) {
        return inAUnitOfWork(() -> service.invite(caller, email, role));
    }

    private MemberInvitationView resend(StaffCaller caller, long invitationId) {
        return inAUnitOfWork(() -> service.resend(caller, invitationId));
    }

    private void revoke(StaffCaller caller, long invitationId) {
        inAUnitOfWork(() -> {
            service.revoke(caller, invitationId);
            return null;
        });
    }

    private Page<MemberInvitationView> open(long tenantId, AccessScope scope, int page, int size) {
        return service.open(tenantId, scope, new PageRequest(page, size, List.of()));
    }

    /** As the runtime opens one around every handler. */
    private <T> T inAUnitOfWork(Supplier<T> call) {
        return new TransactionTemplateUnitOfWork(transactions).required(call);
    }

    private static void assertRefused(Code code, Executable call, String... why) {
        assertEquals(code, assertThrows(TenantMemberException.class, call, String.join(" ", why)).code());
    }

    private static String withoutWhoAndWhen(MemberInvitationView sent) {
        return sent.toString().replace(Long.toString(sent.invitationId()), "id").replace(sent.email(), "email")
            .replace(sent.createdAt().toString(), "then").replace(sent.expiresAt().toString(), "later");
    }

    private NotificationRequest onlyMail() {
        assertEquals(1, mails.size());
        return mails.get(0);
    }

    private static String tokenIn(NotificationRequest mail) {
        String link = mail.variables().get("inviteUrl");
        return link.substring(link.indexOf("#token=") + "#token=".length());
    }

    private static String hash(String token) {
        return SecretHashing.sha256Base64Url(token);
    }

    private static void runsOut(long invitation) throws SQLException {
        DATABASE.execute(
            "UPDATE sys_tenant_invitation SET expires_at = now() - interval '1 second' WHERE id = " + invitation);
    }

    private static String statusAndRole(long invitation) throws SQLException {
        return row("SELECT concat_ws(' ', status, target_role) FROM sys_tenant_invitation WHERE id = " + invitation);
    }

    private static String stateOf(long invitation) throws SQLException {
        return row("SELECT coalesce((SELECT i::text FROM sys_tenant_invitation i WHERE id = " + invitation
            + "), 'none')");
    }

    private static String lastAudit() throws SQLException {
        return row("""
            SELECT concat_ws(' ', action, 'by', actor_ref_id, resource_type, resource_id, context)
              FROM biz_tenant_audit_log WHERE tenant_id = 1 AND success ORDER BY id DESC LIMIT 1""");
    }

    private static String row(String sql) throws SQLException {
        return DATABASE.query(sql);
    }
}
