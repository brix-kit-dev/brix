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

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.net.URL;
import java.security.CodeSource;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.core.MethodIntrospector;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.annotation.AnnotationUtils;
import org.springframework.core.annotation.MergedAnnotations;
import org.springframework.core.annotation.MergedAnnotations.SearchStrategy;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.annotation.Schedules;
import org.springframework.stereotype.Controller;
import org.springframework.util.ClassUtils;

import io.runtime.manifest.loader.ManifestLoadException;
import io.runtime.manifest.loader.PluginManifestLoader;
import io.runtime.manifest.model.PluginManifest;
import io.runtime.manifest.validation.PluginManifestValidator;

/**
 * Refuses to start a Host whose container holds a plugin's own Spring controller, {@code @Scheduled} method or Spring
 * Data repository (root BRX-RS-MANIFEST-021, BRX-RS-MANIFEST-026, BRX-RS-DATA-025; standard-link plan D329, D333).
 *
 * <p>Only the runtime's dispatcher publishes a plugin's endpoints, each under the policy its manifest declares, and a
 * plugin's tasks come only from {@code tasks.provides}. Spring MVC serves every controller bean beside the dispatcher,
 * and Spring's scheduling, wherever something switches it on, runs every {@code @Scheduled} method of a bean: such a
 * bean of a plugin's would pass both by, whichever configuration made it a bean. A plugin's repositories come only from
 * its {@code PersistenceCapability}, whose persistence unit holds that plugin's entities alone; one that the container
 * builds, by {@code @EnableJpaRepositories} or by Spring Boot's own scan of the packages below the Host's application
 * class, works on the Host's own unit, outside the plugin's units of work. A class is a plugin's by the
 * code-source rule the runtime uses for providers and data owners (root BRX-RS-HOST-021, BRX-RS-MANIFEST-005): its
 * artifact packages that plugin's manifest, or that plugin's manifest lists its artifact under {@code modules}. The
 * Host's own beans are no plugin's. Every Host gets this check: it has no condition. It runs once every singleton
 * exists, before any lifecycle starts, so before the web server takes a request and before Spring's scheduling runs a
 * method.</p>
 *
 * @author Brix Platform Authors
 * @since 3.3.0
 */
@AutoConfiguration
public class PluginSpringBeanGuardAutoConfiguration {

    private static final String REPOSITORY = "org.springframework.data.repository.Repository";
    private static final String REPOSITORY_DEFINITION = "org.springframework.data.repository.RepositoryDefinition";

    /**
     * Creates the check, which runs once every singleton exists.
     *
     * @param beanFactory the Host's bean factory
     * @return the check
     */
    @Bean
    public SmartInitializingSingleton pluginSpringBeanGuard(ConfigurableListableBeanFactory beanFactory) {
        return () -> {
            List<String> refused = pluginSpringBeans(beanFactory);
            if (!refused.isEmpty()) {
                throw new IllegalStateException("The Host holds a plugin's Spring controller, @Scheduled method or"
                    + " Spring Data repository: " + refused + ". The runtime's dispatcher publishes a plugin's"
                    + " endpoints, its tasks come from tasks.provides and its repositories from PersistenceCapability"
                    + " (root BRX-RS-MANIFEST-021, BRX-RS-MANIFEST-026, BRX-RS-DATA-025); remove the bean or the"
                    + " configuration that registers it");
            }
        };
    }

    /**
     * Returns the plugins' controllers, beans with a {@code @Scheduled} method and Spring Data repositories, sorted,
     * each as its bean name followed by what it is, its class and its plugin.
     *
     * @param beanFactory the Host's bean factory
     * @return the beans, empty when there is none
     */
    static List<String> pluginSpringBeans(ConfigurableListableBeanFactory beanFactory) {
        Plugins plugins = new Plugins(beanFactory.getBeanClassLoader());
        List<String> found = new ArrayList<>();
        for (String name : beanFactory.getBeanNamesForType(Object.class, true, false)) {
            Class<?> type = beanFactory.getType(name, false);
            if (type == null) {
                continue;
            }
            Class<?> userType = ClassUtils.getUserClass(type);
            String kind = controller(userType) ? "controller" : scheduled(userType) ? "@Scheduled method" : null;
            if (kind != null) {
                plugins.of(userType).ifPresent(plugin -> found.add(entry(name, kind, userType, plugin)));
            }
            for (Class<?> repository : repositories(userType)) {
                Optional<String> plugin = plugins.of(repository);
                if (plugin.isPresent()) {
                    found.add(entry(name, "Spring Data repository", repository, plugin.get()));
                    break;
                }
            }
        }
        Collections.sort(found);
        return found;
    }

