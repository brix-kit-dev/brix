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
package io.brix.platform.identity.event;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.ResolvableType;

import io.brix.platform.identity.PlatformIdentityPlugin;
import io.brix.platform.identity.entity.Identity;
import io.brix.platform.identity.repository.IdentityRepository;
import io.brix.platform.identity.repository.PlatformAdminRepository;
import io.runtime.orchestrator.plugin.ClasspathPluginRuntimeDescriptorResolver;
import io.runtime.orchestrator.plugin.DefaultPluginBootstrapContext;
import io.runtime.orchestrator.plugin.PluginRuntimeDescriptor;
import io.runtime.sdk.capability.NotificationCapability;
import io.runtime.sdk.capability.NotificationRequest;
import io.runtime.sdk.capability.PersistenceCapability;
import io.runtime.sdk.event.EventEnvelope;
import io.runtime.sdk.event.EventReliability;
import io.runtime.sdk.event.EventScope;
import io.runtime.sdk.plugin.CancellationSignal;
import io.runtime.sdk.plugin.EventHandler;
import io.runtime.sdk.plugin.EventInvocation;
import io.runtime.sdk.plugin.PluginContext;
import io.runtime.sdk.plugin.PublisherDecision;
import io.runtime.sdk.plugin.TraceContext;

/**
 * Platform administrators are told by mail what happened to their account (identity-auth {@code BRX-IA-ABUSE-002},
 * §12; M1 slice 4, point 6).
 */
class SecurityNoticeHandlerTest {

    private static final long ADMINISTRATOR = 7L;
    private static final long GRANT = 21L;
    private static final long PASSKEY = 42L;
    private static final Instant AT = Instant.parse("2026-12-28T06:07:42Z");
    private static final String TRACEPARENT = "00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01";

    private final IdentityRepository identities = mock(IdentityRepository.class);
    private final PlatformAdminRepository grants = mock(PlatformAdminRepository.class);
    private final List<NotificationRequest> mails = new ArrayList<>();
    private RuntimeException mailServer;
    private final SecurityNoticeHandler handler = new SecurityNoticeHandler(identities, grants, () -> request -> {
        if (mailServer != null) {
            throw mailServer;
        }
        mails.add(request);
    });

    @BeforeEach
    void anAdministrator() {
        Identity identity = person(ADMINISTRATOR, "admin@example.test");
        when(grants.findIdentityIdById(GRANT)).thenReturn(Optional.of(ADMINISTRATOR));
        when(grants.findSuperAdminsInForce()).thenReturn(List.of(identity));
    }

    private Identity person(long id, String email) {
        Identity identity = new Identity(email, "Somebody");
        identity.setId(id);
        when(identities.findById(id)).thenReturn(Optional.of(identity));
        return identity;
    }

    @Test
    void everyLoginIsToldWithItsTimeItsNetworkAndThePasskey() {
        handle("SUPER_ADMIN_LOGIN_SUCCESS", "passkey", null, "203.0.113.0/24");

        assertEquals(List.of(new NotificationRequest(null, "admin@example.test", "platform.admin.notice.signed-in",
            null, Map.of("time", "2026-12-28 06:07 UTC", "source", "203.0.113.0/24", "passkey", "办公室的安全密钥"))),
            mails);
    }

    @Test
    void aLoginFromNowhereWithAPasskeyThatTheFactDoesNotNameIsToldToo() {
        handler.handle(invocation("SUPER_ADMIN_LOGIN_SUCCESS", "passkey", null, null, null)).toCompletableFuture()
            .join();

        assertEquals("2026-12-28 06:07 UTC - -", String.join(" ", mails.get(0).variables().get("time"),
            mails.get(0).variables().get("source"), mails.get(0).variables().get("passkey")));
    }

    @Test
    void aSessionThatMayHaveBeenStolenIsTold() {
        handle("SUPER_ADMIN_LOGOUT", "refresh-token-replayed", null, null);

        assertEquals(List.of(new NotificationRequest(null, "admin@example.test",
            "platform.admin.notice.session-ended", null, Map.of("time", "2026-12-28 06:07 UTC"))), mails);
    }

