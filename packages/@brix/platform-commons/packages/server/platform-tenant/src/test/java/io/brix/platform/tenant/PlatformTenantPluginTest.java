/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.tenant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.springframework.core.ResolvableType;

import io.brix.platform.tenant.endpoint.AcceptFirstOwnerInvitationRequest;
import io.brix.platform.tenant.event.TenantFirstOwnerAcceptedPayload;
import io.brix.platform.tenant.repository.PlatformTenantFirstOwnerProjectionRepository;
import io.brix.platform.tenant.repository.TenantMemberRepository;
import io.brix.platform.tenant.repository.TenantPrincipalRepository;
import io.brix.platform.tenant.service.InviteeService;
import io.runtime.orchestrator.capability.DefaultCapabilityRegistry;
import io.runtime.orchestrator.command.CommandProviders;
import io.runtime.orchestrator.external.ExternalHttpRuntime;
import io.runtime.orchestrator.plugin.ClasspathPluginRuntimeDescriptorResolver;
import io.runtime.orchestrator.plugin.DefaultPluginBootstrapContext;
import io.runtime.orchestrator.plugin.DefaultPluginContext;
import io.runtime.orchestrator.plugin.PluginRuntimeDescriptor;
import io.runtime.orchestrator.persistence.OwnerPersistenceProvider;
import io.runtime.orchestrator.query.InProcessQueryTransport;
import io.runtime.orchestrator.query.QueryGateway;
import io.runtime.orchestrator.query.QueryMetrics;
import io.runtime.orchestrator.query.QueryRuntime;
import io.runtime.orchestrator.query.QuerySettings;
import io.runtime.orchestrator.query.QueryTracing;
import io.runtime.sdk.capability.PersistenceCapability;
import io.runtime.sdk.event.identity.FirstOwnerInviteeSetupCompletedEvent;
import io.runtime.sdk.plugin.AccessDecision;
import io.runtime.sdk.plugin.CallerIdentity;
import io.runtime.sdk.plugin.CancellationSignal;
import io.runtime.sdk.plugin.EndpointHandler;
import io.runtime.sdk.plugin.EndpointInvocation;
import io.runtime.sdk.plugin.EventHandler;
import io.runtime.sdk.plugin.InvocationScope;
import io.runtime.sdk.plugin.PluginContext;
import io.runtime.sdk.plugin.QueryHandler;
import io.runtime.sdk.plugin.TraceContext;

/**
 * The plugin binds a handler factory for each event subscription its manifest declares (root
 * BRX-RS-MANIFEST-013), and each handler names the payload type the runtime decodes into.
 */
class PlatformTenantPluginTest {

    private final PluginRuntimeDescriptor descriptor = new ClasspathPluginRuntimeDescriptorResolver()
        .resolve(new PlatformTenantPlugin())
        .orElseThrow();

    @Test
    void everyManifestSubscriptionHasAHandlerFactory() {
        DefaultPluginBootstrapContext bootstrap = configured();

        assertNotEquals(Map.of(), descriptor.eventSubscriptions());
        assertEquals(descriptor.eventSubscriptions().keySet(), bootstrap.eventHandlerFactories().keySet());
    }

    @Test
    void eachHandlerNamesThePayloadOfItsSubscribedEvent() {
        PersistenceCapability persistence = mock(PersistenceCapability.class);
        when(persistence.repository(PlatformTenantFirstOwnerProjectionRepository.class))
            .thenReturn(mock(PlatformTenantFirstOwnerProjectionRepository.class));
        DefaultCapabilityRegistry services = new DefaultCapabilityRegistry();
        services.register(InviteeService.class, mock(InviteeService.class));
        PluginContext context = new DefaultPluginContext(descriptor, services,
            owner -> "platform-tenant".equals(owner) ? Optional.of(persistence) : Optional.empty(),
            QueryRuntime.unconfigured(), mock(CommandProviders.class), mock(ExternalHttpRuntime.class));
        DefaultPluginBootstrapContext bootstrap = configured();

        assertEquals(TenantFirstOwnerAcceptedPayload.class,
            payloadType(bootstrap, PlatformTenantPlugin.HANDLER_FIRST_OWNER_PROJECTION, context));
        assertEquals(FirstOwnerInviteeSetupCompletedEvent.class,
            payloadType(bootstrap, PlatformTenantPlugin.HANDLER_FIRST_OWNER_INVITEE_SETUP, context));
        verify(persistence).repository(PlatformTenantFirstOwnerProjectionRepository.class);
    }

