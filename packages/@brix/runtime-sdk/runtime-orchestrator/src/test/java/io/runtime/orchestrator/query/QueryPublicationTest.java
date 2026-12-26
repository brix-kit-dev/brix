/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.query;

import static io.runtime.orchestrator.endpoint.TestEndpointCalls.NO_BODY;
import static io.runtime.orchestrator.endpoint.TestEndpointCalls.NO_TRACE;
import static io.runtime.orchestrator.plugin.TestPluginRuntimes.start;
import static io.runtime.orchestrator.query.QueryFixtures.CONSUMER;
import static io.runtime.orchestrator.query.QueryFixtures.FIND_THING;
import static io.runtime.orchestrator.query.QueryFixtures.PROVIDER;
import static io.runtime.orchestrator.query.QueryFixtures.consumed;
import static io.runtime.orchestrator.query.QueryFixtures.provided;
import static io.runtime.orchestrator.query.QueryFixtures.settings;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import io.runtime.orchestrator.capability.DefaultCapabilityRegistry;
import io.runtime.orchestrator.endpoint.DefaultPluginEndpointDispatcher;
import io.runtime.orchestrator.endpoint.EndpointContract;
import io.runtime.orchestrator.endpoint.TenantGrantTable;
import io.runtime.orchestrator.endpoint.TestEndpointAccessPolicies;
import io.runtime.orchestrator.endpoint.TestEndpointCalls;
import io.runtime.orchestrator.endpoint.TestEndpointHandlers;
import io.runtime.orchestrator.persistence.OwnerPersistenceProvider;
import io.runtime.orchestrator.persistence.TenantScope;
import io.runtime.orchestrator.plugin.PluginRuntimeDescriptor;
import io.runtime.orchestrator.plugin.PluginRuntimeException;
import io.runtime.orchestrator.plugin.PluginRuntimeManager;
import io.runtime.orchestrator.plugin.TestPluginRuntimes;
import io.runtime.orchestrator.plugin.TestRanges;
import io.runtime.sdk.capability.QueryCapability;
import io.runtime.sdk.plugin.BrixHealth;
import io.runtime.sdk.plugin.BrixPlugin;
import io.runtime.sdk.plugin.PluginBootstrapContext;
import io.runtime.sdk.plugin.PluginContext;
import io.runtime.sdk.query.BrixQueryException;
import io.runtime.sdk.query.QueryClient;

/**
 * Query design §4 and §5.5 (root A-25, BRX-RS-LIFE-002): a plugin that writes only its manifest and code provides a
 * query, another plugin's endpoint calls it, and the query is published and closed with the Host's entries.
 */
class QueryPublicationTest {

    private static final Map<String, List<String>> TENANT_REQUEST =
        TestEndpointAccessPolicies.tenantOwner("1001", "100");

    private final QueryFixtures.FindThingHandler handler = new QueryFixtures.FindThingHandler();
    private final QueryRuntime queries = QueryRuntime.of(new QueryGateway(settings(Duration.ofSeconds(2)),
        new InProcessQueryTransport(new QueryFixtures.RecordingOwners(), QueryTracing.NOOP, Clock.systemUTC()),
        QueryTracing.NOOP, QueryMetrics.NOOP, Clock.systemUTC()));
    private final DefaultPluginEndpointDispatcher dispatcher = TestEndpointCalls.dispatcher(Duration.ofSeconds(5));

    @Test
    void anEndpointOfOnePluginReadsAnotherPluginsQuery() {
        PluginRuntimeManager manager = manager(new ProviderPlugin(handler), queries, List.of(PROVIDER, CONSUMER));

        start(manager, dispatcher);

        assertEquals(Map.of("id", "7", "name", "thing"),
            TestEndpointHandlers.body(dispatcher.invoke("GET", "/api/things/7", NO_BODY, Map.of(), TENANT_REQUEST,
                NO_TRACE)));
        assertEquals(TenantScope.tenant(100L), handler.scopes.get(0), "in the caller's tenant");
        assertEquals("1001", handler.seen.get(0).caller().principalId().orElseThrow(), "for the caller's user");
        assertTrue(manager.ready());
    }

    @Test
    void aRequiredQueryWhoseProviderDoesNotStartStopsTheHost() {
        PluginRuntimeManager manager = manager(new ProviderPlugin(null), queries, List.of(CONSUMER));

        PluginRuntimeException refused = assertThrows(PluginRuntimeException.class, () -> start(manager, dispatcher));

        assertTrue(refused.getMessage().contains("which no plugin on this host provides"), "root BRX-RS-BOOT-012");
    }

    @Test
    void aProviderThatIsNotReadyKeepsItsConsumerNotReadyAndStopsTheHost() {
        PluginRuntimeManager manager = manager(new ProviderPlugin(handler, BrixHealth.down("no connection")), queries,
            List.of(CONSUMER));

        IllegalStateException refused =
            assertThrows(IllegalStateException.class, () -> start(manager, dispatcher), "root BRX-RS-LIFE-002");

        assertEquals("Required Runtime Shell modules did not reach readiness; not ready: " + PROVIDER
            + " (no connection)", refused.getMessage());
    }

