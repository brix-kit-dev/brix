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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.ConfigurableBeanFactory;
import org.springframework.beans.factory.support.AbstractBeanDefinition;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.context.annotation.ImportCandidates;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Conditional;

import io.runtime.sdk.capability.EventBusCapability;
import io.runtime.sdk.event.DomainEvent;
import io.runtime.sdk.event.IntegrationEvent;

/**
 * The Host refuses an event bus plain injection can take (standard-link plan D249, D259).
 */
class HostEventBusGuardAutoConfigurationTest {

    @Test
    void aHostWithAnEventBusPlainInjectionCanTakeDoesNotStart() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.register(HostEventBusGuardAutoConfiguration.class);
            ownerBus(context);
            context.registerBean("hostEventBus", EventBusCapability.class, SilentBus::new);

            IllegalStateException refused = assertThrows(IllegalStateException.class, context::refresh);

            assertTrue(refused.getMessage().startsWith("The Host holds an EventBusCapability that plain injection can "
                + "take: [hostEventBus]. The Host has no event bus of its own"), refused.getMessage());
            assertTrue(refused.getMessage().contains("(standard-link plan D249, D259); remove the bean"),
                refused.getMessage());
        }
    }

    @Test
    void aHostWhoseOnlyEventBusesTakeTheirQualifierStarts() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.register(HostEventBusGuardAutoConfiguration.class);
            ownerBus(context);

            assertDoesNotThrow(context::refresh);
        }
    }

    @Test
    void aBusOfAnyScopeOrRegistrationCounts() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.register(HostEventBusGuardAutoConfiguration.class);
            context.registerBean("prototypeBus", EventBusCapability.class, SilentBus::new,
                definition -> definition.setScope(ConfigurableBeanFactory.SCOPE_PROTOTYPE));
            context.getBeanFactory().registerSingleton("registeredBus", new SilentBus());

            IllegalStateException refused = assertThrows(IllegalStateException.class, context::refresh);

            assertTrue(refused.getMessage().contains("[prototypeBus, registeredBus]"), refused.getMessage());
        }
    }

    @Test
    void everyHostGetsTheGuard() {
        assertTrue(ImportCandidates.load(AutoConfiguration.class, getClass().getClassLoader()).getCandidates()
            .contains(HostEventBusGuardAutoConfiguration.class.getName()));
        assertFalse(Arrays.stream(HostEventBusGuardAutoConfiguration.class.getAnnotations())
            .anyMatch(annotation -> annotation.annotationType().isAnnotationPresent(Conditional.class)));
    }

    /** An owner's bus, which only its qualifier injects, as the persistence adapter registers it. */
    private static void ownerBus(AnnotationConfigApplicationContext context) {
        context.registerBean("ownerOutboxEventBus", EventBusCapability.class, SilentBus::new,
            definition -> {
                ((AbstractBeanDefinition) definition).setDefaultCandidate(false);
                definition.setScope(ConfigurableBeanFactory.SCOPE_PROTOTYPE);
            });
    }

    private static final class SilentBus implements EventBusCapability {
        @Override
        public void publish(DomainEvent event) {
        }

        @Override
        public void publishIntegration(IntegrationEvent event) {
        }
    }
}
