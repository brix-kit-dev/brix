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

import java.util.Arrays;
import java.util.List;

import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.beans.factory.support.AbstractBeanDefinition;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.context.annotation.Bean;

import io.runtime.sdk.capability.EventBusCapability;

/**
 * Refuses to start a Host that holds an event bus plain injection can take (standard-link plan D249, D259).
 *
 * <p>A plugin's only event bus is its own Owner bus, which the persistence adapter gives every owner that
 * declares {@link EventBusCapability} and which only its qualifier injects. A bean of that type that plain
 * injection can take, whichever adapter or configuration brings it, would be a second bus beside the owners',
 * so the Host refuses to start and names it. Every Host gets this check: it has no condition. It runs once every
 * singleton exists, before any lifecycle starts, so no relay, consumer or plugin has started yet.</p>
 *
 * @author Brix Platform Authors
 * @since 3.3.0
 */
@AutoConfiguration
public class HostEventBusGuardAutoConfiguration {

    /**
     * Creates the check, which runs once every singleton exists.
     *
     * @param beanFactory the Host's bean factory
     * @return the check
     */
    @Bean
    public SmartInitializingSingleton hostEventBusGuard(ConfigurableListableBeanFactory beanFactory) {
        return () -> {
            List<String> injectable = injectableEventBuses(beanFactory);
            if (!injectable.isEmpty()) {
                throw new IllegalStateException("The Host holds an EventBusCapability that plain injection can take: "
                    + injectable + ". The Host has no event bus of its own: each plugin publishes through its own"
                    + " Owner bus, which its PluginContext gives it (standard-link plan D249, D259); remove the bean");
            }
        };
    }

    /**
     * Returns the names of the event buses plain injection can take, sorted. An owner's bus, which only its
     * qualifier injects, is not one of them.
     *
     * @param beanFactory the Host's bean factory
     * @return the names, empty when there is none
     */
    static List<String> injectableEventBuses(ConfigurableListableBeanFactory beanFactory) {
        return Arrays.stream(beanFactory.getBeanNamesForType(EventBusCapability.class, true, false))
            .filter(name -> !beanFactory.containsBeanDefinition(name)
                || injectable(beanFactory.getMergedBeanDefinition(name)))
            .sorted()
            .toList();
    }

    private static boolean injectable(BeanDefinition definition) {
        return definition.isAutowireCandidate()
            && (!(definition instanceof AbstractBeanDefinition abstractDefinition) || abstractDefinition.isDefaultCandidate());
    }
}
