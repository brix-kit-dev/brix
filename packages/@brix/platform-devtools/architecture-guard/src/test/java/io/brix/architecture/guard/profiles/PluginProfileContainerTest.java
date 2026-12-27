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
package io.brix.architecture.guard.profiles;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.lang.ArchRule;
import io.brix.architecture.guard.testsupport.CompiledModule;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Proves that the plugin profile refuses, by its real name, what only a container acts on (root BRX-RS-MANIFEST-016,
 * MANIFEST-021; standard-link plan, convergence list, points 45x-1 and 45x-10), and lets Spring's plain libraries
 * through. What Spring Boot still puts the platform's own plugins together with passes in their modules only.
 */
class PluginProfileContainerTest {

    private static final String MODULE_CLASS = "io.brix.samples.fixtureplugin.server.UsesContainer";

    private static final String PLATFORM_CLASS = "io.brix.platform.fixtureplugin.config.UsesContainer";

    private static final List<String> REFUSED_ON_A_CLASS = List.of(
        "org.springframework.web.bind.annotation.RestController", "org.springframework.stereotype.Controller",
        "org.springframework.web.bind.annotation.RequestMapping",
        "org.springframework.web.bind.annotation.ControllerAdvice",
        "org.springframework.web.bind.annotation.RestControllerAdvice",
        "org.springframework.stereotype.Component", "org.springframework.stereotype.Service",
        "org.springframework.context.annotation.Configuration", "org.springframework.context.annotation.Import",
        "org.springframework.context.annotation.Primary", "org.springframework.context.annotation.Profile",
        "org.springframework.core.annotation.Order", "org.springframework.validation.annotation.Validated",
        "org.springframework.cache.annotation.EnableCaching", "org.springframework.cache.annotation.CacheConfig",
        "org.springframework.boot.autoconfigure.condition.ConditionalOnBean",
        "org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication",
        "jakarta.servlet.annotation.WebFilter", "javax.servlet.annotation.WebServlet", "jakarta.ws.rs.Path",
        "jakarta.websocket.server.ServerEndpoint", "jakarta.enterprise.context.ApplicationScoped",
        "jakarta.ejb.Stateless", "jakarta.interceptor.Interceptor", "org.aspectj.lang.annotation.Aspect");

    private static final List<String> REFUSED_ON_A_METHOD = List.of(
        "org.springframework.cache.annotation.Cacheable", "org.springframework.cache.annotation.CacheEvict",
        "org.springframework.web.bind.annotation.GetMapping",
        "org.springframework.web.bind.annotation.ExceptionHandler",
        "org.springframework.beans.factory.annotation.Autowired", "jakarta.inject.Inject", "javax.inject.Inject",
        "jakarta.annotation.PostConstruct", "jakarta.annotation.PreDestroy", "jakarta.annotation.Resource",
        "javax.annotation.PostConstruct", "jakarta.validation.constraints.NotNull", "javax.validation.Valid");

    private static final List<String> REFUSED_TYPES = List.of(
        "jakarta.servlet.http.HttpFilter", "javax.servlet.http.HttpServlet",
        "org.springframework.web.filter.OncePerRequestFilter", "org.springframework.web.servlet.HandlerInterceptor",
        "org.springframework.web.context.request.RequestContextHolder", "org.springframework.http.ResponseEntity",
        "org.springframework.context.ApplicationContext", "org.springframework.context.SmartLifecycle",
        "org.springframework.beans.factory.InitializingBean",
        "org.springframework.beans.factory.config.BeanPostProcessor",
        "org.springframework.boot.CommandLineRunner", "org.springframework.cache.CacheManager",
        "org.springframework.core.env.Environment", "org.springframework.retry.support.RetryTemplate",
        "org.springframework.messaging.support.GenericMessage", "jakarta.validation.Validator");

