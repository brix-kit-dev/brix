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
package io.runtime.orchestrator.autoconfigure;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiPredicate;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.AbstractBeanDefinition;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.context.ApplicationContext;
import org.springframework.context.support.GenericApplicationContext;

import io.runtime.orchestrator.capability.DefaultCapabilityRegistry;
import io.runtime.orchestrator.endpoint.RuntimeShellEndpointController;
import io.runtime.orchestrator.manifest.UIManifestLoader;
import io.runtime.orchestrator.persistence.OwnerPersistenceProvider;
import io.runtime.orchestrator.query.InProcessQueryTransport;
import io.runtime.orchestrator.query.QueryGateway;
import io.runtime.orchestrator.query.QueryMetrics;
import io.runtime.orchestrator.query.QueryRuntime;
import io.runtime.orchestrator.query.QuerySettings;
import io.runtime.orchestrator.query.QueryTracing;
import io.runtime.sdk.capability.CommandCapability;
import io.runtime.sdk.capability.EventBusCapability;
import io.runtime.sdk.capability.ObservabilityCapability;
import io.runtime.sdk.capability.PersistenceCapability;
import io.runtime.sdk.capability.QueryCapability;
import io.runtime.sdk.capability.StateStoreCapability;
import io.runtime.sdk.capability.registry.CapabilityRegistry;
import io.runtime.sdk.event.DomainEvent;
import io.runtime.sdk.event.IntegrationEvent;

class CapabilityAutoConfigurationTest {

    @Test
    void capabilityRegistryRunsAfterCurrentAdapterAutoConfigurations() {
        AutoConfiguration annotation = CapabilityAutoConfiguration.class.getAnnotation(AutoConfiguration.class);
        List<String> afterNames = Arrays.asList(annotation.afterName());

        assertTrue(afterNames.contains("io.infra.adapter.kafka.config.KafkaAutoConfiguration"));
        assertTrue(afterNames.contains("io.infra.adapter.redis.config.RedisAutoConfiguration"));
        assertFalse(afterNames.contains("io.infra.adapter.kafka.autoconfigure.KafkaAdapterAutoConfiguration"));
        assertFalse(afterNames.contains("io.infra.adapter.redis.autoconfigure.RedisAdapterAutoConfiguration"));
    }

    @Test
    void pluginCapabilityVerifierAcceptsSimpleAndFullyQualifiedCapabilityNames()
            throws NoSuchMethodException, InvocationTargetException, IllegalAccessException {
        Method collector = PluginRegistryAutoConfiguration.class.getDeclaredMethod(
                "collectCapabilitySupertypes", Class.class, Set.class);
        collector.setAccessible(true);

        Set<String> identifiers = new HashSet<>();
        collector.invoke(null, StateStoreCapability.class, identifiers);

        assertTrue(identifiers.contains("StateStoreCapability"));
        assertTrue(identifiers.contains("io.runtime.sdk.capability.StateStoreCapability"));
    }

    @Test
    void persistenceRequirementIsSatisfiedOnlyForOwnersWithAPersistenceUnit() {
        UIManifestLoader manifestLoader = mock(UIManifestLoader.class);
        OwnerPersistenceProvider ownerPersistence = owner -> "platform-identity".equals(owner)
                ? Optional.of(mock(PersistenceCapability.class))
                : Optional.empty();

        new PluginRegistryAutoConfiguration().pluginCapabilityVerifier(manifestLoader,
                beanProvider(CapabilityRegistry.class, emptyCapabilityRegistry()),
                beanProvider(OwnerPersistenceProvider.class, ownerPersistence),
                noBean(QueryRuntime.class));

        BiPredicate<String, String> available = verifiedAvailability(manifestLoader);
        assertTrue(available.test("platform-identity", PersistenceCapability.class.getName()));
        assertTrue(available.test("platform-identity", PersistenceCapability.class.getSimpleName()));
        assertFalse(available.test("platform-tenant", PersistenceCapability.class.getName()));
        assertFalse(available.test("platform-identity", EventBusCapability.class.getSimpleName()));
    }

    @Test
    void persistenceRequirementIsUnmetWithoutAPersistenceAdapter() {
        UIManifestLoader manifestLoader = mock(UIManifestLoader.class);

        new PluginRegistryAutoConfiguration().pluginCapabilityVerifier(manifestLoader,
                beanProvider(CapabilityRegistry.class, emptyCapabilityRegistry()),
                noBean(OwnerPersistenceProvider.class),
                noBean(QueryRuntime.class));

        assertFalse(verifiedAvailability(manifestLoader).test("platform-identity", PersistenceCapability.class.getName()));
    }