    private static String entry(String bean, String kind, Class<?> type, String plugin) {
        return bean + " (" + kind + ", " + type.getName() + ", plugin " + plugin + ")";
    }

    /**
     * What of a bean's type is a Spring Data repository: the type itself where Spring Data's factory bean names the
     * interface, the interfaces of a repository's proxy, and a class that implements one by hand.
     */
    private static List<Class<?>> repositories(Class<?> type) {
        List<Class<?>> repositories = new ArrayList<>(ClassUtils.getAllInterfacesForClassAsSet(type));
        repositories.removeIf(candidate -> !repository(candidate));
        if (!repositories.isEmpty() && !type.isInterface()) {
            repositories.add(type);
        }
        return repositories;
    }

    /** Whether Spring Data takes the interface for a repository; by name, as a Host need not have Spring Data. */
    private static boolean repository(Class<?> type) {
        return extendsRepository(type)
            || MergedAnnotations.from(type, SearchStrategy.TYPE_HIERARCHY).isPresent(REPOSITORY_DEFINITION);
    }

    private static boolean extendsRepository(Class<?> type) {
        return REPOSITORY.equals(type.getName())
            || Arrays.stream(type.getInterfaces()).anyMatch(PluginSpringBeanGuardAutoConfiguration::extendsRepository);
    }

    /** Whether Spring MVC or WebFlux takes the type for a handler: it carries {@code @Controller}. */
    private static boolean controller(Class<?> type) {
        return AnnotatedElementUtils.hasAnnotation(type, Controller.class);
    }

    /** Whether the type has a method that Spring's scheduling runs, found as Spring finds it. */
    private static boolean scheduled(Class<?> type) {
        if (!AnnotationUtils.isCandidateClass(type, List.of(Scheduled.class, Schedules.class))) {
            return false;
        }
        Map<Method, Set<Scheduled>> methods = MethodIntrospector.selectMethods(type,
            (MethodIntrospector.MetadataLookup<Set<Scheduled>>) method -> {
                Set<Scheduled> scheduled =
                    AnnotatedElementUtils.getMergedRepeatableAnnotations(method, Scheduled.class, Schedules.class);
                return scheduled.isEmpty() ? null : scheduled;
            });
        return !methods.isEmpty();
    }

    /** Which plugin a class is, by the artifact it comes from. */
    private static final class Plugins {

        private final ClassLoader classLoader;
        private final PluginManifestLoader manifestLoader = new PluginManifestLoader();
        private List<PluginManifest> manifests;

        Plugins(ClassLoader classLoader) {
            this.classLoader = classLoader != null ? classLoader : ClassUtils.getDefaultClassLoader();
        }

        /** The plugin whose manifest the type's artifact packages, or whose manifest lists that artifact. */
        Optional<String> of(Class<?> type) {
            CodeSource source = type.getProtectionDomain().getCodeSource();
            if (source == null || source.getLocation() == null) {
                return Optional.empty();
            }
            ClassLoader loader = type.getClassLoader() != null ? type.getClassLoader() : classLoader;
            return manifestLoader.findActiveFromClasspath(type)
                .or(() -> manifestLoader.findListingManifest(source.getLocation(), loader, manifests()))
                .map(manifest -> manifest.getMetadata().getPluginId());
        }

        /** Every active manifest on the Host's class path, read once. */
        private List<PluginManifest> manifests() {
            if (manifests == null) {
                List<PluginManifest> read = new ArrayList<>();
                for (URL resource : resources()) {
                    try (InputStream input = resource.openStream()) {
                        read.add(manifestLoader.load(input));
                    } catch (IOException e) {
                        throw new ManifestLoadException("Failed to read plugin manifest " + resource, e);
                    }
                }
                manifests = List.copyOf(read);
            }
            return manifests;
        }

        private List<URL> resources() {
            try {
                return Collections.list(classLoader.getResources(PluginManifestValidator.ACTIVE_MANIFEST_RESOURCE));
            } catch (IOException e) {
                throw new ManifestLoadException(
                    "Failed to scan classpath for " + PluginManifestValidator.ACTIVE_MANIFEST_RESOURCE, e);
            }
        }
    }
}
