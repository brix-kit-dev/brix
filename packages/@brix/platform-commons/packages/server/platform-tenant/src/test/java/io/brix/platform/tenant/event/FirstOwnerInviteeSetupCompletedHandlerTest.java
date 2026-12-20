/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.tenant.event;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.brix.platform.tenant.PlatformTenantPlugin;
import io.brix.platform.tenant.internal.TenantAdministration;
import io.brix.platform.tenant.internal.TenantAdministrationException;
import io.runtime.orchestrator.event.EventDeliveryScope;
import io.runtime.orchestrator.outbox.CanonicalOutboxMessage;
import io.runtime.orchestrator.persistence.PolicyAuditWriter;
import io.runtime.orchestrator.persistence.PolicyEventDeliveryScopes;
import io.runtime.orchestrator.persistence.PolicyUseRecord;
import io.runtime.orchestrator.plugin.ClasspathPluginRuntimeDescriptorResolver;
import io.runtime.orchestrator.plugin.PluginRuntimeDescriptor;
import io.runtime.orchestrator.plugin.PluginRuntimeManager.BoundEventHandler;
import io.runtime.sdk.capability.FirstOwnerInviteeIdentitySetupCapability;
import io.runtime.sdk.event.EventEnvelope;
import io.runtime.sdk.event.EventReliability;
import io.runtime.sdk.event.EventScope;
import io.runtime.sdk.event.identity.FirstOwnerInviteeSetupCompletedEvent;
import io.runtime.sdk.plugin.CancellationSignal;
import io.runtime.sdk.plugin.EventInvocation;
import io.runtime.sdk.plugin.PublisherDecision;
import io.runtime.sdk.plugin.TraceContext;

class FirstOwnerInviteeSetupCompletedHandlerTest {

    @Test
    void resendsThePendingInvitationsOfTheIdentityThatCompletedSetup() {
        TenantAdministration administration = mock(TenantAdministration.class);

        new FirstOwnerInviteeSetupCompletedHandler(() -> administration)
            .handle(delivery(new FirstOwnerInviteeSetupCompletedEvent(5L)));

        verify(administration).sendPendingFirstOwnerInvitationsAfterSetup(5L);
    }

    @Test
    void failsWhileTheOwnerContractIsNotBound() {
        FirstOwnerInviteeSetupCompletedHandler handler = new FirstOwnerInviteeSetupCompletedHandler(() -> null);

        assertThrows(IllegalStateException.class, () -> handler.handle(delivery(new FirstOwnerInviteeSetupCompletedEvent(5L))));
    }

    @Test
    void aResendTheTenantOwnerRefusesIsRecordedWithTheTenantsCode() {
        // Standard-link queue item 39, 39c (§10.198 item 9): the runtime records the first BrixException's code of a
        // failed resend in its policy use record. The tenant's failures are BrixExceptions now, so the record names the
        // tenant's reason where it said policy.handler_failed.
        TenantAdministration administration = mock(TenantAdministration.class);
        TenantAdministrationException refused = new TenantAdministrationException(
            TenantAdministrationException.Code.NOTIFICATION_PROVIDER_MISSING);
        doThrow(refused).when(administration).sendPendingFirstOwnerInvitationsAfterSetup(5L);
        FirstOwnerInviteeSetupCompletedHandler handler =
            new FirstOwnerInviteeSetupCompletedHandler(() -> administration);
        FirstOwnerInviteeIdentitySetupCapability identities = mock(FirstOwnerInviteeIdentitySetupCapability.class);
        when(identities.requireActiveIdentityEmail(5L)).thenReturn("owner@example.com");
        List<PolicyUseRecord> records = new ArrayList<>();
        PolicyAuditWriter writer = new PolicyAuditWriter() {
            @Override
            public boolean covers(String action) {
                return true;
            }

            @Override
            public void record(PolicyUseRecord record) {
                records.add(record);
            }
        };
        PluginRuntimeDescriptor descriptor = new ClasspathPluginRuntimeDescriptorResolver()
            .resolve(new PlatformTenantPlugin()).orElseThrow();
        PluginRuntimeDescriptor.EventSubscription subscription =
            descriptor.eventSubscriptions().get(PlatformTenantPlugin.HANDLER_FIRST_OWNER_INVITEE_SETUP);
        EventDeliveryScope scope = new PolicyEventDeliveryScopes(() -> identities, () -> writer).scopeOf(
            new BoundEventHandler("platform-tenant", subscription, handler, FirstOwnerInviteeSetupCompletedEvent.class),
            setupCompleted(), new FirstOwnerInviteeSetupCompletedEvent(5L));

        RuntimeException failure = assertThrows(RuntimeException.class,
            () -> handler.handle(delivery(new FirstOwnerInviteeSetupCompletedEvent(5L))));
        scope.failed(List.of(), failure);

        assertSame(refused, failure);
        assertEquals(1, records.size());
        assertFalse(records.get(0).success());
        assertEquals("platform-tenant.notification_provider_missing", records.get(0).errorCode());
    }

    /** The identity owner's fact as its outbox records it. */
    private static CanonicalOutboxMessage setupCompleted() {
        return new CanonicalOutboxMessage("event-1", "event-1", "EVENT", "FirstOwnerInviteeSetupCompleted", "1.0.0",
            "CRITICAL", "platform-identity", "PLATFORM", null, "IDENTITY:5", OffsetDateTime.now(), "event-1", null,
            "00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01", null, "{\"identityId\":5}", 1);
    }

    private static EventInvocation<FirstOwnerInviteeSetupCompletedEvent> delivery(FirstOwnerInviteeSetupCompletedEvent event) {
        String traceparent = "00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01";
        return new EventInvocation<>(
            new EventEnvelope<>("event-1", "FirstOwnerInviteeSetupCompleted", "1.0.0", Instant.now(), "platform-identity",
                EventScope.PLATFORM, null, "correlation-1", null, traceparent, "5", event, EventReliability.CRITICAL),
            new PublisherDecision("platform-identity", "platform-identity-owner"), new TraceContext(traceparent, null),
            Instant.now().plusSeconds(30), CancellationSignal.none(), 1);
    }
}