    /** The passkeys and the codes come in one transaction, each with a record of its own. */
    @Test
    void aCompletedSetupIsToldInOneMail() {
        for (String action : List.of("PASSKEY_REMOVED", "PASSKEY_REGISTERED", "PASSKEY_REGISTERED",
                "RECOVERY_CODES_GENERATED", "SETUP_TOKEN_USED", "IDENTITY_ACTIVATED")) {
            handle(action, "initial-setup", null, "203.0.113.0/24");
        }

        assertEquals(List.of(new NotificationRequest(null, "admin@example.test",
            "platform.admin.notice.setup-completed", null,
            Map.of("time", "2026-12-28 06:07 UTC", "source", "203.0.113.0/24"))), mails);
    }

    /** On the account page each change is made by itself, so each has a mail of its own. */
    @Test
    void whatIsChangedOnTheAccountPageIsTold() {
        for (String action : List.of("PASSKEY_REGISTERED", "PASSKEY_REMOVED", "RECOVERY_CODES_GENERATED")) {
            handle(action, "platform-account", null, "203.0.113.0/24");
        }

        assertEquals(List.of(
            new NotificationRequest(null, "admin@example.test", "platform.admin.notice.passkey-added", null,
                Map.of("time", "2026-12-28 06:07 UTC", "source", "203.0.113.0/24", "passkey", "办公室的安全密钥")),
            new NotificationRequest(null, "admin@example.test", "platform.admin.notice.passkey-removed", null,
                Map.of("time", "2026-12-28 06:07 UTC", "source", "203.0.113.0/24", "passkey", "办公室的安全密钥")),
            new NotificationRequest(null, "admin@example.test", "platform.admin.notice.recovery-codes-replaced", null,
                Map.of("time", "2026-12-28 06:07 UTC", "source", "203.0.113.0/24"))), mails);
    }

    /** Whoever cannot sign in any more finds no page that tells them why (super-admin §8.2). */
    @Test
    void whomAnotherAdministratorHasRevokedIsTold() {
        String targetType = "PLATFORM_ADMIN";
        handler.handle(invocation(revoked(8L, targetType))).toCompletableFuture().join();

        assertEquals(List.of(new NotificationRequest(null, "admin@example.test", "platform.admin.notice.revoked", null,
            Map.of("time", "2026-12-28 06:07 UTC"))), mails);
    }

    /**
     * Whoever has somebody's session could add themselves unseen otherwise. The new one has the mail with the link, also
     * when they have set up before this is delivered.
     */
    @Test
    void everyAdministratorIsToldWhoHasBeenAddedAndByWhom() {
        List<Identity> inForce = List.of(person(ADMINISTRATOR, "admin@example.test"),
            person(8L, "colleague@example.test"), person(9L, "new@example.test"));
        when(grants.findSuperAdminsInForce()).thenReturn(inForce);

        handler.handle(invocation(link(ADMINISTRATOR, 9L, "initial-setup"))).toCompletableFuture().join();

        Map<String, String> told = Map.of("time", "2026-12-28 06:07 UTC", "newAdministrator", "new@example.test",
            "addedBy", "admin@example.test");
        assertEquals(List.of(
            new NotificationRequest(null, "admin@example.test", "platform.admin.notice.administrator-added", null, told),
            new NotificationRequest(null, "colleague@example.test", "platform.admin.notice.administrator-added", null,
                told)), mails);
    }

    /**
     * The mails of a delivery go out until the server refuses one, and the next delivery starts anew (ERROR-017). A
     * notice has six deliveries.
     */
    @Test
    void mailboxesThatTheServerRefusesKeepTheMailFromNobodyElse() {
        for (int people = 1; people <= 6; people++) {
            for (int refused = 0; refused < 1 << people; refused++) {
                assertToldBut(refused, people);
            }
        }
        for (int one = 0; one < 20; one++) {
            assertToldBut(1 << one, 20);
        }
    }