    /** What the platform's own auto-configurations carry today. */
    private static final List<String> PLATFORM_ANNOTATIONS = List.of(
        "org.springframework.boot.autoconfigure.AutoConfiguration",
        "org.springframework.boot.autoconfigure.AutoConfigureAfter",
        "org.springframework.boot.autoconfigure.condition.ConditionalOnClass",
        "org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean",
        "org.springframework.boot.autoconfigure.condition.ConditionalOnProperty",
        "org.springframework.boot.context.properties.ConfigurationProperties",
        "org.springframework.boot.context.properties.EnableConfigurationProperties",
        "org.springframework.context.annotation.Bean", "org.springframework.beans.factory.annotation.Qualifier");

    private static final String PLATFORM_TYPE = "org.springframework.beans.factory.ObjectProvider";

    /** Where Spring Boot finds an artifact's configuration classes. */
    private static final List<String> REGISTRATIONS = List.of(
        "META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports",
        "META-INF/spring/org.springframework.boot.actuate.autoconfigure.web.ManagementContextConfiguration.imports",
        "META-INF/spring.factories");

    private static final List<String> LIBRARIES = List.of(
        "org.springframework.util.StringUtils", "org.springframework.web.util.UriComponentsBuilder",
        "org.springframework.core.io.DefaultResourceLoader", "jakarta.annotation.Nonnull");

    @TempDir
    private Path directory;

    @Test
    @DisplayName("Nothing that only a container acts on passes the profile: Spring's, a web container's, another's")
    void refusesWhatOnlyAContainerActsOn() throws IOException {
        Set<String> passing = new TreeSet<>();
        for (String annotation : REFUSED_ON_A_CLASS) {
            if (refusing(CompiledModule.annotatedWith(module(), MODULE_CLASS, annotation)).isEmpty()) {
                passing.add("@" + annotation);
            }
        }
        for (String annotation : REFUSED_ON_A_METHOD) {
            if (refusing(CompiledModule.withMethodAnnotatedWith(module(), MODULE_CLASS, annotation)).isEmpty()) {
                passing.add("@" + annotation);
            }
        }
        for (String type : REFUSED_TYPES) {
            if (refusing(CompiledModule.using(module(), MODULE_CLASS, type)).isEmpty()) {
                passing.add(type);
            }
        }
        assertEquals(Set.of(), passing, "written for a container, and no rule of the plugin profile refuses it");
    }

    @Test
    @DisplayName("Spring's plain libraries pass")
    void letsLibrariesThrough() throws IOException {
        Map<String, Set<String>> refused = new TreeMap<>();
        for (String type : LIBRARIES) {
            refused.put(type, refusing(CompiledModule.using(module(), MODULE_CLASS, type)));
        }
        refused.values().removeIf(Set::isEmpty);
        assertEquals(Map.of(), refused);
    }

    @Test
    @DisplayName("What Spring Boot puts the platform's own plugins together with passes there, and in no other plugin")
    void letsTheAssemblyThroughInThePlatformsModulesOnly() throws IOException {
        Map<String, Set<String>> inAPlugin = new TreeMap<>();
        Map<String, Set<String>> inThePlatform = new TreeMap<>();
        for (String annotation : PLATFORM_ANNOTATIONS) {
            inAPlugin.put(annotation,
                refusing(CompiledModule.withMethodAnnotatedWith(module(), MODULE_CLASS, annotation)));
            inThePlatform.put(annotation,
                refusing(CompiledModule.withMethodAnnotatedWith(module(), PLATFORM_CLASS, annotation)));
        }
        inAPlugin.put(PLATFORM_TYPE, refusing(CompiledModule.using(module(), MODULE_CLASS, PLATFORM_TYPE)));
        inThePlatform.put(PLATFORM_TYPE, refusing(CompiledModule.using(module(), PLATFORM_CLASS, PLATFORM_TYPE)));

        assertEquals(Set.of(Set.of("noSpringAssembly")), Set.copyOf(inAPlugin.values()), inAPlugin::toString);
        assertEquals(Set.of(Set.of()), Set.copyOf(inThePlatform.values()), inThePlatform::toString);
    }

