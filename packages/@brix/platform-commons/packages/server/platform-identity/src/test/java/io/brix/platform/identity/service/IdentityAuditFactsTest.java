package io.brix.platform.identity.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.MDC;

import io.brix.platform.audit.api.PlatformAuditActions;
import io.brix.platform.identity.event.IdentityAuditFact;
import io.brix.platform.identity.event.IdentityAuditFactRecordedEvent;
import io.runtime.sdk.capability.EventBusCapability;
import io.runtime.sdk.event.EventScope;
import io.runtime.sdk.event.IntegrationEvent;

/**
 * The identity owner's audit facts (P4 design §4.2, D14): PLATFORM events with typed fields only.
 */
class IdentityAuditFactsTest {

    @AfterEach
    void clearLogContext() {
        MDC.clear();
    }

    @Test
    void aFactIsAPlatformEventTheManifestDeclares() {
        EventBusCapability outbox = mock(EventBusCapability.class);

        new IdentityAuditFacts(outbox).record(PlatformAuditActions.IDENTITY_ACTIVATED, 7L, "IDENTITY", "7", "initial-setup");

        ArgumentCaptor<IntegrationEvent> published = ArgumentCaptor.forClass(IntegrationEvent.class);
        verify(outbox).publishIntegration(published.capture());
        IntegrationEvent event = published.getValue();
        assertEquals(IdentityAuditFactRecordedEvent.EVENT_TYPE, event.eventTypeId());
        assertEquals(EventScope.PLATFORM, event.scope());
        assertNull(event.getTenantId(), "an identity audit fact belongs to no tenant");
        assertEquals("IDENTITY:7", event.getRoutingKey());
        assertEquals(new IdentityAuditFact(PlatformAuditActions.IDENTITY_ACTIVATED, 7L, IdentityAuditFacts.EXECUTION_IDENTITY,
                "IDENTITY", "7", null, List.of(), true, "initial-setup", null, null, null, null, null), event.payload());
    }

    @Test
    void thePayloadHasExactlyTheFieldsOfSchemaOnePointTwo() {
        // brix://schemas/platform-identity/identity-audit-fact/1.2.0; platform-audit decodes the same names.
        assertEquals(List.of("action", "actorIdentityId", "executionIdentity", "targetType", "targetId",
                "targetName", "affectedTenants", "success", "reasonCode", "errorCode", "traceId", "sourceIp",
                "operatorRequest", "administratorRequest"),
            Arrays.stream(IdentityAuditFact.class.getRecordComponents()).map(RecordComponent::getName).toList());
        assertEquals(List.of("operator", "reason", "confirmation"), Arrays.stream(
            IdentityAuditFact.OperatorRequest.class.getRecordComponents()).map(RecordComponent::getName).toList());
        assertEquals(List.of("reason", "confirmation"), Arrays.stream(
            IdentityAuditFact.AdministratorRequest.class.getRecordComponents()).map(RecordComponent::getName).toList());
    }

    @Test
    void theClientAddressLeavesAsItsNetworkPrefix() {
        RecordedAuditFacts audit = new RecordedAuditFacts();

        audit.publisher().record(PlatformAuditActions.SETUP_TOKEN_USED, 7L, "SETUP_TOKEN", "7",
            IdentityAuditFacts.REASON_PLATFORM_SETUP, "203.0.113.45");
        audit.publisher().record(PlatformAuditActions.SETUP_TOKEN_USED, 8L, "SETUP_TOKEN", "8",
            IdentityAuditFacts.REASON_PLATFORM_SETUP, "not an address");

        assertEquals("203.0.113.0/24", audit.facts().get(0).sourceIp());
        assertNull(audit.facts().get(1).sourceIp());
    }

    @Test
    void theTraceIdIsTheInvocationsWhenTheLogContextHasOne() {
        EventBusCapability outbox = mock(EventBusCapability.class);
        IdentityAuditFacts facts = new IdentityAuditFacts(outbox);

        MDC.put("traceId", "4bf92f3577b34da6a3ce929d0e0e4736");
        facts.record(PlatformAuditActions.TOTP_BOUND, 7L, "IDENTITY", null, "initial-setup");
        MDC.put("traceId", "not a trace id!");
        facts.record(PlatformAuditActions.TOTP_BOUND, 7L, "IDENTITY", null, "initial-setup");
        MDC.clear();
        facts.record(PlatformAuditActions.TOTP_BOUND, 7L, "IDENTITY", null, "initial-setup");

        ArgumentCaptor<IntegrationEvent> published = ArgumentCaptor.forClass(IntegrationEvent.class);
        verify(outbox, org.mockito.Mockito.times(3)).publishIntegration(published.capture());
        List<IntegrationEvent> events = published.getAllValues();
        assertEquals("4bf92f3577b34da6a3ce929d0e0e4736", ((IdentityAuditFact) events.get(0).payload()).traceId());
        assertTrue(events.subList(1, 3).stream().allMatch(event -> ((IdentityAuditFact) event.payload()).traceId() == null),
            "without a usable trace id the platform audit owner takes the delivery's trace");
    }