    /** @param refused a bit for each of the people, set for a mailbox that the server refuses */
    private void assertToldBut(int refused, int people) {
        List<Identity> inForce = new ArrayList<>();
        Set<String> refusedOnes = new TreeSet<>();
        Set<String> others = new TreeSet<>();
        for (int i = 0; i < people; i++) {
            String mailbox = "admin-" + i + "@example.test";
            inForce.add(person(100 + i, mailbox));
            ((refused >> i & 1) == 1 ? refusedOnes : others).add(mailbox);
        }
        when(grants.findSuperAdminsInForce()).thenReturn(inForce);

        Set<String> told = new TreeSet<>();
        for (int attempt = 1; attempt <= 6; attempt++) {
            mails.clear();
            handler.handle(invocation(link(ADMINISTRATOR, 9L, "initial-setup"), attempt)).toCompletableFuture().join();
            mails.stream().map(NotificationRequest::recipientEmail).takeWhile(to -> !refusedOnes.contains(to))
                .forEach(told::add);
        }

        assertEquals(others, told, people + " administrators, refused are " + refusedOnes);
    }

    /**
     * Whoever signs out knows it, and whoever is reset has the mail with the link. A first administrator who is replaced
     * before they have set up never was one. A mail for each refused attempt would let strangers fill the mailbox.
     */
    @Test
    void nothingElseIsTold() {
        handle("SUPER_ADMIN_LOGOUT", "signed-out", null, "203.0.113.0/24");
        handle("SUPER_ADMIN_REVERIFIED", "passkey", null, "203.0.113.0/24");
        handle("SUPER_ADMIN_LOGIN_FAILED", "passkey", "signature-invalid", "203.0.113.0/24");
        handle("IDENTITY_ACTIVATED", "initial-setup", null, null);
        handle("PASSKEY_REMOVED", "administrator-reset", null, null);
        handle("SUPER_ADMIN_PASSWORD_RESET", "platform-operation", null, null);
        handler.handle(invocation(revoked(null, "IDENTITY"))).toCompletableFuture().join();
        handle("PASSKEY_REGISTERED", "platform-account", "passkey-taken", "203.0.113.0/24");
        handle("PASSKEY_REMOVED", "platform-account", "last-passkey", "203.0.113.0/24");
        handle("RECOVERY_CODES_GENERATED", "platform-account", "not-verified", "203.0.113.0/24");
        for (IdentityAuditFact link : List.of(link(null, 9L, "bootstrap"), link(null, 9L, "initial-setup"),
                link(8L, 9L, "administrator-reset"), link(null, 9L, "operator-reset"), link(null, 9L, "recovery-code"),
                link(8L, 9L, "tenant-first-owner-setup"))) {
            handler.handle(invocation(link)).toCompletableFuture().join();
        }

        assertEquals(List.of(), mails);
    }

    /** The runtime tries again later and parks the notice in the end; the login is committed long since. */
    @Test
    void aMailThatDoesNotGoOutFailsItsDelivery() {
        mailServer = new IllegalStateException("The mail server does not answer");

        assertSame(mailServer, assertThrows(IllegalStateException.class,
            () -> handle("SUPER_ADMIN_LOGIN_SUCCESS", "passkey", null, null)));
    }