    @Test
    void eventBusRequirementIsSatisfiedOnlyByThePluginsOwnBus() {
        // D249, D259: a plugin's only event bus is its own, so one the registry holds satisfies no plugin.
        UIManifestLoader manifestLoader = mock(UIManifestLoader.class);
        DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry();
        registry.register(EventBusCapability.class, new NoEventBus());
        OwnerPersistenceProvider ownerPersistence = new OwnerPersistenceProvider() {
            @Override
            public Optional<PersistenceCapability> forOwner(String ownerModuleId) {
                return Optional.empty();
            }

            @Override
            public Optional<EventBusCapability> eventBusFor(String ownerModuleId) {
                return "platform-identity".equals(ownerModuleId) ? Optional.of(new NoEventBus()) : Optional.empty();
            }
        };

        new PluginRegistryAutoConfiguration().pluginCapabilityVerifier(manifestLoader,
                beanProvider(CapabilityRegistry.class, registry),
                beanProvider(OwnerPersistenceProvider.class, ownerPersistence),
                noBean(QueryRuntime.class));

        BiPredicate<String, String> available = verifiedAvailability(manifestLoader);
        assertTrue(available.test("platform-identity", EventBusCapability.class.getName()));
        assertTrue(available.test("platform-identity", EventBusCapability.class.getSimpleName()));
        assertFalse(available.test("platform-tenant", EventBusCapability.class.getName()));
        assertFalse(available.test("platform-tenant", EventBusCapability.class.getSimpleName()));
    }

    @Test
    void queryRequirementIsSatisfiedWhenTheHostHasQuerySettings() {
        UIManifestLoader manifestLoader = mock(UIManifestLoader.class);
        QueryRuntime queries = QueryRuntime.of(new QueryGateway(QuerySettings.defaults(Duration.ofSeconds(5)),
                new InProcessQueryTransport(OwnerPersistenceProvider.none(), QueryTracing.NOOP, Clock.systemUTC()),
                QueryTracing.NOOP, QueryMetrics.NOOP, Clock.systemUTC()));

        new PluginRegistryAutoConfiguration().pluginCapabilityVerifier(manifestLoader,
                beanProvider(CapabilityRegistry.class, emptyCapabilityRegistry()),
                noBean(OwnerPersistenceProvider.class),
                beanProvider(QueryRuntime.class, queries));

        BiPredicate<String, String> available = verifiedAvailability(manifestLoader);
        assertTrue(available.test("sample-orders", QueryCapability.class.getName()));
        assertTrue(available.test("sample-orders", QueryCapability.class.getSimpleName()));
        assertFalse(available.test("sample-orders", PersistenceCapability.class.getName()));
    }

    @Test
    void queryRequirementIsUnmetWithoutQuerySettings() {
        UIManifestLoader manifestLoader = mock(UIManifestLoader.class);

        new PluginRegistryAutoConfiguration().pluginCapabilityVerifier(manifestLoader,
                beanProvider(CapabilityRegistry.class, emptyCapabilityRegistry()),
                noBean(OwnerPersistenceProvider.class),
                beanProvider(QueryRuntime.class, QueryRuntime.unconfigured()));

        assertFalse(verifiedAvailability(manifestLoader).test("sample-orders", QueryCapability.class.getName()));
    }

    @Test
    void commandRequirementIsSatisfiedOnlyForPluginsWithACommandBus() {
        // Standard-link plan L4.6: a sender's CommandCapability is the owner command bus over its outbox.
        UIManifestLoader manifestLoader = mock(UIManifestLoader.class);
        OwnerPersistenceProvider ownerPersistence = new OwnerPersistenceProvider() {
            @Override
            public Optional<PersistenceCapability> forOwner(String ownerModuleId) {
                return Optional.of(mock(PersistenceCapability.class));
            }

            @Override
            public Optional<CommandCapability> commandBusFor(String ownerModuleId) {
                return "sample-shipping".equals(ownerModuleId)
                        ? Optional.of(mock(CommandCapability.class))
                        : Optional.empty();
            }
        };

        new PluginRegistryAutoConfiguration().pluginCapabilityVerifier(manifestLoader,
                beanProvider(CapabilityRegistry.class, emptyCapabilityRegistry()),
                beanProvider(OwnerPersistenceProvider.class, ownerPersistence),
                noBean(QueryRuntime.class));

        BiPredicate<String, String> available = verifiedAvailability(manifestLoader);
        assertTrue(available.test("sample-shipping", CommandCapability.class.getName()));
        assertTrue(available.test("sample-shipping", CommandCapability.class.getSimpleName()));
        assertFalse(available.test("sample-orders", CommandCapability.class.getName()));
    }

    @Test
    void runtimeShellEndpointControllerAllowsSpringInfrastructureProxying() {
        assertFalse(Modifier.isFinal(RuntimeShellEndpointController.class.getModifiers()));
    }

    @Test
    void requiredCapabilityWithMissingClassFailsStartup() {
        CapabilityProperties properties = new CapabilityProperties();
        properties.setAutoDiscovery(false);
        properties.setValidateOnStartup(true);
        properties.setRequired(List.of("io.brix.missing.RequiredCapability"));

        CapabilityAutoConfiguration autoConfiguration = new CapabilityAutoConfiguration(properties);

        assertThrows(IllegalStateException.class,
                () -> autoConfiguration.capabilityRegistry(applicationContext(), observabilityProvider()));
    }

