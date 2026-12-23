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
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.lang.reflect.Modifier;
import java.security.Principal;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.AbstractBeanDefinition;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.support.GenericApplicationContext;

import io.runtime.orchestrator.endpoint.RuntimeShellEndpointController;
import io.runtime.sdk.capability.AuthCapability;
import io.runtime.sdk.capability.DataScope;
import io.runtime.sdk.capability.EventBusCapability;
import io.runtime.sdk.capability.ObservabilityCapability;
import io.runtime.sdk.capability.StateStoreCapability;
import io.runtime.sdk.capability.registry.Capability;
import io.runtime.sdk.capability.registry.CapabilityRegistry;
import io.runtime.sdk.event.IntegrationEvent;

class CapabilityAutoConfigurationTest {

    @Test
    void theCapabilityRegistryIsTheOnlyBeanItGivesTheHost() {
        // A plugin lives by its BrixPlugin and reads its capabilities from its PluginContext (root MANIFEST-020):
        // the Host has no module registry, no module lifecycle and no runtime context of its own (D298).
        try (AnnotationConfigApplicationContext host =
                new AnnotationConfigApplicationContext(CapabilityAutoConfiguration.class)) {
            String configuration = host.getBeanNamesForType(CapabilityAutoConfiguration.class)[0];

            assertEquals(List.of("capabilityRegistry"), Arrays.stream(host.getBeanDefinitionNames())
                .filter(name -> configuration.equals(host.getBeanDefinition(name).getFactoryBeanName()))
                .toList());
        }
    }

    @Test
    void aCapabilityIsRegisteredUnderItsOwnContractOnly() {
        // One id for a capability (root BRX-RS-CAP-005): the contract that AuthCapability extends, its deprecated
        // older name, is no second one (D299).
        try (AnnotationConfigApplicationContext host =
                new AnnotationConfigApplicationContext(HostAuth.class, CapabilityAutoConfiguration.class)) {
            assertEquals(Set.of(AuthCapability.class), host.getBean(CapabilityRegistry.class).getRegisteredTypes());
        }
    }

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
    void aRequiredCapabilityThatNobodyGivesFailsStartup() {
        CapabilityProperties properties = new CapabilityProperties();
        properties.setAutoDiscovery(false);
        properties.setRequired(List.of(ObservabilityCapability.class.getName()));
        CapabilityAutoConfiguration autoConfiguration = new CapabilityAutoConfiguration(properties);

        IllegalStateException refused = assertThrows(IllegalStateException.class,
            () -> autoConfiguration.capabilityRegistry(applicationContext(), observabilityProvider()));

        assertTrue(refused.getMessage().contains("Required capability not registered: "
            + ObservabilityCapability.class.getName()), refused.getMessage());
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

    /** The Host's auth, registered as an adapter's is: a bean whose class carries the annotation. */
    @Capability(type = AuthCapability.class)
    static class HostAuth implements AuthCapability {
        @Override
        public Principal getCurrentPrincipal() {
            return null;
        }

        @Override
        public boolean hasPermission(String permission) {
            return false;
        }

        @Override
        @SuppressWarnings("removal")
        public boolean hasRole(String role) {
            return false;
        }

        @Override
        public Set<DataScope> getAuthorizedScopes() {
            return Set.of();
        }
    }

    private static final class NoEventBus implements EventBusCapability {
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

    @SuppressWarnings("unchecked")
    private ObjectProvider<List<ObservabilityCapability>> observabilityProvider() {
        ObjectProvider<List<ObservabilityCapability>> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(List.of());
        return provider;
    }
}