    @Test
    void theOwnerTakesItsOwnFactsThroughItsInbox() {
        PluginRuntimeDescriptor descriptor =
            new ClasspathPluginRuntimeDescriptorResolver().resolve(new PlatformIdentityPlugin()).orElseThrow();
        PluginRuntimeDescriptor.EventSubscription subscription =
            descriptor.eventSubscriptions().get(PlatformIdentityPlugin.HANDLER_SECURITY_NOTICE);
        assertEquals("IdentityAuditFactRecorded", subscription.eventType());
        assertEquals("platform-identity-owner", subscription.publisherPolicyRef());
        assertTrue(subscription.persistentInbox());

        DefaultPluginBootstrapContext bootstrap = new DefaultPluginBootstrapContext(descriptor);
        new PlatformIdentityPlugin().configure(bootstrap);
        assertEquals(descriptor.eventSubscriptions().keySet(), bootstrap.eventHandlerFactories().keySet());

        // A plugin's context gives a capability only as its manifest declares it.
        assertTrue(descriptor.isRequiredCapability(PersistenceCapability.class));
        assertTrue(descriptor.isOptionalCapability(NotificationCapability.class));
        PersistenceCapability persistence = mock(PersistenceCapability.class);
        when(persistence.repository(IdentityRepository.class)).thenReturn(identities);
        when(persistence.repository(PlatformAdminRepository.class)).thenReturn(grants);
        PluginContext context = mock(PluginContext.class);
        when(context.require(PersistenceCapability.class)).thenReturn(persistence);
        when(context.find(NotificationCapability.class)).thenReturn(Optional.empty(), Optional.of(mails::add));
        EventHandler<?> bound = bootstrap.eventHandlerFactories().get(PlatformIdentityPlugin.HANDLER_SECURITY_NOTICE)
            .create(context);
        assertEquals(IdentityAuditFact.class,
            ResolvableType.forClass(bound.getClass()).as(EventHandler.class).getGeneric(0).resolve());

        SecurityNoticeHandler notices = (SecurityNoticeHandler) bound;
        EventInvocation<IdentityAuditFact> login =
            invocation("SUPER_ADMIN_LOGIN_SUCCESS", "passkey", null, null, null);
        assertThrows(IllegalStateException.class, () -> notices.handle(login), "a Host without mail");
        notices.handle(login).toCompletableFuture().join();
        assertEquals(1, mails.size());
    }

    private void handle(String action, String reason, String error, String source) {
        handler.handle(invocation(action, reason, error, source, "办公室的安全密钥")).toCompletableFuture().join();
    }

    private static EventInvocation<IdentityAuditFact> invocation(String action, String reason, String error,
                                                                 String source, String name) {
        // As the owner records them: a login or a change of a passkey names the passkey, everything else the identity.
        boolean passkey = error == null
            && (action.startsWith("PASSKEY_") || "SUPER_ADMIN_LOGIN_SUCCESS".equals(action)
                || "SUPER_ADMIN_REVERIFIED".equals(action));
        String target = String.valueOf(passkey ? PASSKEY : ADMINISTRATOR);
        return invocation(new IdentityAuditFact(action,
            error == null && !"refresh-token-replayed".equals(reason) ? ADMINISTRATOR : null, "platform-identity",
            passkey ? "PASSKEY" : "IDENTITY", target, passkey ? name : null, List.of(), error == null, reason, error,
            null, source, null, null));
    }

    private static IdentityAuditFact revoked(Long actor, String targetType) {
        return new IdentityAuditFact("SUPER_ADMIN_REVOKED", actor, "platform-identity", targetType,
            String.valueOf(GRANT), null, List.of(), true, "platform-operation", null, null, null, null,
            actor == null ? null : new IdentityAuditFact.AdministratorRequest("left the hospital", null));
    }

    private static IdentityAuditFact link(Long actor, long person, String reason) {
        return new IdentityAuditFact("SETUP_TOKEN_ISSUED", actor, "platform-identity", "IDENTITY",
            String.valueOf(person), null, List.of(), true, reason, null, null, null, null, null);
    }

    private static EventInvocation<IdentityAuditFact> invocation(IdentityAuditFact fact) {
        return invocation(fact, 1);
    }

    private static EventInvocation<IdentityAuditFact> invocation(IdentityAuditFact fact, int attempt) {
        EventEnvelope<IdentityAuditFact> envelope = new EventEnvelope<>("1b9d6bcd-bbfd-4b2d-9b5d-ab8dfbbd4bed",
            IdentityAuditFactRecordedEvent.EVENT_TYPE, "1.2.0", AT, "platform-identity", EventScope.PLATFORM, null,
            "1b9d6bcd-bbfd-4b2d-9b5d-ab8dfbbd4bed", null, TRACEPARENT, fact.targetType() + ":" + fact.targetId(), fact,
            EventReliability.CRITICAL);
        return new EventInvocation<>(envelope, new PublisherDecision("platform-identity", "platform-identity-owner"),
            new TraceContext(TRACEPARENT, null), AT.plusSeconds(15), CancellationSignal.none(), attempt);
    }
}