    /**
     * Anybody can be refused any number of times, and each record costs a message and a row. What was for somebody known
     * is counted apart, so that nobody hides it behind attempts that are for nobody.
     */
    @Test
    void aFloodOfRefusalsIsRecordedInOneUntilTheMinuteIsOver() {
        List<IdentityAuditFact> facts = new ArrayList<>();
        AtomicLong now = new AtomicLong(120_000);
        IdentityAuditFacts audit = new IdentityAuditFacts(
            event -> facts.add(((IdentityAuditFactRecordedEvent) event).payload()), now::get);
        Consumer<String> refuse = target -> audit.recordRefusal(PlatformAuditActions.SUPER_ADMIN_LOGIN_FAILED,
            "IDENTITY", target, IdentityAuditFacts.REASON_PASSKEY, "passkey-unknown", "203.0.113.45");

        for (int i = 0; i < 1_000; i++) {
            refuse.accept(null);
        }
        assertEquals(61, facts.size());
        assertTrue(facts.subList(0, 60).stream().allMatch(fact -> "passkey-unknown".equals(fact.errorCode())));
        assertEquals(new IdentityAuditFact(PlatformAuditActions.SUPER_ADMIN_LOGIN_FAILED, null,
            IdentityAuditFacts.EXECUTION_IDENTITY, "IDENTITY", null, null, List.of(), false,
            IdentityAuditFacts.REASON_PASSKEY, "further-refusals", null, "203.0.113.0/24", null, null), facts.get(60));

        for (int i = 0; i < 100; i++) {
            refuse.accept("7");
        }
        assertEquals(122, facts.size());
        assertEquals("7", facts.get(120).targetId());
        assertNull(facts.get(121).targetId(), "what follows may be for somebody else");
        audit.record(PlatformAuditActions.SUPER_ADMIN_LOGIN_SUCCESS, 7L, "PASSKEY", "9",
            IdentityAuditFacts.REASON_PASSKEY, null);
        assertEquals(123, facts.size(), "a login is recorded whatever else happens");

        audit.recordRefusal(PlatformAuditActions.SETUP_TOKEN_INVALID, "IDENTITY", null,
            IdentityAuditFacts.REASON_PLATFORM_SETUP, "link-unknown", null);
        assertEquals("link-unknown", facts.get(123).errorCode(), "nobody hides links that are tried behind logins");

        now.addAndGet(60_000);
        refuse.accept(null);
        refuse.accept("7");
        assertEquals(List.of("passkey-unknown", "passkey-unknown"),
            facts.subList(124, 126).stream().map(IdentityAuditFact::errorCode).toList());
    }

    /** IA-7: anybody can type somebody's mail address, and what takes longer tells them whether it has an account. */
    @Test
    void refusedRecoveryCodesAreCountedTogetherWhoeverTheyWereFor() {
        for (String target : new String[] {null, "7"}) {
            List<IntegrationEvent> published = new ArrayList<>();
            IdentityAuditFacts audit = new IdentityAuditFacts(published::add, () -> 120_000);
            Consumer<String> refuse = person -> audit.recordRefusal(PlatformAuditActions.RECOVERY_CODE_USED,
                "IDENTITY", person, IdentityAuditFacts.REASON_RECOVERY_CODE, "code-unknown", null);
            for (int i = 0; i < 61; i++) {
                refuse.accept(target);
            }

            refuse.accept(null);
            refuse.accept("7");

            assertEquals(61, published.size(), "after 61 for " + target);
        }
    }

    @Test
    void aFactNeedsAStableReason() {
        IdentityAuditFacts facts = new IdentityAuditFacts(mock(EventBusCapability.class));

        assertThrows(NullPointerException.class,
            () -> facts.record(PlatformAuditActions.IDENTITY_ACTIVATED, 7L, "IDENTITY", "7", null));
    }

    @Test
    void theSetupReasonIsTheTokenPurpose() {
        assertEquals("initial-setup", IdentityAuditFacts.setupReason(SetupTokenPurposes.INITIAL_SETUP));
        assertEquals("tenant-first-owner-setup", IdentityAuditFacts.setupReason(SetupTokenPurposes.TENANT_FIRST_OWNER_SETUP));
    }
}