    @Test
    void optionalCapabilityWithMissingClassDoesNotFailStartup() {
        CapabilityProperties properties = new CapabilityProperties();
        properties.setAutoDiscovery(false);
        properties.setValidateOnStartup(true);
        properties.setOptional(List.of("io.brix.missing.OptionalCapability"));

        CapabilityAutoConfiguration autoConfiguration = new CapabilityAutoConfiguration(properties);

        assertDoesNotThrow(
                () -> autoConfiguration.capabilityRegistry(applicationContext(), observabilityProvider()));
    }

    @Test
    void aBeanInjectedOnlyByQualifierIsNotTheHostsCapability() {
        StateStoreCapability owner = mock(StateStoreCapability.class);
        StateStoreCapability host = mock(StateStoreCapability.class);
        try (GenericApplicationContext context = new GenericApplicationContext()) {
            // Registered first, so taking the first bean of the type would pick it.
            context.registerBean("ownerStateStore", StateStoreCapability.class, () -> owner,
                definition -> ((AbstractBeanDefinition) definition).setDefaultCandidate(false));
            context.registerBean("hostStateStore", StateStoreCapability.class, () -> host);
            context.refresh();
            CapabilityProperties properties = new CapabilityProperties();
            properties.setAutoDiscovery(false);
            properties.setRequired(List.of(StateStoreCapability.class.getName()));

            CapabilityRegistry registry = new CapabilityAutoConfiguration(properties)
                .capabilityRegistry(context, observabilityProvider());

            assertSame(host, registry.getRequired(StateStoreCapability.class));
        }
    }

    @Test
    void aHostThatStillRequiresTheEventBusIsRefusedWithItsReason() {
        // D249, D259: the owners' buses take their qualifier, so none of them is the Host's.
        try (GenericApplicationContext context = new GenericApplicationContext()) {
            context.registerBean("ownerOutboxEventBus", EventBusCapability.class, NoEventBus::new,
                definition -> ((AbstractBeanDefinition) definition).setDefaultCandidate(false));
            context.refresh();
            CapabilityProperties properties = new CapabilityProperties();
            properties.setAutoDiscovery(false);
            properties.setRequired(List.of(EventBusCapability.class.getName()));
            CapabilityAutoConfiguration autoConfiguration = new CapabilityAutoConfiguration(properties);

            IllegalStateException refused = assertThrows(IllegalStateException.class,
                () -> autoConfiguration.capabilityRegistry(context, observabilityProvider()));

            assertTrue(refused.getMessage().contains("brix.capability.required names "
                + EventBusCapability.class.getName() + ", but the Host has no event bus of its own"), refused.getMessage());
            assertTrue(refused.getMessage().contains("remove it from brix.capability.required"), refused.getMessage());
        }
    }

    private static final class NoEventBus implements EventBusCapability {
        @Override
        public void publish(DomainEvent event) {
        }

        @Override
        public void publishIntegration(IntegrationEvent event) {
        }
    }

    private ApplicationContext applicationContext() {
        ApplicationContext applicationContext = mock(ApplicationContext.class);
        when(applicationContext.getBeansOfType(any())).thenReturn(Map.of());
        when(applicationContext.getBeansOfType(eq(ObservabilityCapability.class))).thenReturn(Map.of());
        when(applicationContext.getBeanNamesForType(any(Class.class), anyBoolean(), anyBoolean())).thenReturn(new String[0]);
        when(applicationContext.getBeansWithAnnotation(any())).thenReturn(Map.of());
        when(applicationContext.getBeanNamesForAnnotation(any())).thenReturn(new String[0]);
        return applicationContext;
    }

    private static CapabilityRegistry emptyCapabilityRegistry() {
        CapabilityRegistry registry = mock(CapabilityRegistry.class);
        when(registry.getAllDescriptors()).thenReturn(Set.of());
        return registry;
    }

    private static <T> ObjectProvider<T> beanProvider(Class<T> type, T bean) {
        return new StaticListableBeanFactory(Map.<String, Object>of(type.getSimpleName(), bean)).getBeanProvider(type);
    }

    private static <T> ObjectProvider<T> noBean(Class<T> type) {
        return new StaticListableBeanFactory().getBeanProvider(type);
    }

    @SuppressWarnings("unchecked")
    private static BiPredicate<String, String> verifiedAvailability(UIManifestLoader manifestLoader) {
        ArgumentCaptor<BiPredicate<String, String>> availability = ArgumentCaptor.forClass(BiPredicate.class);
        verify(manifestLoader).verifyRequiredCapabilities(availability.capture());
        return availability.getValue();
    }

    @SuppressWarnings("unchecked")
    private ObjectProvider<List<ObservabilityCapability>> observabilityProvider() {
        ObjectProvider<List<ObservabilityCapability>> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(List.of());
        return provider;
    }
}
