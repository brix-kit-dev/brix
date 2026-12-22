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
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.annotation.Schedules;
import org.springframework.stereotype.Controller;
import org.springframework.util.ClassUtils;

import io.runtime.manifest.loader.ManifestLoadException;
import io.runtime.manifest.loader.PluginManifestLoader;
import io.runtime.manifest.model.PluginManifest;
import io.runtime.manifest.validation.PluginManifestValidator;

/**
 * Refuses to start a Host whose container holds a plugin's own Spring controller or {@code @Scheduled} method (root
 * BRX-RS-MANIFEST-021, BRX-RS-MANIFEST-026; standard-link plan D329).
 *
 * <p>Only the runtime's dispatcher publishes a plugin's endpoints, each under the policy its manifest declares, and a
 * plugin's tasks come only from {@code tasks.provides}. Spring MVC serves every controller bean beside the dispatcher,
 * and Spring's scheduling, wherever something switches it on, runs every {@code @Scheduled} method of a bean: such a
 * bean of a plugin's would pass both by, whichever configuration made it a bean. A class is a plugin's by the
 * code-source rule the runtime uses for providers and data owners (root BRX-RS-HOST-021, BRX-RS-MANIFEST-005): its
 * artifact packages that plugin's manifest, or that plugin's manifest lists its artifact under {@code modules}. The
 * Host's own controllers are no plugin's. Every Host gets this check: it has no condition. It runs once every singleton
 * exists, before any lifecycle starts, so before the web server takes a request and before Spring's scheduling runs a
 * method.</p>
 *
 * @author Brix Platform Authors
 * @since 3.3.0
 */
@AutoConfiguration
public class PluginSpringBeanGuardAutoConfiguration {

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
                throw new IllegalStateException("The Host holds a plugin's Spring controller or @Scheduled method: "
                    + refused + ". The runtime's dispatcher publishes a plugin's endpoints and a plugin's tasks come"
                    + " from tasks.provides (root BRX-RS-MANIFEST-021, BRX-RS-MANIFEST-026); remove the bean or the"
                    + " configuration that registers it");
            }
        };
    }

    /**
     * Returns the plugins' controllers and beans with a {@code @Scheduled} method, sorted, each as its bean name
     * followed by what it is, its class and its plugin.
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
                plugins.of(userType).ifPresent(plugin ->
                    found.add(name + " (" + kind + ", " + userType.getName() + ", plugin " + plugin + ")"));
            }
        }
        Collections.sort(found);
        return found;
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
