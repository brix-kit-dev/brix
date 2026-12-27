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

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import io.runtime.orchestrator.query.QuerySideEffects;
import io.runtime.orchestrator.capability.DefaultCapabilityRegistry;
import io.runtime.orchestrator.command.CommandProviders;
import io.runtime.orchestrator.command.CommandSender;
import io.runtime.orchestrator.command.OutgoingCommand;
import io.runtime.orchestrator.persistence.OwnerPersistenceProvider;
import io.runtime.orchestrator.persistence.RecordingPersistence;
import io.runtime.orchestrator.persistence.TenantScope;
import io.runtime.orchestrator.persistence.TenantScopes;
import io.runtime.sdk.capability.CommandCapability;
import io.runtime.sdk.capability.EventBusCapability;
import io.runtime.sdk.capability.PersistenceCapability;
import io.runtime.sdk.capability.StateStoreCapability;
import io.runtime.sdk.capability.registry.CapabilityDescriptor;
import io.runtime.sdk.command.CommandType;
import io.runtime.sdk.event.IntegrationEvent;
import io.runtime.sdk.query.ContractSchema;

class DefaultPluginContextTest {

    @Test
    void returnsOnlyManifestDeclaredRequiredCapability() {
        TestCapability capability = new TestCapability() {
        };
        DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry();
        registry.register(TestCapability.class, capability);
        DefaultPluginContext context = TestPluginRuntimes.context(
            PluginRuntimeDescriptor.builder("plugin-a", "1.0.0", TestRanges.RUNTIME)
                .requiredCapabilities(List.of(TestCapability.class.getName()))
                .build(),
            registry);

        assertSame(capability, context.require(TestCapability.class));
        assertThrows(PluginRuntimeException.class, () -> context.find(TestCapability.class));
    }

    @Test
    void aCapabilityDeclaredUnderAnotherNameIsNotDeclared() {
        // Root BRX-RS-CAP-005: a capability has one id on every host, the full name of its contract's type (D299).
        DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry();
        registry.register(TestCapability.class, new TestCapability() {
        }, CapabilityDescriptor.builder(TestCapability.class).name("test-capability").build());

        for (String name : List.of(TestCapability.class.getSimpleName(), "test-capability")) {
            DefaultPluginContext context = TestPluginRuntimes.context(
                PluginRuntimeDescriptor.builder("plugin-a", "1.0.0", TestRanges.RUNTIME)
                    .requiredCapabilities(List.of(name))
                    .optionalCapabilities(List.of(name))
                    .build(),
                registry);

            assertThrows(PluginRuntimeException.class, () -> context.require(TestCapability.class), name);
            assertThrows(PluginRuntimeException.class, () -> context.find(TestCapability.class), name);
        }
    }

    @Test
    void optionalCapabilityCanBeAbsentWhenDeclared() {
        DefaultPluginContext context = TestPluginRuntimes.context(
            PluginRuntimeDescriptor.builder("plugin-a", "1.0.0", TestRanges.RUNTIME)
                .optionalCapabilities(List.of(TestCapability.class.getName()))
                .build(),
            new DefaultCapabilityRegistry());

        assertTrue(context.find(TestCapability.class).isEmpty());
    }

    @Test
    void rejectsUndeclaredCapabilityAccess() {
        DefaultPluginContext context = TestPluginRuntimes.context(
            PluginRuntimeDescriptor.builder("plugin-a", "1.0.0", TestRanges.RUNTIME).build(),
            new DefaultCapabilityRegistry());

        assertThrows(PluginRuntimeException.class, () -> context.require(TestCapability.class));
        assertThrows(PluginRuntimeException.class, () -> context.find(TestCapability.class));
    }

    @Test
    void persistenceIsResolvedForThePluginOwner() {
        RecordingPersistence persistence = new RecordingPersistence();
        DefaultPluginContext context = TestPluginRuntimes.context(
            PluginRuntimeDescriptor.builder("plugin-a", "1.0.0", TestRanges.RUNTIME)
                .requiredCapabilities(List.of(PersistenceCapability.class.getName()))
                .build(),
            new DefaultCapabilityRegistry(),
            owner -> "plugin-a".equals(owner) ? Optional.of(persistence) : Optional.empty());

        assertSame(persistence, context.require(PersistenceCapability.class));
    }

    @Test
    void theKeysOfAPluginAreWithinTheTenantOfTheCall() {
        // Multi-tenant T-14: the platform adds the tenant, the plugin cannot leave it out (D417).
        StateStoreCapability host = mock(StateStoreCapability.class);
        DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry();
        registry.register(StateStoreCapability.class, host);
        DefaultPluginContext required = TestPluginRuntimes.context(
            PluginRuntimeDescriptor.builder("plugin-a", "1.0.0", TestRanges.RUNTIME)
                .requiredCapabilities(List.of(StateStoreCapability.class.getName())).build(), registry);
        DefaultPluginContext optional = TestPluginRuntimes.context(
            PluginRuntimeDescriptor.builder("plugin-b", "1.0.0", TestRanges.RUNTIME)
                .optionalCapabilities(List.of(StateStoreCapability.class.getName())).build(), registry);

        TenantScopes.within(TenantScope.tenant(7L), () -> required.require(StateStoreCapability.class).exists("draft"));
        TenantScopes.within(TenantScope.tenant(8L), () -> optional.find(StateStoreCapability.class).orElseThrow()
            .exists("draft"));

        verify(host).exists("7:plugin-a:draft");
        verify(host).exists("8:plugin-b:draft");
        verifyNoMoreInteractions(host);
    }

