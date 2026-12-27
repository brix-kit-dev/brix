/*
 * Copyright 2026 Runtime SDK Authors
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
package io.runtime.orchestrator.plugin;

import static io.runtime.orchestrator.endpoint.TestEndpointCalls.NO_BODY;
import static io.runtime.orchestrator.endpoint.TestEndpointCalls.NO_TRACE;
import static io.runtime.orchestrator.plugin.TestPluginRuntimes.start;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import io.runtime.manifest.version.BrixRange;
import io.runtime.manifest.version.SemVer;
import io.runtime.orchestrator.capability.DefaultCapabilityRegistry;
import io.runtime.orchestrator.command.CommandProviders;
import io.runtime.orchestrator.command.CommandSender;
import io.runtime.orchestrator.endpoint.DefaultPluginEndpointDispatcher;
import io.runtime.orchestrator.endpoint.EndpointAccessDeniedException;
import io.runtime.orchestrator.endpoint.EndpointContract;
import io.runtime.orchestrator.endpoint.EndpointDispatchException;
import io.runtime.orchestrator.endpoint.EndpointPolicies;
import io.runtime.orchestrator.endpoint.EndpointResponse;
import io.runtime.orchestrator.endpoint.TenantGrantTable;
import io.runtime.orchestrator.endpoint.TestEndpointCalls;
import io.runtime.orchestrator.endpoint.TestEndpointHandlers;
import io.runtime.orchestrator.endpoint.TestEndpointAccessPolicies;
import io.runtime.orchestrator.event.PluginEventSubscribers;
import io.runtime.orchestrator.internalcontract.InternalContractBinder;
import io.runtime.orchestrator.internalcontract.TestInternalContracts;
import io.runtime.orchestrator.operational.OperationalModuleDescriptor;
import io.runtime.orchestrator.persistence.OwnerPersistenceProvider;
import io.runtime.orchestrator.query.InProcessQueryTransport;
import io.runtime.orchestrator.query.QueryGateway;
import io.runtime.orchestrator.query.QueryMetrics;
import io.runtime.orchestrator.query.QueryRuntime;
import io.runtime.orchestrator.query.QuerySettings;
import io.runtime.orchestrator.query.QueryTracing;
import io.runtime.orchestrator.task.TaskProvider;
import io.runtime.orchestrator.task.TaskProviders;
import io.runtime.sdk.capability.CommandCapability;
import io.runtime.sdk.capability.EventBusCapability;
import io.runtime.sdk.capability.PersistenceCapability;
import io.runtime.sdk.capability.QueryCapability;
import io.runtime.sdk.capability.registry.CapabilityDescriptor;
import io.runtime.sdk.event.EventReliability;
import io.runtime.sdk.internalcontract.InternalContractProvider;
import io.runtime.sdk.plugin.BrixHealth;
import io.runtime.sdk.plugin.BrixPlugin;
import io.runtime.sdk.plugin.CommandHandler;
import io.runtime.sdk.plugin.CommandInvocation;
import io.runtime.sdk.plugin.EndpointHandler;
import io.runtime.sdk.plugin.EventHandler;
import io.runtime.sdk.plugin.EventInvocation;
import io.runtime.sdk.plugin.HandlerFactory;
import io.runtime.sdk.plugin.ManagedTask;
import io.runtime.sdk.plugin.PluginBootstrapContext;
import io.runtime.sdk.plugin.PluginContext;
import io.runtime.sdk.plugin.PluginLifecycleState;
import io.runtime.sdk.plugin.TaskInvocation;
import io.runtime.sdk.query.ContractSchema;

class PluginRuntimeManagerTest {

    @Test
    void noPluginsStartsAndReportsEmptyRuntimeCollection() {
        PluginRuntimeManager manager = manager(List.of(), Map.of(), new DefaultCapabilityRegistry(), List.of());

        assertEquals(List.of(), start(manager));
        assertTrue(manager.ready());
        assertEquals(List.of(), manager.states());
    }

    @Test
    void aHostThatRequiresNoPluginIsNotReadyBeforeItHasStartedThem() {
        // Root BRX-RS-HOST-008: who consumes for the plugins asks once, when they are ready, and would keep an empty
        // list.
        PluginRuntimeManager manager = manager(List.of(), Map.of(), new DefaultCapabilityRegistry(), List.of());

        assertFalse(manager.ready());
        assertFalse(new PluginEventSubscribers(manager).ready());
        assertFalse(CommandProviders.of(manager).ready());

        start(manager);
        assertTrue(manager.ready());
        manager.stop();
        assertFalse(manager.ready());
    }

    @Test
    void whoAsksWhetherThePluginsAreReadyDoesNotWaitWhileTheyStart() {
        // The relay, the consumers and the management port ask, and a plugin may take long to start.
        RecordingPlugin plugin = new RecordingPlugin();
        PluginRuntimeManager manager = manager(
            List.of(plugin), Map.of(plugin, subscriber()), new DefaultCapabilityRegistry(), List.of("plugin-a"));
        plugin.eventHandlers.put("projection.v1", context -> new AcceptedHandler());
        List<Boolean> answers = new ArrayList<>();
        plugin.whileStarting = () ->
            answers.add(CompletableFuture.supplyAsync(manager::ready).orTimeout(5, TimeUnit.SECONDS).join());

        start(manager);

        assertEquals(List.of(false), answers);
        assertTrue(manager.ready());
    }

    @Test
    void requiredPluginProviderMissingFailsFast() {
        PluginRuntimeManager manager = manager(
            List.of(),
            Map.of(),
            new DefaultCapabilityRegistry(),
            List.of("required-plugin"));

        assertThrows(PluginRuntimeException.class, () -> start(manager));
        assertFalse(manager.ready());
    }

    @Test
    void manifestMissingFailsFastForDiscoveredProvider() {
        RecordingPlugin plugin = new RecordingPlugin();
        PluginRuntimeManager manager = manager(
            List.of(plugin),
            Map.of(),
            new DefaultCapabilityRegistry(),
            List.of());

        assertThrows(PluginRuntimeException.class, () -> start(manager));
    }

    @Test
    void duplicatePluginIdFailsFast() {
        RecordingPlugin first = new RecordingPlugin();
        RecordingPlugin second = new RecordingPlugin();
        PluginRuntimeDescriptor descriptor =
            PluginRuntimeDescriptor.builder("duplicate-plugin", "1.0.0", TestRanges.RUNTIME).build();
        PluginRuntimeManager manager = manager(
            List.of(first, second),
            Map.of(first, descriptor, second, descriptor),
            new DefaultCapabilityRegistry(),
            List.of());

        assertThrows(PluginRuntimeException.class, () -> start(manager));
    }

    @Test
    void requiredCapabilityMissingPreventsRequiredPluginReady() {
        RecordingPlugin plugin = new RecordingPlugin();
        PluginRuntimeManager manager = manager(
            List.of(plugin),
            Map.of(plugin, PluginRuntimeDescriptor.builder("plugin-a", "1.0.0", TestRanges.RUNTIME)
                .requiredCapabilities(List.of(TestCapability.class.getName()))
                .build()),
            new DefaultCapabilityRegistry(),
            List.of("plugin-a"));

        assertThrows(PluginRuntimeException.class, () -> start(manager));
        assertFalse(manager.ready());
        assertEquals(PluginLifecycleState.STOPPED, manager.states().get(0).lifecycleState());
    }

    @Test
    void aRequiredCapabilityIsMissingUnlessTheHostGivesItToThatPlugin() {
        // Root BRX-RS-CAP-005, BRX-RS-DATA-026: persistence, the event bus and commands are each plugin's own, queries
        // need the host's settings, the rest comes from the registry. A capability has one id on every host, the full
        // name of its contract's type: under its simple name or the provider's own name it is missing (D299).
        DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry();
        registry.register(TestCapability.class, new TestCapability() {
        }, CapabilityDescriptor.builder(TestCapability.class).name("test-capability").build());
        OwnerPersistenceProvider pluginAsOwn = new OwnerPersistenceProvider() {
            @Override
            public Optional<PersistenceCapability> forOwner(String ownerModuleId) {
                return given(ownerModuleId, mock(PersistenceCapability.class));
            }

            @Override
            public Optional<EventBusCapability> eventBusFor(String ownerModuleId) {
                return given(ownerModuleId, new NoEventBus());
            }

            @Override
            public Optional<CommandSender> commandBusFor(String ownerModuleId) {
                return given(ownerModuleId, mock(CommandSender.class));
            }

            private <T> Optional<T> given(String ownerModuleId, T capability) {
                return "plugin-a".equals(ownerModuleId) ? Optional.of(capability) : Optional.empty();
            }
        };
        QueryRuntime queries = QueryRuntime.of(new QueryGateway(QuerySettings.defaults(Duration.ofSeconds(5)),
            new InProcessQueryTransport(OwnerPersistenceProvider.none(), QueryTracing.NOOP, Clock.systemUTC()),
            QueryTracing.NOOP, QueryMetrics.NOOP, Clock.systemUTC()));

        for (Class<?> capability : List.of(PersistenceCapability.class, EventBusCapability.class,
                CommandCapability.class, QueryCapability.class, TestCapability.class)) {
            PluginRuntimeManager given = requiring("plugin-a", capability.getName(), registry, pluginAsOwn, queries);
            start(given);
            assertTrue(given.ready(), capability.getName());

            assertMissing(capability.getName(), requiring("plugin-b", capability.getName(),
                new DefaultCapabilityRegistry(), pluginAsOwn, QueryRuntime.unconfigured()));
        }
        for (String anotherName : List.of("PersistenceCapability", "EventBusCapability", "CommandCapability",
                "QueryCapability", "ExternalHttpCapability", "TestCapability", "test-capability")) {
            assertMissing(anotherName, requiring("plugin-a", anotherName, registry, pluginAsOwn, queries));
        }
    }

    private static void assertMissing(String capability, PluginRuntimeManager manager) {
        PluginRuntimeException refused = assertThrows(PluginRuntimeException.class, () -> start(manager), capability);
        assertTrue(refused.getMessage().contains("is missing required capabilities: [" + capability + "]"),
            refused.getMessage());
    }

    private static PluginRuntimeManager requiring(String pluginId, String capability,
            DefaultCapabilityRegistry registry, OwnerPersistenceProvider owners, QueryRuntime queries) {
        return TestPluginRuntimes.manager(
            () -> List.of(new RecordingPlugin()),
            plugin -> Optional.of(PluginRuntimeDescriptor.builder(pluginId, "1.0.0", TestRanges.RUNTIME)
                .requiredCapabilities(List.of(capability))
                .build()),
            registry,
            List.of(pluginId),
            List::of,
            null,
            owners,
            queries);
    }

    @Test
    void reliableEventPublisherWithoutOutboxFailsBeforeStart() {
        RecordingPlugin plugin = new RecordingPlugin();
        DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry();
        PluginRuntimeManager manager = manager(
            List.of(plugin),
            Map.of(plugin, PluginRuntimeDescriptor.builder("plugin-a", "1.0.0", TestRanges.RUNTIME)
                .requiredCapabilities(List.of(EventBusCapability.class.getName()))
                .eventPublication(new PluginRuntimeDescriptor.EventPublication("TenantFirstOwnerAccepted", "1.0.0", EventReliability.CRITICAL,
                    "brix://schemas/plugin-a/tenant-first-owner-accepted/1.0.0"))
                .build()),
            registry,
            List.of("plugin-a"));

        assertThrows(PluginRuntimeException.class, () -> start(manager));
        assertFalse(plugin.started);
        assertFalse(manager.ready());
    }

    @Test
    void reliableEventPublisherRequiresEventBusCapabilityDeclaration() {
        RecordingPlugin plugin = new RecordingPlugin();
        DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry();
        PluginRuntimeManager manager = manager(
            List.of(plugin),
            Map.of(plugin, PluginRuntimeDescriptor.builder("plugin-a", "1.0.0", TestRanges.RUNTIME)
                .data("platform_tenant", "platform_tenant_outbox", "platform_tenant_inbox")
                .eventPublication(new PluginRuntimeDescriptor.EventPublication("TenantFirstOwnerAccepted", "1.0.0", EventReliability.CRITICAL,
                    "brix://schemas/plugin-a/tenant-first-owner-accepted/1.0.0"))
                .build()),
            registry,
            List.of("plugin-a"));

        assertThrows(PluginRuntimeException.class, () -> start(manager));
        assertFalse(plugin.started);
        assertFalse(manager.ready());
    }

    @Test
    void aRequiredEventBusIsThePluginsOwnNeverOneTheRegistryHolds() {
        // D249, D259: the Host has no event bus of its own, so one in the registry satisfies no plugin.
        RecordingPlugin plugin = new RecordingPlugin();
        DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry();
        registry.register(EventBusCapability.class, new NoEventBus());
        PluginRuntimeManager manager = TestPluginRuntimes.manager(
            () -> List.of(plugin),
            candidate -> Optional.of(PluginRuntimeDescriptor.builder("plugin-a", "1.0.0", TestRanges.RUNTIME)
                .requiredCapabilities(List.of(EventBusCapability.class.getName()))
                .data("platform_tenant", "platform_tenant_outbox", "platform_tenant_inbox")
                .eventPublication(new PluginRuntimeDescriptor.EventPublication("TenantFirstOwnerAccepted", "1.0.0", EventReliability.CRITICAL,
                    "brix://schemas/plugin-a/tenant-first-owner-accepted/1.0.0"))
                .build()),
            registry,
            List.of("plugin-a"));

        PluginRuntimeException refused = assertThrows(PluginRuntimeException.class, () -> start(manager));
        assertTrue(refused.getMessage().contains("is missing required capabilities: ["
            + EventBusCapability.class.getName() + "]"), refused.getMessage());
        assertFalse(plugin.started);
        assertFalse(manager.ready());
    }

    @Test
    void reliableEventPublisherStartsWhenPolicyAndCapabilityAreReady() {
        RecordingPlugin plugin = new RecordingPlugin();
        DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry();
        PluginRuntimeManager manager = manager(
            List.of(plugin),
            Map.of(plugin, PluginRuntimeDescriptor.builder("plugin-a", "1.0.0", TestRanges.RUNTIME)
                .requiredCapabilities(List.of(EventBusCapability.class.getName()))
                .data("platform_tenant", "platform_tenant_outbox", "platform_tenant_inbox")
                .eventPublication(new PluginRuntimeDescriptor.EventPublication("TenantFirstOwnerAccepted", "1.0.0", EventReliability.CRITICAL,
                    "brix://schemas/plugin-a/tenant-first-owner-accepted/1.0.0"))
                .build()),
            registry,
            List.of("plugin-a"));

        start(manager);

        assertTrue(plugin.started);
        assertTrue(manager.ready());
    }

    @Test
    void aPublicationWhoseSchemaDoesNotCompileStopsThePluginBeforeItStarts() {
        // D239: the schema compiles when the plugin starts, never at its first event.
        RecordingPlugin plugin = new RecordingPlugin();
        PluginRuntimeManager manager = manager(
            List.of(plugin),
            Map.of(plugin, PluginRuntimeDescriptor.builder("plugin-a", "1.0.0", TestRanges.RUNTIME)
                .requiredCapabilities(List.of(EventBusCapability.class.getName()))
                .data("platform_tenant", "platform_tenant_outbox", "platform_tenant_inbox")
                .eventPublication(new PluginRuntimeDescriptor.EventPublication("BrokenPattern", "1.0.0", EventReliability.CRITICAL,
                    "brix://schemas/plugin-a/broken-pattern/1.0.0"))
                .build()),
            new DefaultCapabilityRegistry(),
            List.of("plugin-a"));

        PluginRuntimeException refused = assertThrows(PluginRuntimeException.class, () -> start(manager));
        assertTrue(refused.getMessage().contains("publication 'BrokenPattern': the schema "
            + "brix://schemas/plugin-a/broken-pattern/1.0.0 does not compile"), refused.getMessage());
        assertFalse(plugin.started);
        assertFalse(manager.ready());
    }

    @Test
    void aPluginWhoseMessagingTablesAreRefusedFailsBeforeItStarts() {
        // Kafka design §14 K19: a missing or incomplete outbox fails the plugin at start, not at its first event.
        RecordingPlugin plugin = new RecordingPlugin();
        DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry();
        List<String> checked = new ArrayList<>();
        OwnerPersistenceProvider persistence = new OwnerPersistenceProvider() {
            @Override
            public Optional<io.runtime.sdk.capability.PersistenceCapability> forOwner(String ownerModuleId) {
                return Optional.empty();
            }

            @Override
            public Optional<EventBusCapability> eventBusFor(String ownerModuleId) {
                return Optional.of(new NoEventBus());
            }

            @Override
            public void requireMessagingTables(String ownerModuleId) {
                checked.add(ownerModuleId);
                throw new IllegalStateException("plugin_a_outbox has no column seq");
            }
        };
        PluginRuntimeManager manager = TestPluginRuntimes.manager(
            () -> List.of(plugin),
            candidate -> Optional.of(PluginRuntimeDescriptor.builder("plugin-a", "1.0.0", TestRanges.RUNTIME)
                .requiredCapabilities(List.of(EventBusCapability.class.getName()))
                .data("plugin_a", "plugin_a_outbox", "")
                .eventPublication(new PluginRuntimeDescriptor.EventPublication("OrderPlaced", "1.0.0", EventReliability.CRITICAL,
                    "brix://schemas/plugin-a/order-placed/1.0.0"))
                .build()),
            registry,
            List.of("plugin-a"),
            List::of,
            TestInternalContracts.binder(registry),
            persistence);

        assertThrows(PluginRuntimeException.class, () -> start(manager));
        assertEquals(List.of("plugin-a"), checked);
        assertFalse(plugin.started);
        assertFalse(manager.ready());
    }

    @Test
    void eventSubscriberWithoutInboxFailsBeforeStart() {
        RecordingPlugin plugin = new RecordingPlugin();
        PluginRuntimeManager manager = manager(
            List.of(plugin),
            Map.of(plugin, PluginRuntimeDescriptor.builder("plugin-a", "1.0.0", TestRanges.RUNTIME)
                .data("platform_tenant", "platform_tenant_outbox", "")
                .eventSubscription(subscription("projection.v1"))
                .build()),
            new DefaultCapabilityRegistry(),
            List.of("plugin-a"));

        assertThrows(PluginRuntimeException.class, () -> start(manager));
        assertFalse(plugin.started);
        assertFalse(manager.ready());
    }

    @Test
    void aSubscriptionWithoutAnInboxToABestEffortEventTypeNeedsNoInboxTable() {
        // Root BRX-RS-MANIFEST-025: a BEST_EFFORT subscription may name the explicit no-durable-idempotency policy.
        RecordingPlugin plugin = new RecordingPlugin();
        plugin.eventHandlers.put("seen.v1", context -> new AcceptedHandler());
        PluginRuntimeManager manager = manager(
            List.of(plugin),
            Map.of(plugin, PluginRuntimeDescriptor.builder("plugin-a", "1.0.0", TestRanges.RUNTIME)
                .eventPublication(new PluginRuntimeDescriptor.EventPublication("MemberSeen", "1.0.0", EventReliability.BEST_EFFORT,
                    "brix://schemas/plugin-a/member-seen/1.0.0"))
                .eventSubscription(subscription("MemberSeen", "seen.v1", "plugin-a-owner", "event-standard",
                    "partition-serial", PluginRuntimeDescriptor.EventSubscription.NO_DURABLE_IDEMPOTENCY))
                .build()),
            new DefaultCapabilityRegistry(),
            List.of("plugin-a"));

        start(manager);

        assertTrue(plugin.started);
        assertEquals(1, manager.eventSubscribers("MemberSeen").size());
    }

    @Test
    void aSubscriptionWithoutAnInboxToACriticalEventTypeStopsThePluginBeforeItStarts() {
        RecordingPlugin plugin = new RecordingPlugin();
        plugin.eventHandlers.put("projection.v1", context -> new AcceptedHandler());
        PluginRuntimeManager manager = manager(
            List.of(plugin),
            Map.of(plugin, PluginRuntimeDescriptor.builder("plugin-a", "1.0.0", TestRanges.RUNTIME)
                .requiredCapabilities(List.of(EventBusCapability.class.getName()))
                .data("platform_tenant", "platform_tenant_outbox", "platform_tenant_inbox")
                .eventPublication(new PluginRuntimeDescriptor.EventPublication("TenantFirstOwnerAccepted", "1.0.0", EventReliability.CRITICAL,
                    "brix://schemas/plugin-a/tenant-first-owner-accepted/1.0.0"))
                .eventSubscription(subscription("TenantFirstOwnerAccepted", "projection.v1", "plugin-a-owner",
                    "event-standard", "partition-serial",
                    PluginRuntimeDescriptor.EventSubscription.NO_DURABLE_IDEMPOTENCY))
                .build()),
            new DefaultCapabilityRegistry(),
            List.of("plugin-a"));

        PluginRuntimeException refused = assertThrows(PluginRuntimeException.class, () -> start(manager));
        assertTrue(refused.getMessage().contains("keeps no inbox"), refused.getMessage());
        assertFalse(plugin.started);
    }

    @Test
    void aRetryPolicyTheRuntimeDoesNotKnowStopsThePluginBeforeItStarts() {
        // Kafka design §14 K20: a subscription names only policies of the platform's catalog, which take effect.
        RecordingPlugin plugin = new RecordingPlugin();
        plugin.eventHandlers.put("projection.v1", context -> new AcceptedHandler());
        PluginRuntimeManager manager = manager(
            List.of(plugin),
            Map.of(plugin, PluginRuntimeDescriptor.builder("plugin-a", "1.0.0", TestRanges.RUNTIME)
                .data("platform_tenant", "", "platform_tenant_inbox")
                .eventSubscription(subscription("TenantFirstOwnerAccepted", "projection.v1", "plugin-a-owner",
                    "retry-forever", "partition-serial", PluginRuntimeDescriptor.EventSubscription.PERSISTENT_INBOX))
                .build()),
            new DefaultCapabilityRegistry(),
            List.of("plugin-a"));

        PluginRuntimeException refused = assertThrows(PluginRuntimeException.class, () -> start(manager));
        assertTrue(refused.getMessage().contains("unknown retry policy 'retry-forever'"), refused.getMessage());
        assertFalse(plugin.started);
    }

    @Test
    void aConcurrencyPolicyTheRuntimeDoesNotKnowStopsThePluginBeforeItStarts() {
        RecordingPlugin plugin = new RecordingPlugin();
        plugin.eventHandlers.put("projection.v1", context -> new AcceptedHandler());
        PluginRuntimeManager manager = manager(
            List.of(plugin),
            Map.of(plugin, PluginRuntimeDescriptor.builder("plugin-a", "1.0.0", TestRanges.RUNTIME)
                .data("platform_tenant", "", "platform_tenant_inbox")
                .eventSubscription(subscription("TenantFirstOwnerAccepted", "projection.v1", "plugin-a-owner",
                    "event-standard", "ten-at-once", PluginRuntimeDescriptor.EventSubscription.PERSISTENT_INBOX))
                .build()),
            new DefaultCapabilityRegistry(),
            List.of("plugin-a"));

        PluginRuntimeException refused = assertThrows(PluginRuntimeException.class, () -> start(manager));
        assertTrue(refused.getMessage().contains("unknown concurrency policy 'ten-at-once'"), refused.getMessage());
    }

    @Test
    void aScopePolicyTheRuntimeDoesNotKnowStopsThePluginBeforeItStarts() {
        // Root BRX-RS-MANIFEST-026; standard-link plan D300. The second name is a registered cross-tenant access, whose
        // key the runtime binds for the tenant owner's subscription to the finished setup and for nobody else.
        for (String scope : List.of("member-projection-scope", "first-owner-invitee-setup-fanout")) {
            RecordingPlugin plugin = new RecordingPlugin();
            plugin.eventHandlers.put("projection.v1", context -> new AcceptedHandler());
            PluginRuntimeManager manager = manager(
                List.of(plugin),
                Map.of(plugin, PluginRuntimeDescriptor.builder("plugin-a", "1.0.0", TestRanges.RUNTIME)
                    .data("platform_tenant", "", "platform_tenant_inbox")
                    .eventSubscription(new PluginRuntimeDescriptor.EventSubscription("projection",
                        "TenantFirstOwnerAccepted", TestRanges.V1, "projection.v1", "event-standard",
                        PluginRuntimeDescriptor.EventSubscription.PERSISTENT_INBOX, scope, "event-standard",
                        "partition-serial", "plugin-a-owner"))
                    .build()),
                new DefaultCapabilityRegistry(),
                List.of("plugin-a"));

            PluginRuntimeException refused = assertThrows(PluginRuntimeException.class, () -> start(manager));
            assertTrue(refused.getMessage().contains("unknown scope policy '" + scope + "'"), refused.getMessage());
            assertFalse(plugin.started);
        }
    }

    @Test
    void aHandlerIdThatCannotNameAConsumerGroupStopsThePluginBeforeItStarts() {
        // Kafka design §14 K15: handler ids become consumer group names.
        RecordingPlugin plugin = new RecordingPlugin();
        plugin.eventHandlers.put("projection v1", context -> new AcceptedHandler());
        PluginRuntimeManager manager = manager(
            List.of(plugin),
            Map.of(plugin, PluginRuntimeDescriptor.builder("plugin-a", "1.0.0", TestRanges.RUNTIME)
                .data("platform_tenant", "", "platform_tenant_inbox")
                .eventSubscription(subscription("projection v1"))
                .build()),
            new DefaultCapabilityRegistry(),
            List.of("plugin-a"));

        PluginRuntimeException refused = assertThrows(PluginRuntimeException.class, () -> start(manager));
        assertTrue(refused.getMessage().contains("is not a legal name"), refused.getMessage());
    }

    @Test
    void twoPluginsThatPublishOneEventTypeAreBothRefused() {
        // Root BRX-RS-BOOT-005: an event type has one publisher; an ambiguous one fails every plugin it concerns.
        RecordingPlugin first = new RecordingPlugin();
        RecordingPlugin second = new RecordingPlugin();
        PluginRuntimeManager manager = manager(
            List.of(first, second),
            Map.of(first, publisher("plugin-a", "1.0.0"), second, publisher("plugin-b", "1.0.0")),
            new DefaultCapabilityRegistry(),
            List.of());

        start(manager);

        assertFalse(first.started);
        assertFalse(second.started);
    }

    @Test
    void aSubscriptionWhoseRangeDoesNotTakeThePublishedVersionStopsTheSubscriber() {
        RecordingPlugin publisher = new RecordingPlugin();
        RecordingPlugin subscriber = new RecordingPlugin();
        subscriber.eventHandlers.put("projection.v1", context -> new AcceptedHandler());
        PluginRuntimeManager manager = manager(
            List.of(publisher, subscriber),
            Map.of(publisher, publisher("plugin-a", "2.0.0"), subscriber, subscriber("plugin-a-owner")),
            new DefaultCapabilityRegistry(),
            List.of());

        start(manager);

        assertTrue(publisher.started);
        assertFalse(subscriber.started, "accepts >=1.0.0 <2.0.0 of an event published as 2.0.0");
    }

    @Test
    void aSubscriptionThatTrustsAnotherPublisherStopsTheSubscriber() {
        RecordingPlugin publisher = new RecordingPlugin();
        RecordingPlugin subscriber = new RecordingPlugin();
        subscriber.eventHandlers.put("projection.v1", context -> new AcceptedHandler());
        PluginRuntimeManager manager = manager(
            List.of(publisher, subscriber),
            Map.of(publisher, publisher("plugin-a", "1.0.0"), subscriber, subscriber("plugin-x-owner")),
            new DefaultCapabilityRegistry(),
            List.of());

        start(manager);

        assertTrue(publisher.started);
        assertFalse(subscriber.started, "trusts plugin-x, but plugin-a publishes the event type");
    }

    @Test
    void aProvidedCommandWithoutAHandlerStopsThePluginBeforeItStarts() {
        // Root BRX-RS-MANIFEST-013: a provided command needs its handler factory.
        RecordingPlugin plugin = new RecordingPlugin();
        PluginRuntimeManager manager = manager(
            List.of(plugin),
            Map.of(plugin, PluginRuntimeDescriptor.builder("plugin-a", "1.0.0", TestRanges.RUNTIME)
                .data("plugin_a", "", "plugin_a_inbox")
                .providedCommand(declared("ReserveStock", "reserve-stock.v1", "brix://schemas/plugin-a/reserve-stock/1.0.0"))
                .build()),
            new DefaultCapabilityRegistry(),
            List.of("plugin-a"));

        PluginRuntimeException refused = assertThrows(PluginRuntimeException.class, () -> start(manager));
        assertTrue(refused.getMessage().contains("provided command"), refused.getMessage());
        assertFalse(plugin.started);
    }

    @Test
    void aProvidedCommandNamesTheCommandPolicies() {
        // Standard-link plan D101: commands have policy names of their own, like queries and tasks.
        RecordingPlugin provider = commandProvider();

        start(managerProviding(provider, "command-transient-retry", "command-standard", "command-key"));

        assertTrue(provider.started);
    }

    @Test
    void aProvidedCommandThatNamesAnEventPolicyIsRefusedWithWhatACommandNames() {
        // Standard-link plan D101: the event names are no aliases for a command, and the refusal says what to name.
        assertCommandRefused("event-standard", "command-standard", "command-key",
            "names unknown retry policy 'event-standard'; a command names [command-transient-retry]");
        assertCommandRefused("command-transient-retry", "event-standard", "command-key",
            "names unknown timeout policy 'event-standard'; a command names [command-standard]");
        assertCommandRefused("command-transient-retry", "command-standard", "persistent-inbox",
            "names unknown idempotency policy 'persistent-inbox'; a command names [command-key]");
    }

    private void assertCommandRefused(String retry, String timeout, String idempotency, String expected) {
        RecordingPlugin provider = commandProvider();
        PluginRuntimeException refused = assertThrows(PluginRuntimeException.class,
            () -> start(managerProviding(provider, retry, timeout, idempotency)));
        assertTrue(refused.getMessage().contains("Plugin 'plugin-a' command 'ReserveStock' " + expected),
            refused.getMessage());
        assertFalse(provider.started);
    }

    private static RecordingPlugin commandProvider() {
        RecordingPlugin provider = new RecordingPlugin();
        provider.commandHandlers.put("reserve-stock.v1", context -> new ReserveStockHandler());
        return provider;
    }

    private PluginRuntimeManager managerProviding(RecordingPlugin provider, String retry, String timeout,
            String idempotency) {
        return manager(
            List.of(provider),
            Map.of(provider, PluginRuntimeDescriptor.builder("plugin-a", "1.0.0", TestRanges.RUNTIME)
                .data("plugin_a", "", "plugin_a_inbox")
                .providedCommand(new PluginRuntimeDescriptor.ProvidedCommand("ReserveStock", "reserve-stock.v1", retry,
                    timeout, "partition-serial", "command-envelope", "declared-consumers", idempotency,
                    "brix://schemas/plugin-a/reserve-stock/1.0.0"))
                .build()),
            new DefaultCapabilityRegistry(),
            List.of("plugin-a"));
    }

    @Test
    void aCommandHandlerTakesTheRequestTypeOfTheSchemaThePluginDeclares() {
        // Standard-link plan queue item 20, D171: like a query handler's types, a command handler's payload type
        // carries the request schema the manifest declares.
        RecordingPlugin provider = commandProvider();
        PluginRuntimeManager manager = managerDeclaring(provider, "brix://schemas/plugin-a/reserve-stock/1.0.0");

        start(manager);

        assertTrue(provider.started);
        assertEquals(ReserveStockHandler.ReserveStock.class,
            manager.commandProvider("ReserveStock").orElseThrow().payloadType());
    }

    @Test
    void aCommandHandlerOfAnotherSchemaThanThePluginDeclaresStopsThePlugin() {
        RecordingPlugin provider = commandProvider();
        PluginRuntimeManager manager = managerDeclaring(provider, "brix://schemas/plugin-a/reserve-stock/2.0.0");

        PluginRuntimeException refused = assertThrows(PluginRuntimeException.class, () -> start(manager));

        assertEquals("The request type " + ReserveStockHandler.ReserveStock.class.getName()
            + " of command ReserveStock in plugin 'plugin-a' carries schema "
            + "brix://schemas/plugin-a/reserve-stock/1.0.0, but the manifest declares "
            + "brix://schemas/plugin-a/reserve-stock/2.0.0; contract types are generated from the declared schemas",
            refused.getMessage());
        assertFalse(manager.ready());
    }

    @Test
    void aCommandHandlerWhoseRequestTypeCarriesNoSchemaStopsThePlugin() {
        RecordingPlugin provider = new RecordingPlugin();
        provider.commandHandlers.put("reserve-stock.v1", context -> new ReserveHandler());
        PluginRuntimeManager manager = managerDeclaring(provider, "brix://schemas/plugin-a/reserve-stock/1.0.0");

        PluginRuntimeException refused = assertThrows(PluginRuntimeException.class, () -> start(manager));

        assertTrue(refused.getMessage().contains(ReserveHandler.Reserve.class.getName() + " of command ReserveStock in "
            + "plugin 'plugin-a' carries schema none, but the manifest declares"), refused.getMessage());
        assertFalse(manager.ready());
    }

    @Test
    void eachCommandHandlerIsCheckedAgainstTheCommandItIsBoundFor() {
        // Two commands of one plugin, each with a request type of its own: a handler is held to its own command only.
        RecordingPlugin provider = new RecordingPlugin();
        provider.commandHandlers.put("reserve-stock.v1", context -> new ReserveStockHandler());
        provider.commandHandlers.put("release-stock.v1", context -> new ReleaseStockHandler());
        PluginRuntimeManager manager = managerDeclaring(provider,
            declared("ReserveStock", "reserve-stock.v1", "brix://schemas/plugin-a/reserve-stock/1.0.0"),
            declared("ReleaseStock", "release-stock.v1", "brix://schemas/plugin-a/release-stock/1.0.0"));

        start(manager);

        assertTrue(provider.started);
        assertEquals(ReleaseStockHandler.ReleaseStock.class,
            manager.commandProvider("ReleaseStock").orElseThrow().payloadType());
    }

    private PluginRuntimeManager managerDeclaring(RecordingPlugin provider, String requestSchemaRef) {
        return managerDeclaring(provider, declared("ReserveStock", "reserve-stock.v1", requestSchemaRef));
    }

    private PluginRuntimeManager managerDeclaring(RecordingPlugin provider,
            PluginRuntimeDescriptor.ProvidedCommand... commands) {
        PluginRuntimeDescriptor.Builder descriptor =
            PluginRuntimeDescriptor.builder("plugin-a", "1.0.0", TestRanges.RUNTIME)
            .data("plugin_a", "", "plugin_a_inbox");
        for (PluginRuntimeDescriptor.ProvidedCommand command : commands) {
            descriptor.providedCommand(command);
        }
        return manager(List.of(provider), Map.of(provider, descriptor.build()), new DefaultCapabilityRegistry(),
            List.of("plugin-a"));
    }

    private static PluginRuntimeDescriptor.ProvidedCommand declared(String commandType, String handlerId,
            String requestSchemaRef) {
        return new PluginRuntimeDescriptor.ProvidedCommand(commandType, handlerId, "command-transient-retry",
            "command-standard", "partition-serial", "command-envelope", "declared-consumers", "command-key",
            requestSchemaRef);
    }

    @Test
    void aPluginThatRequiresACommandNoPluginProvidesIsRefused() {
        // Root BRX-RS-MESSAGE-010: every command resolves to one owner at startup.
        RecordingPlugin plugin = new RecordingPlugin();
        PluginRuntimeManager manager = manager(
            List.of(plugin),
            Map.of(plugin, PluginRuntimeDescriptor.builder("plugin-a", "1.0.0", TestRanges.RUNTIME)
                .data("plugin_a", "plugin_a_outbox", "")
                .consumedCommand(new PluginRuntimeDescriptor.ConsumedCommand("ReserveStock", TestRanges.V1, true))
                .build()),
            new DefaultCapabilityRegistry(),
            List.of("plugin-a"));

        PluginRuntimeException refused = assertThrows(PluginRuntimeException.class, () -> start(manager));
        assertTrue(refused.getMessage().contains("no plugin on this host provides"), refused.getMessage());
    }

    @Test
    void aConsumerThatSendsAnotherVersionThanTheProviderTakesIsRefused() {
        RecordingPlugin provider = commandProvider();
        RecordingPlugin consumer = new RecordingPlugin();
        PluginRuntimeManager manager = manager(
            List.of(provider, consumer),
            Map.of(provider, PluginRuntimeDescriptor.builder("plugin-p", "1.0.0", TestRanges.RUNTIME)
                    .data("plugin_p", "", "plugin_p_inbox")
                    .providedCommand(declared("ReserveStock", "reserve-stock.v1",
                        "brix://schemas/plugin-a/reserve-stock/1.0.0"))
                    .build(),
                consumer, PluginRuntimeDescriptor.builder("plugin-c", "1.0.0", TestRanges.RUNTIME)
                    .data("plugin_c", "plugin_c_outbox", "")
                    .consumedCommand(
                        new PluginRuntimeDescriptor.ConsumedCommand("ReserveStock",
                            BrixRange.parse(">=2.0.0 <3.0.0"), false))
                    .build()),
            new DefaultCapabilityRegistry(),
            List.of());

        start(manager);

        assertTrue(provider.started);
        assertFalse(consumer.started);
        assertEquals(SemVer.parse("1.0.0"),
            manager.commandProvider("ReserveStock").orElseThrow().command().version());
        assertEquals(ReserveStockHandler.ReserveStock.class,
            manager.commandProvider("ReserveStock").orElseThrow().payloadType());
    }

    @Test
    void anIdempotencyPolicyTheRuntimeDoesNotKnowStopsThePluginBeforeItStarts() {
        // Root BRX-RS-MANIFEST-026: a policy reference must resolve.
        RecordingPlugin plugin = new RecordingPlugin();
        plugin.eventHandlers.put("projection.v1", context -> new AcceptedHandler());
        PluginRuntimeManager manager = manager(
            List.of(plugin),
            Map.of(plugin, PluginRuntimeDescriptor.builder("plugin-a", "1.0.0", TestRanges.RUNTIME)
                .data("platform_tenant", "platform_tenant_outbox", "platform_tenant_inbox")
                .eventSubscription(subscription("TenantFirstOwnerAccepted", "projection.v1", "plugin-a-owner",
                    "event-standard", "partition-serial", "at-most-once"))
                .build()),
            new DefaultCapabilityRegistry(),
            List.of("plugin-a"));

        PluginRuntimeException refused = assertThrows(PluginRuntimeException.class, () -> start(manager));
        assertTrue(refused.getMessage().contains("at-most-once"), refused.getMessage());
        assertFalse(plugin.started);
    }

    @Test
    void aSubscriptionIsServedByTheHandlerItsFactoryCreatedWithThePayloadTypeItNames() {
        RecordingPlugin plugin = new RecordingPlugin();
        plugin.eventHandlers.put("projection.v1", context -> new AcceptedHandler());
        PluginRuntimeManager manager = manager(
            List.of(plugin), Map.of(plugin, subscriber()), new DefaultCapabilityRegistry(), List.of("plugin-a"));
        PluginEventSubscribers delivery = new PluginEventSubscribers(manager);
        assertFalse(delivery.ready(), "the relay delivers nothing before the plugins start");

        start(manager);

        assertTrue(delivery.ready());
        List<PluginRuntimeManager.EventSubscriber> subscribers = manager.eventSubscribers("TenantFirstOwnerAccepted");
        assertEquals(1, subscribers.size());
        assertEquals("plugin-a", subscribers.get(0).pluginId());
        assertTrue(subscribers.get(0).handler().handler() instanceof AcceptedHandler);
        assertEquals(Accepted.class, subscribers.get(0).handler().payloadType());
    }

    @Test
    void aBrokerLearnsEveryDeclaredSubscriptionAndPublishedEventType() {
        // Kafka design §4.2, §4.4: the runtime creates one consumer per subscription and a topic per event type.
        RecordingPlugin plugin = new RecordingPlugin();
        plugin.eventHandlers.put("projection.v1", context -> new AcceptedHandler());
        PluginRuntimeDescriptor descriptor = PluginRuntimeDescriptor.builder("plugin-a", "1.0.0", TestRanges.RUNTIME)
            .requiredCapabilities(List.of(EventBusCapability.class.getName()))
            .data("platform_tenant", "platform_tenant_outbox", "platform_tenant_inbox")
            .eventPublication(new PluginRuntimeDescriptor.EventPublication("TenantFirstOwnerAccepted", "1.0.0", EventReliability.CRITICAL,
                "brix://schemas/plugin-a/tenant-first-owner-accepted/1.0.0"))
            .eventSubscription(subscription("projection.v1"))
            .build();
        PluginRuntimeManager manager = manager(
            List.of(plugin), Map.of(plugin, descriptor), new DefaultCapabilityRegistry(), List.of("plugin-a"));
        PluginEventSubscribers declared = new PluginEventSubscribers(manager);

        start(manager);

        assertEquals(Set.of("TenantFirstOwnerAccepted"), declared.publishedEventTypes());
        assertEquals(1, declared.subscriptions().size());
        assertEquals("plugin-a", declared.subscriptions().get(0).pluginId());
        assertEquals("projection.v1", declared.subscriptions().get(0).subscription().handlerId());
        assertTrue(declared.subscriptions().get(0).handler().handler() instanceof AcceptedHandler);
    }

    @Test
    void aHandlerThatDoesNotNameItsPayloadTypeStopsThePlugin() {
        RecordingPlugin plugin = new RecordingPlugin();
        plugin.eventHandlers.put("projection.v1", context -> invocation -> CompletableFuture.completedFuture(null));
        PluginRuntimeManager manager = manager(
            List.of(plugin), Map.of(plugin, subscriber()), new DefaultCapabilityRegistry(), List.of("plugin-a"));

        assertThrows(PluginRuntimeException.class, () -> start(manager));
        assertFalse(manager.ready());
    }

    @Test
    void aHandlerWhosePayloadTypeNoPayloadDecodesToStopsThePlugin() {
        // Item 16 of the 22 (D412): every one of its messages would be parked, from the first on.
        RecordingPlugin plugin = new RecordingPlugin();
        plugin.eventHandlers.put("projection.v1", context -> new CountedHandler());
        PluginRuntimeManager manager = manager(
            List.of(plugin), Map.of(plugin, subscriber()), new DefaultCapabilityRegistry(), List.of("plugin-a"));

        PluginRuntimeException refused = assertThrows(PluginRuntimeException.class, () -> start(manager));

        assertTrue(refused.getMessage().startsWith("Event handler 'projection.v1' of plugin 'plugin-a'")
            && refused.getMessage().contains(CountedHandler.Counted.class.getName()), refused.getMessage());
        assertFalse(manager.ready());
    }

    @Test
    void aHandlerWhosePayloadTypeOnlyLacksMembersStartsWithItsPlugin() {
        // The check at the start reads an empty payload; what is missing in it says nothing about the type.
        for (EventHandler<?> handler : List.of(new NumberedHandler(), new CheckedHandler())) {
            RecordingPlugin plugin = new RecordingPlugin();
            plugin.eventHandlers.put("projection.v1", context -> handler);
            PluginRuntimeManager manager = manager(
                List.of(plugin), Map.of(plugin, subscriber()), new DefaultCapabilityRegistry(), List.of("plugin-a"));

            start(manager);

            assertTrue(manager.ready(), handler.getClass().getName());
        }
    }

    @Test
    void aCommandHandlerWhosePayloadTypeNoPayloadDecodesToStopsThePlugin() {
        RecordingPlugin provider = new RecordingPlugin();
        provider.commandHandlers.put("reserve-stock.v1", context -> new ReserveUnreadHandler());
        PluginRuntimeManager manager = managerDeclaring(provider, "brix://schemas/plugin-a/reserve-stock/1.0.0");

        PluginRuntimeException refused = assertThrows(PluginRuntimeException.class, () -> start(manager));

        assertTrue(refused.getMessage().startsWith("Command handler 'reserve-stock.v1' of plugin 'plugin-a'"),
            refused.getMessage());
        assertFalse(manager.ready());
    }

    @Test
    void aSubscriptionWithoutAHandlerFactoryStopsThePluginBeforeItStarts() {
        RecordingPlugin plugin = new RecordingPlugin();
        PluginRuntimeManager manager = manager(
            List.of(plugin), Map.of(plugin, subscriber()), new DefaultCapabilityRegistry(), List.of("plugin-a"));

        assertThrows(PluginRuntimeException.class, () -> start(manager));
        assertTrue(plugin.configured);
        assertFalse(plugin.started);
        assertFalse(manager.ready());
    }

    @Test
    void startsRequiredPluginWhenCapabilitiesArePresent() {
        RecordingPlugin plugin = new RecordingPlugin();
        DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry();
        registry.register(TestCapability.class, new TestCapability() {
        });
        PluginRuntimeManager manager = manager(
            List.of(plugin),
            Map.of(plugin, PluginRuntimeDescriptor.builder("plugin-a", "1.0.0", TestRanges.RUNTIME)
                .requiredCapabilities(List.of(TestCapability.class.getName()))
                .build()),
            registry,
            List.of("plugin-a"));

        List<PluginRuntimeState> states = start(manager);

        assertTrue(plugin.started);
        assertTrue(manager.ready());
        assertEquals(PluginLifecycleState.STARTED, states.get(0).lifecycleState());
        assertTrue(states.get(0).ready());
    }

    @Test
    void requiredPluginStartFailureFailsFastAndStopsPlugin() {
        RecordingPlugin plugin = new RecordingPlugin();
        plugin.failOnStart = true;
        PluginRuntimeManager manager = manager(
            List.of(plugin),
            Map.of(plugin, PluginRuntimeDescriptor.builder("plugin-a", "1.0.0", TestRanges.RUNTIME).build()),
            new DefaultCapabilityRegistry(),
            List.of("plugin-a"));

        assertThrows(PluginRuntimeException.class, () -> start(manager));
        assertTrue(plugin.stopped);
        assertEquals(PluginLifecycleState.STOPPED, manager.states().get(0).lifecycleState());
    }

    @Test
    void requiredPluginDownHealthBlocksReadiness() {
        RecordingPlugin plugin = new RecordingPlugin();
        plugin.health = BrixHealth.down("down");
        PluginRuntimeManager manager = manager(
            List.of(plugin),
            Map.of(plugin, PluginRuntimeDescriptor.builder("plugin-a", "1.0.0", TestRanges.RUNTIME).build()),
            new DefaultCapabilityRegistry(),
            List.of("plugin-a"));

        assertThrows(PluginRuntimeException.class, () -> start(manager));
        assertFalse(manager.ready());
        assertEquals(PluginLifecycleState.STOPPED, manager.states().get(0).lifecycleState());
    }

    @Test
    void optionalPluginFailureDoesNotBlockHostReadiness() {
        RecordingPlugin plugin = new RecordingPlugin();
        plugin.failOnStart = true;
        PluginRuntimeManager manager = manager(
            List.of(plugin),
            Map.of(plugin, PluginRuntimeDescriptor.builder("optional-plugin", "1.0.0", TestRanges.RUNTIME).build()),
            new DefaultCapabilityRegistry(),
            List.of());

        start(manager);

        assertTrue(manager.ready());
        assertEquals(PluginLifecycleState.STOPPED, manager.states().get(0).lifecycleState());
    }

    @Test
    void publishesEndpointSnapshotAfterPluginStart() {
        RecordingPlugin plugin = new RecordingPlugin();
        plugin.endpointId = "tenant.list";
        DefaultPluginEndpointDispatcher dispatcher = TestEndpointCalls.dispatcher(java.time.Duration.ofSeconds(30));
        PluginRuntimeManager manager = TestPluginRuntimes.manager(
            () -> List.of(plugin),
            candidate -> Optional.of(PluginRuntimeDescriptor.builder("plugin-a", "1.0.0", TestRanges.RUNTIME)
                .endpoint(tenantList("tenant.list"))
                .permission("tenant:admin:read", List.of(new TenantGrantTable.Grant("OWNER", "TENANT")))
                .build()),
            new DefaultCapabilityRegistry(),
            List.of("plugin-a"));

        start(manager, dispatcher);

        assertEquals("plugin-a", plugin.endpointContext.pluginIdentity().pluginId(),
            "the endpoint's factory got the plugin's own context (root BRX-RS-MANIFEST-019)");
        assertEquals(1, dispatcher.routes().size());
        EndpointAccessDeniedException denied = assertThrows(
            EndpointAccessDeniedException.class,
            () -> dispatcher.invoke("GET", "/api/v1/tenants", NO_BODY, Map.of(), Map.of(), NO_TRACE));
        assertEquals(401, denied.status());
        assertAnsweredThing(dispatcher.invoke("GET", "/api/v1/tenants", NO_BODY, Map.of(),
            TestEndpointAccessPolicies.tenantOwner("1001", "42"), NO_TRACE));
    }

    @Test
    void anEndpointIsBoundByTheHandlerIdItsRouteNames() {
        RecordingPlugin plugin = new RecordingPlugin();
        plugin.endpointId = "tenants.list-handler";
        DefaultPluginEndpointDispatcher dispatcher = TestEndpointCalls.dispatcher(java.time.Duration.ofSeconds(30));
        PluginRuntimeManager manager = TestPluginRuntimes.manager(
            () -> List.of(plugin),
            candidate -> Optional.of(PluginRuntimeDescriptor.builder("plugin-a", "1.0.0", TestRanges.RUNTIME)
                .endpoint(tenantList("tenants.list-handler"))
                .permission("tenant:admin:read", List.of(new TenantGrantTable.Grant("OWNER", "TENANT")))
                .build()),
            new DefaultCapabilityRegistry(),
            List.of("plugin-a"));

        start(manager, dispatcher);

        assertAnsweredThing(dispatcher.invoke("GET", "/api/v1/tenants", NO_BODY, Map.of(),
            TestEndpointAccessPolicies.tenantOwner("1001", "42"), NO_TRACE));
    }

    @Test
    void anEndpointWithoutItsHandlerFactoryStopsThePlugin() {
        // Root BRX-RS-MANIFEST-026, BOOT-005, GOVERNANCE-021: a declared endpoint nobody serves would answer 404.
        RecordingPlugin plugin = new RecordingPlugin();
        DefaultPluginEndpointDispatcher dispatcher = TestEndpointCalls.dispatcher(java.time.Duration.ofSeconds(30));
        PluginRuntimeManager manager = TestPluginRuntimes.manager(
            () -> List.of(plugin),
            candidate -> Optional.of(PluginRuntimeDescriptor.builder("plugin-a", "1.0.0", TestRanges.RUNTIME)
                .endpoint(tenantList("tenants.list-handler"))
                .permission("tenant:admin:read", List.of())
                .build()),
            new DefaultCapabilityRegistry(),
            List.of("plugin-a"));

        PluginRuntimeException refused = assertThrows(PluginRuntimeException.class, () -> start(manager, dispatcher));

        assertEquals("Plugin 'plugin-a' binds no handler factory for its endpoint(s) [tenants.list-handler]",
            refused.getMessage());
        assertFalse(plugin.started, "the plugin is refused before it starts");
        assertFalse(manager.ready());
        assertTrue(dispatcher.routes().isEmpty());
    }

    @Test
    void invalidTenantGrantStopsStartupBeforePluginStartAndPublication() {
        RecordingPlugin plugin = new RecordingPlugin();
        plugin.endpointId = "tenant.list";
        DefaultPluginEndpointDispatcher dispatcher = TestEndpointCalls.dispatcher(java.time.Duration.ofSeconds(30));
        PluginRuntimeManager manager = TestPluginRuntimes.manager(
            () -> List.of(plugin),
            candidate -> Optional.of(PluginRuntimeDescriptor.builder("plugin-a", "1.0.0", TestRanges.RUNTIME)
                .endpoint(tenantList("tenant.list"))
                .permission("tenant:admin:read", List.of(new TenantGrantTable.Grant("CUSTOMER", "TENANT")))
                .build()),
            new DefaultCapabilityRegistry(),
            List.of("plugin-a"));

        EndpointDispatchException invalid =
            assertThrows(EndpointDispatchException.class, () -> start(manager, dispatcher));

        assertTrue(invalid.getMessage().contains("Subject roles may only receive SELF"), invalid.getMessage());
        assertFalse(plugin.started, "plugins must not start after a failed B2 grant check");
        assertTrue(dispatcher.routes().isEmpty());
    }

    @Test
    void pluginHandlerBindingWaitsUntilAfterHostB2Preparation() {
        RecordingPlugin plugin = new RecordingPlugin();
        plugin.endpointId = "tenant.list";
        PluginRuntimeManager manager = manager(
            List.of(plugin),
            Map.of(plugin, PluginRuntimeDescriptor.builder("plugin-a", "1.0.0", TestRanges.RUNTIME)
                .endpoint(tenantList("tenant.list"))
                .build()),
            new DefaultCapabilityRegistry(),
            List.of("plugin-a"));

        manager.prepare();

        assertFalse(plugin.configured);
        assertEquals(1, manager.preparedRouteDeclarations().size());
        manager.startPrepared();
        assertTrue(plugin.configured);
    }

    @Test
    void prepareBindsPluginProvidedInternalContract() {
        RecordingPlugin plugin = new RecordingPlugin();
        DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry();
        Runnable ownerCapability = () -> { };
        registry.register(Runnable.class, ownerCapability);
        InternalContractBinder binder =
            TestInternalContracts.binder(registry);
        PluginRuntimeManager manager = TestPluginRuntimes.manager(
            () -> List.of(plugin),
            candidate -> Optional.of(PluginRuntimeDescriptor.builder("plugin-a", "1.0.0", TestRanges.RUNTIME)
                .providedInternalContract(runnableContract())
                .build()),
            registry,
            List.of("plugin-a"),
            () -> List.of(ownerCapabilityProvider()),
            binder);

        manager.prepare();
        binder.activateAndFreeze();

        assertEquals(ownerCapability, binder.require(requirement(), Runnable.class));
    }

    @Test
    void aPluginThatIsLeftOutProvidesNoInternalContract() {
        // Root BRX-RS-BOOT-012: what a plugin provides is gone with it, so no code of it runs.
        DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry();
        InternalContractBinder binder = TestInternalContracts.binder(registry);
        PluginRuntimeManager manager = TestPluginRuntimes.manager(
            () -> List.of(new RecordingPlugin()),
            candidate -> Optional.of(PluginRuntimeDescriptor.builder("plugin-a", "1.0.0", TestRanges.RUNTIME)
                .requiredCapabilities(List.of(TestCapability.class.getName()))
                .providedInternalContract(runnableContract())
                .build()),
            registry,
            List.of(),
            () -> List.of(bootstrap -> {
                throw new AssertionError("a plugin that is left out binds nothing");
            }),
            binder);

        assertEquals(PluginLifecycleState.STOPPED, manager.prepare().get(0).lifecycleState());
        binder.activateAndFreeze();

        assertEquals("internal_contract.provider_missing", assertThrows(
            io.runtime.orchestrator.operational.OperationalRuntimeException.class,
            () -> binder.require(requirement(), Runnable.class)).diagnosticCode());
    }

    @Test
    void aPluginThatDeclaresTheEventBusGetsItsOwnInItsContracts() {
        // D125: a contract publishes through the bus the plugin's handlers get, not the Host's.
        List<EventBusCapability> received = new ArrayList<>();
        EventBusCapability ownerBus = new NoEventBus();
        PluginRuntimeManager manager = contractProvider(true, ownerBus, received);

        manager.prepare();
        binderOf(manager).activateAndFreeze();

        assertSame(ownerBus, io.runtime.orchestrator.query.QuerySideEffects.unwrap(received.get(0)));
    }

    @Test
    void aPluginThatDoesNotDeclareTheEventBusGetsNoneInItsContracts() {
        List<EventBusCapability> received = new ArrayList<>();
        PluginRuntimeManager manager = contractProvider(false, new NoEventBus(), received);

        manager.prepare();
        io.runtime.orchestrator.operational.OperationalRuntimeException refused = assertThrows(
            io.runtime.orchestrator.operational.OperationalRuntimeException.class, binderOf(manager)::activateAndFreeze);

        assertEquals("internal_contract.owner_capability_undeclared",
            ((io.runtime.orchestrator.operational.OperationalRuntimeException) refused.getCause()).diagnosticCode());
        assertEquals(List.of(), received);
    }

    private final java.util.Map<PluginRuntimeManager, InternalContractBinder> binders = new java.util.HashMap<>();

    private InternalContractBinder binderOf(PluginRuntimeManager manager) {
        return binders.get(manager);
    }

    /** A plugin that provides one contract whose factory asks for the event bus; the Host has a bus of its own too. */
    private PluginRuntimeManager contractProvider(boolean declaresEventBus, EventBusCapability ownerBus,
            List<EventBusCapability> received) {
        RecordingPlugin plugin = new RecordingPlugin();
        DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry();
        registry.register(EventBusCapability.class, new NoEventBus());
        io.runtime.orchestrator.persistence.OwnerPersistenceProvider persistence =
            new io.runtime.orchestrator.persistence.OwnerPersistenceProvider() {
                @Override
                public Optional<io.runtime.sdk.capability.PersistenceCapability> forOwner(String ownerModuleId) {
                    return Optional.empty();
                }

                @Override
                public Optional<EventBusCapability> eventBusFor(String ownerModuleId) {
                    return "plugin-a".equals(ownerModuleId) ? Optional.of(ownerBus) : Optional.empty();
                }
            };
        InternalContractBinder binder =
            TestInternalContracts.binder(registry, persistence);
        PluginRuntimeDescriptor.Builder descriptor =
            PluginRuntimeDescriptor.builder("plugin-a", "1.0.0", TestRanges.RUNTIME)
            .providedInternalContract(runnableContract());
        if (declaresEventBus) {
            descriptor.requiredCapabilities(List.of(EventBusCapability.class.getName()));
        }
        InternalContractProvider provider = bootstrap -> bootstrap.bind("test.contract", Runnable.class, context -> {
            received.add(context.requireOwnerCapability(EventBusCapability.class));
            return () -> { };
        });
        PluginRuntimeManager manager = TestPluginRuntimes.manager(
            () -> List.of(plugin),
            candidate -> Optional.of(descriptor.build()),
            registry,
            List.of("plugin-a"),
            () -> List.of(provider),
            binder,
            persistence);
        binders.put(manager, binder);
        return manager;
    }

    /** An event bus that takes nothing. */
    private static final class NoEventBus implements EventBusCapability {

        @Override
        public void publishIntegration(io.runtime.sdk.event.IntegrationEvent event) {
            throw new UnsupportedOperationException();
        }
    }

    @Test
    void aTaskWithAPolicyTheRuntimeDoesNotKnowStopsThePluginBeforeItStarts() {
        // Root BRX-RS-MANIFEST-026; standard-link plan L6.2: every task policy resolves at startup.
        RecordingPlugin plugin = new RecordingPlugin();
        plugin.tasks.put("heartbeat.v1", context -> new HeartbeatTask());
        PluginRuntimeManager manager = manager(List.of(plugin),
            Map.of(plugin, taskDescriptor("task-forever")), new DefaultCapabilityRegistry(), List.of("plugin-a"));

        PluginRuntimeException refused = assertThrows(PluginRuntimeException.class, () -> start(manager));
        assertTrue(refused.getMessage().contains("retry"), refused.getMessage());
        assertFalse(plugin.started);
    }

    @Test
    void aDeclaredTaskWithoutItsFactoryStopsThePlugin() {
        RecordingPlugin plugin = new RecordingPlugin();
        PluginRuntimeManager manager = manager(List.of(plugin),
            Map.of(plugin, taskDescriptor("task-no-retry")), new DefaultCapabilityRegistry(), List.of("plugin-a"));

        PluginRuntimeException refused = assertThrows(PluginRuntimeException.class, () -> start(manager));
        assertTrue(refused.getMessage().contains("does not bind"), refused.getMessage());
    }

    @Test
    void theTasksOfStartedPluginsAreOfferedToTheSchedulerOnceTheEntriesArePublished() {
        RecordingPlugin plugin = new RecordingPlugin();
        HeartbeatTask heartbeat = new HeartbeatTask();
        plugin.tasks.put("heartbeat.v1", context -> heartbeat);
        PluginRuntimeManager manager = manager(List.of(plugin),
            Map.of(plugin, taskDescriptor("task-no-retry")), new DefaultCapabilityRegistry(), List.of("plugin-a"));

        manager.prepare();
        manager.startPrepared();
        assertFalse(manager.taskProviders().ready(), "no task runs before the host's entries are published");
        manager.markPublished();

        TaskProviders providers = manager.taskProviders();
        assertTrue(providers.ready());
        assertEquals(1, providers.tasks().size());
        TaskProvider provider = providers.tasks().get(0);
        assertEquals("plugin-a", provider.moduleId());
        assertEquals("heartbeat", provider.declaration().taskId());
        assertSame(heartbeat, provider.task());
    }

    private static PluginRuntimeDescriptor taskDescriptor(String retryPolicy) {
        return PluginRuntimeDescriptor.builder("plugin-a", "1.0.0", TestRanges.RUNTIME)
            .providedTask(new PluginRuntimeDescriptor.ProvidedTask("heartbeat", "heartbeat.v1", "task-platform",
                "plugin-service", "every:PT1H", "task-standard", "task-no-overlap", retryPolicy, "task-instance-local",
                PluginRuntimeDescriptor.ProvidedTask.TRANSACTION_NONE))
            .build();
    }

    static final class HeartbeatTask implements ManagedTask {
        @Override
        public CompletionStage<Void> execute(TaskInvocation invocation) {
            return CompletableFuture.completedFuture(null);
        }
    }

    @Test
    void aTypedEndpointWhoseSchemaIsNotOnTheClassPathStopsThePlugin() {
        // Root BRX-RS-MANIFEST-018; standard-link plan L7.2: the runtime checks typed requests against their schema.
        TypedPlugin missing = new TypedPlugin();
        PluginRuntimeManager refused = manager(List.of(missing), Map.of(missing, typedDescriptor(
            "brix://schemas/test-endpoints/absent/1.0.0")), new DefaultCapabilityRegistry(), List.of("plugin-t"));

        PluginRuntimeException failure = assertThrows(PluginRuntimeException.class, () -> start(refused));
        assertTrue(failure.getMessage().contains("request schema"), failure.getMessage());

        TypedPlugin present = new TypedPlugin();
        PluginRuntimeManager started = manager(List.of(present), Map.of(present, typedDescriptor(
            "brix://schemas/test-endpoints/create-thing-request/1.0.0")), new DefaultCapabilityRegistry(),
            List.of("plugin-t"));
        start(started);
        assertTrue(started.ready());
    }

    @Test
    void anEndpointWhoseAnswerHoldsACredentialCannotHaveItsResultsReplayed() {
        // Standard-link plan point 10a, idempotency design §4.6, D74: the runtime would keep the answer.
        TypedPlugin credential = new TypedPlugin();
        PluginRuntimeManager refused = manager(List.of(credential), Map.of(credential, replayedDescriptor(
            "brix://schemas/test-endpoints/session/1.0.0")), new DefaultCapabilityRegistry(), List.of("plugin-t"));

        PluginRuntimeException failure = assertThrows(PluginRuntimeException.class, () -> start(refused));
        assertTrue(failure.getMessage().contains("session/1.0.0/properties/token"), failure.getMessage());
    }

    @Test
    void anEndpointWhoseHandlerNamesNoRequestTypeStopsThePlugin() {
        // Root BRX-RS-MANIFEST-018, MANIFEST-022; convergence list point 45k-2b-3: the runtime reads the request into
        // the type the handler's class names, and a lambda's class names none.
        RecordingPlugin plugin = new RecordingPlugin();
        plugin.endpointId = "tenant.list";
        plugin.endpointHandler = (EndpointHandler<Void, String>) invocation -> CompletableFuture.completedFuture("ok");
        PluginRuntimeManager refused = manager(List.of(plugin), Map.of(plugin,
            PluginRuntimeDescriptor.builder("plugin-a", "1.0.0", TestRanges.RUNTIME)
                .endpoint(tenantList("tenant.list"))
                .permission("tenant:admin:read", List.of())
                .build()), new DefaultCapabilityRegistry(), List.of("plugin-a"));

        PluginRuntimeException failure = assertThrows(PluginRuntimeException.class, () -> start(refused));
        assertTrue(failure.getMessage().startsWith(
            "Plugin 'plugin-a' endpoint 'tenant.list' has a handler whose class names no request type"),
            failure.getMessage());
    }

    @Test
    void anEndpointThatAnswersNoBodyStopsThePluginWithoutItsResponseSchema() {
        // Root BRX-RS-MANIFEST-017, MANIFEST-018; convergence list point 45k-2a: an answer without a body still names
        // its schema, and the schema is there.
        TypedPlugin missing = new TypedPlugin();
        PluginRuntimeManager refused = manager(List.of(missing), Map.of(missing, noContentDescriptor(
            "brix://schemas/test-endpoints/absent/1.0.0")), new DefaultCapabilityRegistry(), List.of("plugin-t"));

        PluginRuntimeException failure = assertThrows(PluginRuntimeException.class, () -> start(refused));
        assertTrue(failure.getMessage().contains("endpoint 'plugin-t.create.v1' names the response schema "
            + "'brix://schemas/test-endpoints/absent/1.0.0', which is not on its class path"), failure.getMessage());

        TypedPlugin present = new TypedPlugin();
        PluginRuntimeManager started = manager(List.of(present), Map.of(present, noContentDescriptor(
            "brix://schemas/test-endpoints/no-content/1.0.0")), new DefaultCapabilityRegistry(), List.of("plugin-t"));
        start(started);
        assertTrue(started.ready());
    }

    @Test
    void aPluginCannotOpenAnEndpointThePlatformHasNotApproved() {
        // Root BRX-RS-SECURITY-001, S-1; standard-link plan D300.
        TypedPlugin plugin = new TypedPlugin();
        PluginRuntimeManager refused = manager(List.of(plugin), Map.of(plugin,
            PluginRuntimeDescriptor.builder("plugin-t", "1.0.0", TestRanges.RUNTIME).endpoint(
                new PluginRuntimeDescriptor.EndpointDeclaration("plugin-t.create.v1", "GET",
                "/api/plugin-t/things", "plugin-t.create.v1", TestEndpointAccessPolicies.anonymous(),
                new EndpointContract("brix://schemas/test-endpoints/create-thing-request/1.0.0",
                    "brix://schemas/test-endpoints/thing/1.0.0", 200)))
            .build()), new DefaultCapabilityRegistry(), List.of("plugin-t"));

        EndpointDispatchException failure = assertThrows(EndpointDispatchException.class, () -> start(refused));
        assertTrue(failure.getMessage().contains("plugin-t.create.v1"), failure.getMessage());
        assertTrue(failure.getMessage().contains("not on the platform's list"), failure.getMessage());
    }

    @Test
    void aPluginRouteUnderTheOperationalNamespaceStopsTheHost() {
        // Root BRX-RS-LAYER-017, MANIFEST-023; standard-link plan L7.4.
        TypedPlugin plugin = new TypedPlugin();
        PluginRuntimeManager refused = manager(List.of(plugin), Map.of(plugin,
            PluginRuntimeDescriptor.builder("plugin-t", "1.0.0", TestRanges.RUNTIME)
            .endpoint(new PluginRuntimeDescriptor.EndpointDeclaration("plugin-t.create.v1", "POST",
                "/api/Platform/things", "plugin-t.create.v1",
                TestEndpointAccessPolicies.tenantActor("plugin-t:thing:create"),
                new EndpointContract("brix://schemas/test-endpoints/create-thing-request/1.0.0",
                    "brix://schemas/test-endpoints/thing/1.0.0", 201)))
            .permission("plugin-t:thing:create", List.of())
            .build()), new DefaultCapabilityRegistry(), List.of("plugin-t"));

        io.runtime.orchestrator.endpoint.EndpointDispatchException failure =
            assertThrows(io.runtime.orchestrator.endpoint.EndpointDispatchException.class, () -> start(refused));
        assertTrue(failure.getMessage().contains("/api/platform/**"), failure.getMessage());
    }

    @Test
    void aPluginCallsOnlyTheExternalServicesItDeclaresAndNoneOnThisHost() {
        // Root BRX-RS-ERROR-014, A-11; standard-link plan L8.1, L8.3.
        io.runtime.orchestrator.external.ExternalHttpRuntime external =
            new io.runtime.orchestrator.external.ExternalHttpRuntime(
                io.runtime.orchestrator.external.ExternalServiceDirectory.of(
                    Map.of("billing", "https://203.0.113.10", "self", "https://127.0.0.1:8443"), false),
                new io.runtime.orchestrator.external.ExternalHttpGateway(
                    new io.runtime.orchestrator.external.ExternalHttpProperties().limits(),
                    new io.runtime.orchestrator.external.JdkExternalHttpTransport(),
                    new io.runtime.orchestrator.external.ExternalTargetPolicy(List.of()),
                    io.runtime.orchestrator.external.ExternalHttpTracing.NOOP,
                    io.runtime.orchestrator.external.ExternalHttpMetrics.NOOP), () -> false);
        ExternalPlugin billing = new ExternalPlugin("billing");

        PluginRuntimeManager started = externalManager(billing, external);
        start(started);

        assertTrue(started.ready());
        assertEquals("billing", billing.service.id());
        io.runtime.sdk.capability.BrixExternalHttpException undeclared = assertThrows(
            io.runtime.sdk.capability.BrixExternalHttpException.class, () -> billing.capability.service("payroll"));
        assertEquals(io.runtime.sdk.capability.BrixExternalHttpException.Code.UNDECLARED_SERVICE, undeclared.code());

        PluginRuntimeException refused = assertThrows(PluginRuntimeException.class,
            () -> start(externalManager(new ExternalPlugin("self"), external)));
        assertTrue(messages(refused).contains("resolves to this host"), messages(refused));
    }

    private static PluginRuntimeManager externalManager(ExternalPlugin plugin,
            io.runtime.orchestrator.external.ExternalHttpRuntime external) {
        DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry();
        return new PluginRuntimeManager(
            () -> List.of(plugin),
            candidate -> Optional.of(PluginRuntimeDescriptor.builder("plugin-x", "1.0.0", TestRanges.RUNTIME)
                .requiredCapabilities(List.of(io.runtime.sdk.capability.ExternalHttpCapability.class.getName()))
                .externalService(new io.runtime.orchestrator.external.ExternalServiceDeclaration(plugin.serviceId,
                    plugin.serviceId, "none", "external-default", "external-no-retry", "external-standard"))
                .build()),
            registry,
            List.of("plugin-x"),
            List::of,
            TestInternalContracts.binder(registry),
            io.runtime.orchestrator.persistence.OwnerPersistenceProvider.none(),
            io.runtime.orchestrator.query.QueryRuntime.unconfigured(),
            new io.runtime.orchestrator.task.TaskProperties().limits(),
            external,
            () -> true);
    }

    private static String messages(Throwable failure) {
        StringBuilder text = new StringBuilder();
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            text.append(cause.getMessage()).append(" | ");
        }
        return text.toString();
    }

    /** A plugin that takes its external calls when it starts. */
    static final class ExternalPlugin implements BrixPlugin {

        final String serviceId;
        io.runtime.sdk.capability.ExternalHttpCapability capability;
        io.runtime.sdk.capability.ExternalHttpCapability.ExternalService service;

        ExternalPlugin(String serviceId) {
            this.serviceId = serviceId;
        }

        @Override
        public void configure(PluginBootstrapContext bootstrap) {
        }

        @Override
        public void onStart(PluginContext context) {
            capability = context.require(io.runtime.sdk.capability.ExternalHttpCapability.class);
            service = capability.service(serviceId);
        }

        @Override
        public void onStop() {
        }

        @Override
        public BrixHealth health() {
            return BrixHealth.up();
        }
    }

    private static PluginRuntimeDescriptor typedDescriptor(String requestSchemaRef) {
        return PluginRuntimeDescriptor.builder("plugin-t", "1.0.0", TestRanges.RUNTIME)
            .endpoint(new PluginRuntimeDescriptor.EndpointDeclaration("plugin-t.create.v1", "POST",
                "/api/plugin-t/things", "plugin-t.create.v1",
                TestEndpointAccessPolicies.tenantActor("plugin-t:thing:create"),
                new EndpointContract(requestSchemaRef, "brix://schemas/test-endpoints/thing/1.0.0", 201)))
            .permission("plugin-t:thing:create", List.of())
            .build();
    }

    private static PluginRuntimeDescriptor replayedDescriptor(String responseSchemaRef) {
        return PluginRuntimeDescriptor.builder("plugin-t", "1.0.0", TestRanges.RUNTIME)
            .endpoint(new PluginRuntimeDescriptor.EndpointDeclaration("plugin-t.create.v1", "POST", "/api/test/things",
                "plugin-t.create.v1", TestEndpointAccessPolicies.tenantActor("plugin-t:thing:create"),
                new EndpointContract("brix://schemas/test-endpoints/create-thing-request/1.0.0", responseSchemaRef, 201,
                    EndpointPolicies.TIMEOUT_DEFAULT,
                    new EndpointContract.Replay("plugin-t.create.v1", java.time.Duration.ofHours(24)))))
            .permission("plugin-t:thing:create", List.of())
            .build();
    }

    private static PluginRuntimeDescriptor noContentDescriptor(String responseSchemaRef) {
        return PluginRuntimeDescriptor.builder("plugin-t", "1.0.0", TestRanges.RUNTIME)
            .endpoint(new PluginRuntimeDescriptor.EndpointDeclaration("plugin-t.create.v1", "POST",
                "/api/plugin-t/things", "plugin-t.create.v1",
                TestEndpointAccessPolicies.tenantActor("plugin-t:thing:create"),
                new EndpointContract("brix://schemas/test-endpoints/create-thing-request/1.0.0", responseSchemaRef,
                    204)))
            .permission("plugin-t:thing:create", List.of())
            .build();
    }

    /** An endpoint that takes no parameters and answers with a thing. */
    private static PluginRuntimeDescriptor.EndpointDeclaration tenantList(String handlerId) {
        return new PluginRuntimeDescriptor.EndpointDeclaration("tenant.list", "GET", "/api/v1/tenants", handlerId,
            TestEndpointAccessPolicies.tenantActor("tenant:admin:read"), new EndpointContract(
                "brix://schemas/test-endpoints/no-request/1.0.0", "brix://schemas/test-endpoints/thing/1.0.0", 200));
    }

    /** What the recording plugin's endpoint answers through the runtime: its thing, checked, with 200. */
    private static void assertAnsweredThing(EndpointResponse answer) {
        assertEquals(200, answer.status());
        assertEquals("t-1", answer.body().get("id").asString());
    }

    /** A plugin with one endpoint, which answers with the thing it created. */
    static final class TypedPlugin implements BrixPlugin {

        @Override
        public void configure(PluginBootstrapContext bootstrap) {
            bootstrap.bindEndpointHandlerFactory("plugin-t.create.v1", context ->
                TestEndpointHandlers.typed(invocation -> Map.of("id", "t-1", "name", "x")));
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

    private PluginRuntimeManager manager(
            List<BrixPlugin> plugins,
            Map<BrixPlugin, PluginRuntimeDescriptor> descriptors,
            DefaultCapabilityRegistry registry,
            List<String> requiredPlugins) {
        return TestPluginRuntimes.manager(
            () -> plugins,
            plugin -> Optional.ofNullable(descriptors.get(plugin)),
            registry,
            requiredPlugins,
            List::of,
            null,
            ownerBuses(descriptors.values()));
    }

    /** Gives every plugin that declares the event bus its own, as the persistence adapter does (D249). */
    private static OwnerPersistenceProvider ownerBuses(java.util.Collection<PluginRuntimeDescriptor> descriptors) {
        return new OwnerPersistenceProvider() {
            @Override
            public Optional<io.runtime.sdk.capability.PersistenceCapability> forOwner(String ownerModuleId) {
                return Optional.empty();
            }

            @Override
            public Optional<EventBusCapability> eventBusFor(String ownerModuleId) {
                return descriptors.stream()
                    .filter(descriptor -> descriptor.identity().pluginId().equals(ownerModuleId))
                    .filter(PluginRuntimeManagerTest::declaresEventBus)
                    .findFirst()
                    .map(descriptor -> new NoEventBus());
            }
        };
    }

    private static boolean declaresEventBus(PluginRuntimeDescriptor descriptor) {
        return descriptor.requiredCapabilities().contains(EventBusCapability.class.getName())
            || descriptor.optionalCapabilities().contains(EventBusCapability.class.getName());
    }

    private static PluginRuntimeDescriptor.ProvidedInternalContract runnableContract() {
        return new PluginRuntimeDescriptor.ProvidedInternalContract("test.contract", Runnable.class.getName(), "1.0.0",
            "test.provider", "plugin-a", Set.of());
    }

    private InternalContractProvider ownerCapabilityProvider() {
        return bootstrap -> bootstrap.bind(
            "test.contract",
            Runnable.class,
            context -> context.requireOwnerCapability(Runnable.class));
    }

    private OperationalModuleDescriptor.RequiredInternalContract requirement() {
        return new OperationalModuleDescriptor.RequiredInternalContract(
            "test.contract",
            Runnable.class.getName(),
            TestRanges.V1,
            true,
            "contract.test");
    }

    interface TestCapability {
    }

    private static PluginRuntimeDescriptor publisher(String pluginId, String version) {
        return PluginRuntimeDescriptor.builder(pluginId, "1.0.0", TestRanges.RUNTIME)
            .requiredCapabilities(List.of(EventBusCapability.class.getName()))
            .data(pluginId.replace('-', '_'), pluginId.replace('-', '_') + "_outbox", "")
            .eventPublication(new PluginRuntimeDescriptor.EventPublication("OrderPlaced", version,
                EventReliability.CRITICAL, "brix://schemas/" + pluginId + "/order-placed/" + version))
            .build();
    }

    private static PluginRuntimeDescriptor subscriber(String publisherPolicyRef) {
        return PluginRuntimeDescriptor.builder("plugin-s", "1.0.0", TestRanges.RUNTIME)
            .data("plugin_s", "", "plugin_s_inbox")
            .eventSubscription(subscription("OrderPlaced", "projection.v1", publisherPolicyRef, "event-standard",
                "partition-serial", PluginRuntimeDescriptor.EventSubscription.PERSISTENT_INBOX))
            .build();
    }

    /** A subscription to TenantFirstOwnerAccepted under the platform's policies. */
    private static PluginRuntimeDescriptor.EventSubscription subscription(String handlerId) {
        return subscription("TenantFirstOwnerAccepted", handlerId, "plugin-a-owner", "event-standard",
            "partition-serial", PluginRuntimeDescriptor.EventSubscription.PERSISTENT_INBOX);
    }

    private static PluginRuntimeDescriptor.EventSubscription subscription(String eventType, String handlerId,
            String publisher, String retry, String concurrency, String idempotency) {
        return new PluginRuntimeDescriptor.EventSubscription("projection", eventType, TestRanges.V1, handlerId, retry,
            idempotency, "event-envelope", "event-standard", concurrency, publisher);
    }

    private static PluginRuntimeDescriptor subscriber() {
        return PluginRuntimeDescriptor.builder("plugin-a", "1.0.0", TestRanges.RUNTIME)
            .data("platform_tenant", "platform_tenant_outbox", "platform_tenant_inbox")
            .eventSubscription(subscription("projection.v1"))
            .build();
    }

    record Accepted(Long tenantId) {
    }

    static final class AcceptedHandler implements EventHandler<Accepted> {
        @Override
        public CompletionStage<Void> handle(EventInvocation<Accepted> invocation) {
            return CompletableFuture.completedFuture(null);
        }
    }

    /** Its payload type is set member by member: a count that did not come would stay 0. */
    static final class CountedHandler implements EventHandler<CountedHandler.Counted> {
        static final class Counted {
            public int count;
        }

        @Override
        public CompletionStage<Void> handle(EventInvocation<Counted> invocation) {
            return CompletableFuture.completedFuture(null);
        }
    }

    /** Without its number there is no payload. */
    static final class NumberedHandler implements EventHandler<NumberedHandler.Numbered> {
        record Numbered(long tenantId, boolean accepted) {
        }

        @Override
        public CompletionStage<Void> handle(EventInvocation<Numbered> invocation) {
            return CompletableFuture.completedFuture(null);
        }
    }

    /** Its payload type checks its members itself. */
    static final class CheckedHandler implements EventHandler<CheckedHandler.Checked> {
        record Checked(String orderId) {
            Checked {
                if (orderId == null) {
                    throw new IllegalArgumentException("orderId is required");
                }
            }
        }

        @Override
        public CompletionStage<Void> handle(EventInvocation<Checked> invocation) {
            return CompletableFuture.completedFuture(null);
        }
    }

    static final class ReserveUnreadHandler implements CommandHandler<ReserveUnreadHandler.Reserve> {
        @ContractSchema("brix://schemas/plugin-a/reserve-stock/1.0.0")
        static final class Reserve {
            public int count;
        }

        @Override
        public CompletionStage<Void> handle(CommandInvocation<Reserve> invocation) {
            return CompletableFuture.completedFuture(null);
        }
    }

    static final class ReserveHandler implements CommandHandler<ReserveHandler.Reserve> {

        record Reserve(String sku) {
        }

        @Override
        public CompletionStage<Void> handle(CommandInvocation<Reserve> invocation) {
            return CompletableFuture.completedFuture(null);
        }
    }

    /** A handler of the request type a generator writes from the declared schema. */
    static final class ReserveStockHandler implements CommandHandler<ReserveStockHandler.ReserveStock> {

        @ContractSchema("brix://schemas/plugin-a/reserve-stock/1.0.0")
        record ReserveStock(String sku) {
        }

        @Override
        public CompletionStage<Void> handle(CommandInvocation<ReserveStock> invocation) {
            return CompletableFuture.completedFuture(null);
        }
    }

    /** A handler of another command's generated request type. */
    static final class ReleaseStockHandler implements CommandHandler<ReleaseStockHandler.ReleaseStock> {

        @ContractSchema("brix://schemas/plugin-a/release-stock/1.0.0")
        record ReleaseStock(String sku) {
        }

        @Override
        public CompletionStage<Void> handle(CommandInvocation<ReleaseStock> invocation) {
            return CompletableFuture.completedFuture(null);
        }
    }

    static final class RecordingPlugin implements BrixPlugin {

        private final Map<String, HandlerFactory<? extends EventHandler<?>>> eventHandlers = new LinkedHashMap<>();
        private final Map<String, HandlerFactory<? extends CommandHandler<?>>> commandHandlers = new LinkedHashMap<>();
        private final Map<String, HandlerFactory<? extends ManagedTask>> tasks = new LinkedHashMap<>();

        private boolean started;
        private boolean configured;
        private boolean stopped;
        private boolean failOnStart;
        private Runnable whileStarting = () -> { };
        private BrixHealth health = BrixHealth.up();
        private String endpointId;
        private EndpointHandler<?, ?> endpointHandler =
            TestEndpointHandlers.typed(invocation -> Map.of("id", "t-1", "name", "tenants"));
        private PluginContext endpointContext;

        @Override
        public void configure(PluginBootstrapContext bootstrap) {
            configured = true;
            if (endpointId != null) {
                bootstrap.bindEndpointHandlerFactory(endpointId, context -> {
                    endpointContext = context;
                    return endpointHandler;
                });
            }
            eventHandlers.forEach(bootstrap::bindEventHandlerFactory);
            commandHandlers.forEach(bootstrap::bindCommandHandlerFactory);
            tasks.forEach(bootstrap::bindTaskFactory);
        }

        @Override
        public void onStart(PluginContext context) {
            if (failOnStart) {
                throw new IllegalStateException("start failed");
            }
            whileStarting.run();
            started = true;
        }

        @Override
        public void onStop() {
            stopped = true;
        }

        @Override
        public BrixHealth health() {
            return health;
        }
    }
}
