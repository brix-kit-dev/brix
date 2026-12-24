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

import static com.tngtech.archunit.lang.SimpleConditionEvent.violated;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.all;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.PackageMatcher;
import com.tngtech.archunit.core.domain.PackageMatchers;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import io.brix.architecture.guard.ArchitectureLayers;
import java.util.List;
import java.util.Set;

/**
 * The runtime puts a plugin together, from its manifest and its {@code BrixPlugin}, and no container does (root
 * BRX-RS-MANIFEST-016, MANIFEST-021): the factories that {@code configure()} registers make its handlers, a factory
 * takes what its handler needs from the {@code PluginContext}, and the runtime's dispatcher publishes its endpoints.
 * What is written for a container does nothing in a plugin, as {@code @Cacheable} and {@code @PostConstruct}, or
 * reaches the host's requests past the runtime, as a servlet filter and a {@code @ControllerAdvice}.
 *
 * <p>{@link #rule()} checks every class the module's test imports, whatever its package, and fails when the test
 * imports none (standard-link plan, convergence list, point 45x-1, D368). Spring Boot still puts the platform's own
 * plugins together, the modules under {@value ArchitectureLayers#PLATFORM_ROOT} (exemption EX-2026-009). For every
 * other plugin {@link #noSpringAssembly()} refuses the types it does that with, and {@link #noRegistration()} the files
 * through which it finds them (point 45x-10, D377).</p>
 *
 * @author Brix Architecture Team
 * @since 3.3.0
 */
public final class NoContainerAssemblyRule {

    private static final String SPRING = "org.springframework.";

    private static final PackageMatcher PLATFORM = PackageMatcher.of(ArchitectureLayers.PLATFORM_ROOT);

    /**
     * What of Spring needs no container and is a library like any other. Spring Data and Spring Security's crypto are
     * judged by rules of their own: {@link PersistenceBoundaryRule} and {@link SecurityBoundaryRule}.
     */
    private static final PackageMatchers SPRING_LIBRARIES = PackageMatchers.of(
            "org.springframework.util..", "org.springframework.web.util..", "org.springframework.core.io",
            "org.springframework.data..", "org.springframework.security.crypto..");

    /**
     * What Spring Boot still puts the platform's own plugins together with, until they move to the plugin SPI
     * (exemption EX-2026-009). An annotation brings the types of its members' defaults:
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
            "org.springframework.beans.factory.annotation.Qualifier");

    /** Judged by {@link ConfigViaCapabilityRule#noSpringValue()}, which has a list of its own. */
    private static final String VALUE = "org.springframework.beans.factory.annotation.Value";

    /** Where Spring Boot looks in every artifact for classes to put into the host's container. */
    private static final List<String> REGISTRATIONS = List.of(
            "META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports",
            "META-INF/spring/org.springframework.boot.actuate.autoconfigure.web.ManagementContextConfiguration.imports",
            "META-INF/spring.factories");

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

    /**
     * Refuses in a business plugin what Spring Boot still puts the platform's own plugins together with, such as
     * {@code @AutoConfiguration}, {@code @Bean} and {@code ObjectProvider}.
     *
     * @return ArchUnit rule instance
     */
    public static ArchRule noSpringAssembly() {
        return noClasses()
                .that().resideOutsideOfPackage(ArchitectureLayers.PLATFORM_ROOT)
                .should().dependOnClassesThat(DescribedPredicate.describe(
                        "make beans of the host's container", NoContainerAssemblyRule::platformAssembly))
                .because("root BRX-RS-MANIFEST-016: the runtime puts a plugin together, not the host's container. "
                        + "Register a factory for each handler in configure()")
                .allowEmptyShould(true);
    }

    /**
     * Refuses the artifact of a business plugin that registers classes with Spring Boot: the host's container would
     * make them and give them its beans, past the plugin's manifest.
     *
     * @return ArchUnit rule instance
     */
    public static ArchRule noRegistration() {
        return all(ModuleArtifact.artifactsOf(type -> !PLATFORM.matches(type.getPackageName())))
                .should(registerNothingWithSpring())
                .because("root BRX-RS-MANIFEST-016: the runtime finds a plugin by its BrixPlugin provider and its "
                        + "manifest, and nothing of a plugin is a bean of the host")
                .allowEmptyShould(true);
    }

    private static ArchCondition<ModuleArtifact> registerNothingWithSpring() {
        return new ArchCondition<>("register nothing with Spring Boot") {
            @Override
            public void check(ModuleArtifact artifact, ConditionEvents events) {
                for (String registration : REGISTRATIONS) {
                    if (artifact.holds(registration)) {
                        events.add(violated(artifact, "Registers with Spring Boot: " + artifact.root() + registration));
                    }
                }
            }
        };
    }

    private static boolean platformAssembly(JavaClass type) {
        return KnownViolations.listed(type.getBaseComponentType().getName(), PLATFORM_ASSEMBLY);
    }

    private static boolean forAContainer(JavaClass type) {
        JavaClass base = type.getBaseComponentType();
        String name = base.getName();
        String packageName = base.getPackageName();
        if (name.startsWith(SPRING)) {
            return !SPRING_LIBRARIES.test(packageName) && !platformAssembly(type) && !name.equals(VALUE);
        }
        return OTHER_CONTAINERS.test(packageName) || CONTAINER_CALLBACKS.contains(name);
    }
}
