/*
 * Copyright 2026 Brix Platform Authors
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
package io.brix.architecture.guard.rules;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.PackageMatchers;
import com.tngtech.archunit.lang.ArchRule;
import java.util.Set;

/**
 * The runtime puts a plugin together, from its manifest and its {@code BrixPlugin}, and no container does (root
 * BRX-RS-MANIFEST-016, MANIFEST-021): the factories that {@code configure()} registers make its handlers, a factory
 * takes what its handler needs from the {@code PluginContext}, and the runtime's dispatcher publishes its endpoints.
 * What is written for a container does nothing in a plugin, as {@code @Cacheable} and {@code @PostConstruct}, or
 * reaches the host's requests past the runtime, as a servlet filter and a {@code @ControllerAdvice}.
 *
 * <p>The rule checks every class the module's test imports, whatever its package, and fails when the test imports none
 * (standard-link plan, convergence list, point 45x-1, D368).</p>
 *
 * @author Brix Architecture Team
 * @since 3.3.0
 */
public final class NoContainerAssemblyRule {

    private static final String SPRING = "org.springframework.";

    /**
     * What of Spring needs no container and is a library like any other. Spring Data and Spring Security's crypto are
     * judged by rules of their own: {@link PersistenceBoundaryRule} and {@link SecurityBoundaryRule}.
     */
    private static final PackageMatchers SPRING_LIBRARIES = PackageMatchers.of(
            "org.springframework.util..", "org.springframework.web.util..", "org.springframework.core.io",
            "org.springframework.data..", "org.springframework.security.crypto..");

    /**
     * What Spring Boot still puts the platform's own plugins together with, until they move to the plugin SPI
     * (exemption EX-2026-009); a business plugin needs none of it. {@code @Value} is judged by
     * {@link ConfigViaCapabilityRule#noSpringValue()}. An annotation brings the types of its members' defaults:
     * {@code @ConditionalOnMissingBean} the {@code SearchStrategy}, and {@code @Bean} one of its nested types, which go
     * with the type they are in.
     */
    private static final Set<String> PLATFORM_ASSEMBLY = Set.of(
            "org.springframework.boot.autoconfigure.AutoConfiguration",
            "org.springframework.boot.autoconfigure.AutoConfigureAfter",
            "org.springframework.boot.autoconfigure.condition.ConditionalOnClass",
            "org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean",
            "org.springframework.boot.autoconfigure.condition.ConditionalOnProperty",
            "org.springframework.boot.autoconfigure.condition.SearchStrategy",
            "org.springframework.boot.context.properties.ConfigurationProperties",
            "org.springframework.boot.context.properties.EnableConfigurationProperties",
            "org.springframework.context.annotation.Bean",
            "org.springframework.beans.factory.ObjectProvider",
            "org.springframework.beans.factory.annotation.Qualifier",
            "org.springframework.beans.factory.annotation.Value");

    /**
     * Outside Spring: the web containers' ways to publish and to stand in front of requests (servlets and their
     * filters, JAX-RS, WebSocket endpoints), injection, CDI and EJB, interceptors and aspects, and Bean Validation,
     * whose annotations nothing runs: the dispatcher checks a request against its schema.
     */
    private static final PackageMatchers OTHER_CONTAINERS = PackageMatchers.of(
            "jakarta.servlet..", "javax.servlet..", "jakarta.ws.rs..", "javax.ws.rs..",
            "jakarta.websocket..", "javax.websocket..", "jakarta.inject..", "javax.inject..",
            "jakarta.enterprise..", "javax.enterprise..", "jakarta.ejb..", "javax.ejb..",
            "jakarta.interceptor..", "javax.interceptor..", "org.aspectj..",
            "jakarta.validation..", "javax.validation..");

    /** The callbacks and the injection of the common annotations, whose package holds plain annotations too. */
    private static final Set<String> CONTAINER_CALLBACKS = Set.of(
            "jakarta.annotation.PostConstruct", "jakarta.annotation.PreDestroy", "jakarta.annotation.Resource",
            "jakarta.annotation.Resources", "javax.annotation.PostConstruct", "javax.annotation.PreDestroy",
            "javax.annotation.Resource", "javax.annotation.Resources");

    private NoContainerAssemblyRule() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Refuses what only a container acts on: every type of Spring but its plain libraries, Spring Data and what still
     * puts the platform's own plugins together; servlets, JAX-RS and WebSocket endpoints; injection, lifecycle
     * callbacks, interceptors, aspects and Bean Validation.
     *
     * @return ArchUnit rule instance
     */
    public static ArchRule rule() {
        return noClasses()
                .should().dependOnClassesThat(DescribedPredicate.describe(
                        "are written for a container, Spring or another", NoContainerAssemblyRule::forAContainer))
                .because("root BRX-RS-MANIFEST-016, MANIFEST-021: the runtime puts a plugin together from its manifest "
                        + "and its BrixPlugin. Declare endpoints, tasks, queries, commands and subscriptions in the "
                        + "manifest and register a factory for each handler in configure(); the factory takes the "
                        + "capabilities from the PluginContext and builds the handler with its constructor");
    }

    private static boolean forAContainer(JavaClass type) {
        JavaClass base = type.getBaseComponentType();
        String name = base.getName();
        String packageName = base.getPackageName();
        if (name.startsWith(SPRING)) {
            return !SPRING_LIBRARIES.test(packageName) && !KnownViolations.listed(name, PLATFORM_ASSEMBLY);
        }
        return OTHER_CONTAINERS.test(packageName) || CONTAINER_CALLBACKS.contains(name);
    }
}