    @Test
    @DisplayName("The container gives no plugin of the platform's a store that all tenants share, only other capabilities")
    void refusesAStoreThatAllTenantsShareFromTheContainer() throws IOException {
        for (boolean lazily : List.of(false, true)) {
            for (String store : List.of("StateStoreCapability", "LockCapability", "FileStorageCapability")) {
                assertEquals(Set.of("noSharedStoreFromTheContainer"), refusing(CompiledModule.withBeanTaking(module(),
                    PLATFORM_CLASS, "io.runtime.sdk.capability." + store, lazily)), store + ", lazily: " + lazily);
            }
            assertEquals(Set.of(), refusing(CompiledModule.withBeanTaking(module(), PLATFORM_CLASS,
                "io.runtime.sdk.capability.IdGeneratorCapability", lazily)));
        }
    }

    @Test
    @DisplayName("Nor to a class that the module registers, or that carries an annotation of Spring's; it needs no @Bean")
    void refusesASharedStoreInAClassTheContainerMakes() throws IOException {
        String store = "io.runtime.sdk.capability.StateStoreCapability";
        assertEquals(Set.of(), refusing(CompiledModule.using(module(), PLATFORM_CLASS, store)), "made by the plugin");
        for (String registration : REGISTRATIONS) {
            assertEquals(Set.of("noSharedStoreFromTheContainer"),
                refusing(registering(PLATFORM_CLASS, registration, store)), registration);
        }
        for (String annotation : List.of("org.springframework.boot.autoconfigure.AutoConfiguration",
                "org.springframework.boot.context.properties.EnableConfigurationProperties")) {
            // Nested in a registered class it is made with that one, and no registration names it.
            assertEquals(Set.of("noSharedStoreFromTheContainer"), refusing(
                CompiledModule.annotatedAndUsing(module(), PLATFORM_CLASS, annotation, store)), "@" + annotation);
        }
    }

    @Test
    @DisplayName("No plugin names the host's registry of capabilities, the platform's own included")
    void refusesTheHostsCapabilityRegistry() throws IOException {
        String registry = "io.runtime.sdk.capability.registry.CapabilityRegistry";
        for (String module : List.of(MODULE_CLASS, PLATFORM_CLASS)) {
            assertEquals(Set.of("noCapabilityRegistry"), refusing(CompiledModule.using(module(), module, registry)), module);
        }
        assertEquals(Set.of("noCapabilityRegistry"),
            refusing(CompiledModule.withBeanTaking(module(), PLATFORM_CLASS, registry, true)));
    }

    @Test
    @DisplayName("An artifact that registers with Spring Boot fails, whichever file it uses; the platform's own pass")
    void refusesARegistrationWithSpringBoot() throws IOException {
        for (String registration : REGISTRATIONS) {
            Set<String> refusing = refusing(registering(MODULE_CLASS, registration, LIBRARIES.get(0)));
            assertEquals(Set.of("noSpringRegistration"), refusing, registration);
            assertEquals(Set.of(), refusing(registering(PLATFORM_CLASS, registration, LIBRARIES.get(0))), registration);
        }
    }

    /** A module of one class that uses another, with the file next to it that names the class. */
    private JavaClasses registering(String moduleClass, String file, String used) throws IOException {
        Path module = module();
        JavaClasses classes = CompiledModule.using(module, moduleClass, used);
        Path registration = module.resolve("classes").resolve(file);
        Files.createDirectories(registration.getParent());
        Files.writeString(registration, moduleClass + "\n");
        return classes;
    }

    private Path module() throws IOException {
        return Files.createTempDirectory(directory, "module");
    }

    /** The profile's rules that refuse the module. */
    private static Set<String> refusing(JavaClasses module) {
        Set<String> refusing = new TreeSet<>();
        for (Field field : PluginProfile.class.getDeclaredFields()) {
            if (ArchRule.class.isAssignableFrom(field.getType())
                    && rule(field).allowEmptyShould(true).evaluate(module).hasViolation()) {
                refusing.add(field.getName());
            }
        }
        return refusing;
    }

    private static ArchRule rule(Field field) {
        try {
            return (ArchRule) field.get(null);
        } catch (IllegalAccessException failure) {
            throw new IllegalStateException(failure);
        }
    }
}