    @Test
    void theReferenceQueryBindsAgainstTheSchemasItsManifestDeclares() {
        // Query design Q10: the handler's request and result types are the ones platform-tenant-api generates from the
        // declared schemas, so the runtime publishes the query (root BRX-RS-MANIFEST-027, A-22).
        PersistenceCapability persistence = mock(PersistenceCapability.class);
        when(persistence.repository(TenantMemberRepository.class)).thenReturn(mock(TenantMemberRepository.class));
        when(persistence.repository(TenantPrincipalRepository.class)).thenReturn(mock(TenantPrincipalRepository.class));
        PluginContext context = new DefaultPluginContext(descriptor, new DefaultCapabilityRegistry(),
            owner -> "platform-tenant".equals(owner) ? Optional.of(persistence) : Optional.empty(),
            QueryRuntime.unconfigured(), mock(CommandProviders.class), mock(ExternalHttpRuntime.class));
        DefaultPluginBootstrapContext bootstrap = configured();
        Set<String> declared = descriptor.providedQueries().values().stream()
            .map(PluginRuntimeDescriptor.ProvidedQuery::handlerId).collect(Collectors.toSet());
        assertEquals(Set.of(PlatformTenantPlugin.QUERY_TENANT_REFERENCE), declared);
        assertEquals(declared, bootstrap.queryHandlerFactories().keySet());

        QueryHandler<?, ?> handler = bootstrap.queryHandlerFactories().get(PlatformTenantPlugin.QUERY_TENANT_REFERENCE)
            .create(context);
        QueryRuntime queries = QueryRuntime.of(new QueryGateway(QuerySettings.defaults(Duration.ofSeconds(5)),
            new InProcessQueryTransport(OwnerPersistenceProvider.none(), QueryTracing.NOOP, Clock.systemUTC()),
            QueryTracing.NOOP, QueryMetrics.NOOP, Clock.systemUTC()));

        assertEquals(Set.of("platform-tenant.tenant-reference#1"),
            queries.bind(descriptor, Map.of(PlatformTenantPlugin.QUERY_TENANT_REFERENCE, handler)).keySet());
    }

    @Test
    void theAcceptanceGetsTheContractOrAFailureNeverNothing() {
        // Standard-link queue item 39, 39c, D263: while the runtime has bound no provider, the plugin's supplier throws
        // instead of handing the handler null, so the handler's own check is an invariant.
        PluginContext context = new DefaultPluginContext(descriptor, new DefaultCapabilityRegistry(),
            owner -> Optional.empty(),
            QueryRuntime.unconfigured(), mock(CommandProviders.class), mock(ExternalHttpRuntime.class));
        @SuppressWarnings("unchecked")
        EndpointHandler<AcceptFirstOwnerInvitationRequest, ?> handler =
            (EndpointHandler<AcceptFirstOwnerInvitationRequest, ?>) configured()
                .endpointHandlerFactories().get(PlatformTenantPlugin.ENDPOINT_FIRST_OWNER_ACCEPT).create(context);
        EndpointInvocation<AcceptFirstOwnerInvitationRequest> invitee = new EndpointInvocation<>(
            new AcceptFirstOwnerInvitationRequest("raw-invite-token"),
            new CallerIdentity("platform-tenant", Optional.of("900"), Optional.empty()), InvocationScope.platform(),
            AccessDecision.none(), new TraceContext("00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01", null),
            Instant.now().plusSeconds(30), CancellationSignal.none(), Optional.empty(), Set.of("first_owner_accept"),
            Optional.empty());

        IllegalStateException unbound = assertThrows(IllegalStateException.class, () -> handler.handle(invitee));

        assertEquals("TenantAdministration internal contract is not available for the platform-tenant handlers",
            unbound.getMessage());
    }

    private DefaultPluginBootstrapContext configured() {
        DefaultPluginBootstrapContext bootstrap = new DefaultPluginBootstrapContext(descriptor);
        new PlatformTenantPlugin().configure(bootstrap);
        return bootstrap;
    }

    /** Creates the handler as the runtime does and reads its payload type the same way. */
    private static Class<?> payloadType(DefaultPluginBootstrapContext bootstrap, String handlerId, PluginContext context) {
        EventHandler<?> handler = bootstrap.eventHandlerFactories().get(handlerId).create(context);
        assertNotNull(handler, handlerId);
        return ResolvableType.forClass(handler.getClass()).as(EventHandler.class).getGeneric(0).resolve();
    }
}
