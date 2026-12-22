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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.context.annotation.ImportCandidates;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.data.repository.Repository;
import org.springframework.util.ClassUtils;

/**
 * A Host does not start while its container holds a plugin's own Spring controller, {@code @Scheduled} method or Spring
 * Data repository (root BRX-RS-MANIFEST-021, BRX-RS-MANIFEST-026, BRX-RS-DATA-025; standard-link plan D329, D333). The
 * persistence adapter's JpaPersistenceAutoConfigurationTest has the repositories that Spring Data JPA builds.
 *
 * <p>This module's test classes are an artifact of the test plugin {@code service-loaded-test}: its manifest is on the
 * test class path. A copy of one of them in an artifact of its own is the Host's, unless a plugin lists that artifact.
 * Each Host here is what every Host gets from this module: its auto-configurations that have no condition.</p>
 */
class PluginSpringBeanGuardAutoConfigurationTest {

    private static final String REFUSED =
        "The Host holds a plugin's Spring controller, @Scheduled method or Spring Data repository: ";

    private static final String PLUGIN = ", plugin service-loaded-test)";

    @TempDir
    Path artifacts;

    private final List<URLClassLoader> loaders = new ArrayList<>();

    @AfterEach
    void closeTheArtifacts() throws IOException {
        for (URLClassLoader loader : loaders) {
            loader.close();
        }
    }

    @Test
    void aPluginsControllerStopsTheHost() {
        IllegalStateException refused = assertThrows(IllegalStateException.class,
            () -> startHost(host -> host.registerBean("pluginController", TestPluginController.class)));

        assertTrue(refused.getMessage().startsWith(REFUSED + "[pluginController (controller, "
            + TestPluginController.class.getName() + ", plugin service-loaded-test)]. "), refused.getMessage());
        assertTrue(refused.getMessage().endsWith(" (root BRX-RS-MANIFEST-021, BRX-RS-MANIFEST-026, BRX-RS-DATA-025);"
            + " remove the bean or the configuration that registers it"), refused.getMessage());
    }

    @Test
    void aPluginsScheduledMethodStopsTheHost() {
        IllegalStateException refused = assertThrows(IllegalStateException.class,
            () -> startHost(host -> host.registerBean("pluginTicker", TestPluginTicker.class)));

        assertTrue(refused.getMessage().startsWith(REFUSED + "[pluginTicker (@Scheduled method, "
            + TestPluginTicker.class.getName() + ", plugin service-loaded-test)]. "), refused.getMessage());
    }

    @Test
    void aPluginsRepositoryStopsTheHostHoweverTheContainerGotIt() {
        IllegalStateException refused = assertThrows(IllegalStateException.class, () -> startHost(host -> {
            // As Spring Data registers one: a factory bean that names the interface and hands out its proxy.
            host.registerBean("built", TestRepositoryFactory.class,
                () -> new TestRepositoryFactory(TestPluginRepository.class));
            // As a configuration's @Bean method may hand one out: the proxy alone.
            host.registerBean("handedOut", Object.class,
                () -> new TestRepositoryFactory(TestPluginRepository.class).getObject());
            host.registerBean("defined", TestRepositoryFactory.class,
                () -> new TestRepositoryFactory(TestPluginDefinedRepository.class));
            host.registerBean("written", HandWrittenRepository.class);
        }));

        assertTrue(refused.getMessage().startsWith(REFUSED + "["
            + "built (Spring Data repository, " + TestPluginRepository.class.getName() + PLUGIN + ", "
            + "defined (Spring Data repository, " + TestPluginDefinedRepository.class.getName() + PLUGIN + ", "
            + "handedOut (Spring Data repository, " + TestPluginRepository.class.getName() + PLUGIN + ", "
            + "written (Spring Data repository, " + HandWrittenRepository.class.getName() + PLUGIN + "]. "),
            refused.getMessage());
    }

    /** A class of the plugin's that implements Spring Data's own interface, with no interface of the plugin's. */
    static final class HandWrittenRepository implements Repository<Object, Long> {
    }

    @Test
    void aClassOfAnArtifactThePluginListsIsThePlugins() throws Exception {
        // As a three-artifact plugin's core: no manifest of its own; its server's manifest lists it under modules.
        Path core = artifacts.resolve("core");
        Path descriptor = core.resolve("META-INF/maven/io.brix/service-loaded-test/pom.properties");
        Files.createDirectories(descriptor.getParent());
        Files.writeString(descriptor, "version=3.0.10\n");
        Class<?> controller = copyInto(core, TestPluginController.class);

        IllegalStateException refused = assertThrows(IllegalStateException.class,
            () -> startHost(host -> host.registerBean("coreController", controller)));

        assertTrue(refused.getMessage().startsWith(REFUSED + "[coreController (controller, "
            + TestPluginController.class.getName() + ", plugin service-loaded-test)]. "), refused.getMessage());
    }

    @Test
    void theHostsOwnControllersScheduledMethodsAndRepositoriesStart() throws Exception {
        Path own = artifacts.resolve("host");
        Class<?> controller = copyInto(own, TestPluginController.class);
        Class<?> ticker = copyInto(own, TestPluginTicker.class);
        Class<?> repository = copyInto(own, TestPluginRepository.class);

        assertDoesNotThrow(() -> startHost(host -> {
            host.registerBean("hostController", controller);
            host.registerBean("hostTicker", ticker);
            host.registerBean("hostRepository", TestRepositoryFactory.class,
                () -> new TestRepositoryFactory(repository));
        }));
    }

    /** Starts a Host with this module's auto-configurations that have no condition, and the given beans. */
    private static void startHost(Consumer<AnnotationConfigApplicationContext> beans) {
        ClassLoader classLoader = PluginSpringBeanGuardAutoConfigurationTest.class.getClassLoader();
        try (AnnotationConfigApplicationContext host = new AnnotationConfigApplicationContext()) {
            ImportCandidates.load(AutoConfiguration.class, classLoader).getCandidates().stream()
                .filter(name -> name.startsWith("io.runtime.orchestrator."))
                .map(name -> ClassUtils.resolveClassName(name, classLoader))
                .filter(type -> Arrays.stream(type.getAnnotations())
                    .noneMatch(annotation -> annotation.annotationType().isAnnotationPresent(Conditional.class)))
                .forEach(host::register);
            beans.accept(host);
            host.refresh();
        }
    }

    /** Copies the type's class file into an artifact and loads it from there, before the test class path. */
    private Class<?> copyInto(Path artifact, Class<?> type) throws IOException, ClassNotFoundException {
        String file = type.getName().replace('.', '/') + ".class";
        Path copy = artifact.resolve(file);
        Files.createDirectories(copy.getParent());
        try (InputStream compiled = type.getClassLoader().getResourceAsStream(file)) {
            Files.write(copy, compiled.readAllBytes());
        }
        URLClassLoader loader = new URLClassLoader(new URL[] {artifact.toUri().toURL()}, type.getClassLoader()) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (!type.getName().equals(name)) {
                    return super.loadClass(name, resolve);
                }
                synchronized (getClassLoadingLock(name)) {
                    Class<?> loaded = findLoadedClass(name);
                    return loaded != null ? loaded : findClass(name);
                }
            }
        };
        loaders.add(loader);
        return loader.loadClass(type.getName());
    }
}