    @Test
    void anOptionalQueryWhoseProviderDoesNotStartIsAnsweredAsMissing() {
        PluginRuntimeManager manager = manager(new ProviderPlugin(null), queries, List.of(CONSUMER), consumer(false));

        start(manager, dispatcher);

        assertTrue(manager.ready());
        BrixQueryException missing = assertThrows(BrixQueryException.class,
            () -> dispatcher.invoke("GET", "/api/things/7", NO_BODY, Map.of(), TENANT_REQUEST, NO_TRACE));
        assertEquals(BrixQueryException.Code.PROVIDER_MISSING, missing.code());
    }

    @Test
    void stoppingTheHostClosesItsQueries() {
        PluginRuntimeManager manager = manager(new ProviderPlugin(handler), queries, List.of(PROVIDER, CONSUMER));
        start(manager, dispatcher);

        manager.stop();

        assertFalse(queries.requiredProvidersAvailable(consumer(true), id -> true));
    }

    @Test
    void aHostWithoutAHardCapDoesNotStartAPluginThatDeclaresQueries() {
        PluginRuntimeManager manager = manager(new ProviderPlugin(handler), QueryRuntime.unconfigured(),
            List.of(PROVIDER, CONSUMER));

        assertThrows(PluginRuntimeException.class, () -> start(manager, dispatcher));
        assertTrue(handler.seen.isEmpty());
    }

    private PluginRuntimeManager manager(ProviderPlugin provider, QueryRuntime runtime, List<String> required) {
        return manager(provider, runtime, required, consumer(true));
    }

    private PluginRuntimeManager manager(ProviderPlugin provider, QueryRuntime runtime, List<String> required,
            PluginRuntimeDescriptor consumer) {
        ConsumerPlugin consumerPlugin = new ConsumerPlugin();
        return TestPluginRuntimes.manager(
            () -> List.of(provider, consumerPlugin),
            plugin -> Optional.of(plugin == provider ? provider() : consumer),
            new DefaultCapabilityRegistry(),
            required,
            List::of,
            null,
            OwnerPersistenceProvider.none(),
            runtime);
    }

    private static PluginRuntimeDescriptor provider() {
        return PluginRuntimeDescriptor.builder(PROVIDER, "1.0.0", TestRanges.RUNTIME)
            .providedQuery(provided(QueryPolicies.ACCESS_DECLARED_CONSUMERS, QueryPolicies.SCOPE_CALLER_TENANT))
            .build();
    }

    private static PluginRuntimeDescriptor consumer(boolean queryRequired) {
        return PluginRuntimeDescriptor.builder(CONSUMER, "1.0.0", TestRanges.RUNTIME)
            .requiredCapabilities(List.of(QueryCapability.class.getName()))
            .consumedQuery(consumed(queryRequired, QueryPolicies.RETRY_NONE))
            .endpoint(new PluginRuntimeDescriptor.EndpointDeclaration("things.get", "GET", "/api/things/{id}",
                "things.get", TestEndpointAccessPolicies.tenantActor("test-consumer:thing:read"),
                new EndpointContract("brix://schemas/test-endpoints/thing-by-id-request/1.0.0",
                    "brix://schemas/test-endpoints/thing/1.0.0", 200)))
            .permission("test-consumer:thing:read", List.of(new TenantGrantTable.Grant("OWNER", "TENANT")))
            .build();
    }

    /** Provides the query; without a handler it binds nothing and does not start. */
    private record ProviderPlugin(QueryFixtures.FindThingHandler handler, BrixHealth health) implements BrixPlugin {

        ProviderPlugin(QueryFixtures.FindThingHandler handler) {
            this(handler, BrixHealth.up());
        }

        @Override
        public void configure(PluginBootstrapContext bootstrap) {
            if (handler != null) {
                bootstrap.bindQueryHandlerFactory("find-thing.v1", context -> handler);
            }
        }

        @Override
        public void onStart(PluginContext context) {
        }

        @Override
        public void onStop() {
        }
    }

    /** An endpoint that reads the provider's query. */
    private static final class ConsumerPlugin implements BrixPlugin {

        @Override
        public void configure(PluginBootstrapContext bootstrap) {
            bootstrap.bindEndpointHandlerFactory("things.get", context -> {
                QueryClient<QueryFixtures.FindThing, Optional<QueryFixtures.Thing>> things =
                    context.require(QueryCapability.class).client(FIND_THING);
                return TestEndpointHandlers.typed(invocation -> {
                    String id = invocation.body().get("id").asString();
                    String name = things.execute(new QueryFixtures.FindThing(id))
                        .map(QueryFixtures.Thing::name)
                        .orElse("none");
                    return Map.of("id", id, "name", name);
                });
            });
        }

        @Override
        public void onStart(PluginContext context) {
        }

        @Override
        public void onStop() {
        }

        @Override
        public BrixHealth health() {
            return BrixHealth.up();
        }
    }
}