    @Test
    void requiredPersistenceWithoutOwnerUnitFails() {
        DefaultPluginContext context = TestPluginRuntimes.context(
            PluginRuntimeDescriptor.builder("plugin-a", "1.0.0", TestRanges.RUNTIME)
                .requiredCapabilities(List.of(PersistenceCapability.class.getName()))
                .build(),
            new DefaultCapabilityRegistry(),
            OwnerPersistenceProvider.none());

        assertThrows(PluginRuntimeException.class, () -> context.require(PersistenceCapability.class));
    }

    @Test
    void optionalPersistenceMayBeAbsent() {
        DefaultPluginContext context = TestPluginRuntimes.context(
            PluginRuntimeDescriptor.builder("plugin-a", "1.0.0", TestRanges.RUNTIME)
                .optionalCapabilities(List.of(PersistenceCapability.class.getName()))
                .build(),
            new DefaultCapabilityRegistry(),
            OwnerPersistenceProvider.none());

        assertTrue(context.find(PersistenceCapability.class).isEmpty());
    }

    @Test
    void aPluginGetsOnlyItsOwnEventBusNeverOneTheRegistryHolds() {
        // D249, D259: the Host has no event bus of its own, so even one the registry holds goes to no plugin.
        EventBusCapability host = new SilentBus();
        EventBusCapability outbox = new SilentBus();
        DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry();
        registry.register(EventBusCapability.class, host);
        OwnerPersistenceProvider owners = new OwnerPersistenceProvider() {
            @Override
            public Optional<PersistenceCapability> forOwner(String ownerModuleId) {
                return Optional.empty();
            }

            @Override
            public Optional<EventBusCapability> eventBusFor(String ownerModuleId) {
                return "plugin-a".equals(ownerModuleId) ? Optional.of(outbox) : Optional.empty();
            }
        };

        DefaultPluginContext publisher = TestPluginRuntimes.context(
            PluginRuntimeDescriptor.builder("plugin-a", "1.0.0", TestRanges.RUNTIME)
            .requiredCapabilities(List.of(EventBusCapability.class.getName())).build(), registry, owners);
        DefaultPluginContext optional = TestPluginRuntimes.context(
            PluginRuntimeDescriptor.builder("plugin-b", "1.0.0", TestRanges.RUNTIME)
            .optionalCapabilities(List.of(EventBusCapability.class.getName())).build(), registry, owners);
        DefaultPluginContext required = TestPluginRuntimes.context(
            PluginRuntimeDescriptor.builder("plugin-c", "1.0.0", TestRanges.RUNTIME)
            .requiredCapabilities(List.of(EventBusCapability.class.getName())).build(), registry, owners);

        assertSame(outbox, QuerySideEffects.unwrap(publisher.require(EventBusCapability.class)));
        assertTrue(optional.find(EventBusCapability.class).isEmpty());
        PluginRuntimeException refused = assertThrows(PluginRuntimeException.class,
            () -> required.require(EventBusCapability.class));
        assertTrue(refused.getMessage().contains("'plugin-c' has no event bus of its own"), refused.getMessage());
    }

    @Test
    void aPluginSendsItsCommandsThroughItsOwnOutbox() {
        CommandType<Cancel> cancel = CommandType.of("sample-orders.cancel-order", "1.0.0", Cancel.class);
        CommandSender outbox = mock(CommandSender.class);
        OwnerPersistenceProvider owners = new OwnerPersistenceProvider() {
            @Override
            public Optional<PersistenceCapability> forOwner(String ownerModuleId) {
                return Optional.empty();
            }

            @Override
            public Optional<CommandSender> commandBusFor(String ownerModuleId) {
                return "plugin-a".equals(ownerModuleId) ? Optional.of(outbox) : Optional.empty();
            }
        };

        contextOf("plugin-a", owners).require(CommandCapability.class).client(cancel).submit(new Cancel("o-7"), "o-7");

        verify(outbox).send(new OutgoingCommand(cancel, new Cancel("o-7"), "o-7", "o-7", null, null));
        PluginRuntimeException none = assertThrows(PluginRuntimeException.class,
            () -> contextOf("plugin-b", owners).require(CommandCapability.class));
        assertTrue(none.getMessage().contains("'plugin-b' has no command capability"), none.getMessage());
    }

    private static DefaultPluginContext contextOf(String pluginId, OwnerPersistenceProvider owners) {
        CommandProviders provided = mock(CommandProviders.class);
        when(provided.providerOf("sample-orders.cancel-order")).thenReturn(Optional.of(
            new PluginRuntimeManager.CommandProvider("sample-orders", new PluginRuntimeDescriptor.ProvidedCommand(
                "sample-orders.cancel-order", "cancel-order.v1", "command-transient-retry", "command-standard",
                "partition-serial", "command-envelope", "declared-consumers", "command-key",
                "brix://schemas/sample-orders/cancel-order/1.0.0"), null, Cancel.class)));
        return TestPluginRuntimes.context(PluginRuntimeDescriptor.builder(pluginId, "1.0.0", TestRanges.RUNTIME)
            .requiredCapabilities(List.of(CommandCapability.class.getName()))
            .consumedCommand(new PluginRuntimeDescriptor.ConsumedCommand("sample-orders.cancel-order",
                TestRanges.V1, false))
            .build(), new DefaultCapabilityRegistry(), owners, provided);
    }

    @ContractSchema("brix://schemas/sample-orders/cancel-order/1.0.0")
    record Cancel(String orderId) {
    }

    interface TestCapability {
    }

    private static final class SilentBus implements EventBusCapability {
        @Override
        public void publishIntegration(IntegrationEvent event) {
        }
    }
}
