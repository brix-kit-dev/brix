/*
 * Copyright 2026 Runtime SDK Authors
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
package io.runtime.orchestrator.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import io.runtime.sdk.plugin.BrixPlugin;

/**
 * One file declares a plugin, {@code META-INF/brix/plugin-manifest.yaml} (root BRX-RS-MANIFEST-001, MANIFEST-003;
 * standard-link plan point 45d-1, D293).
 */
class PluginManifestPlacesTest {

    private static final String MANIFEST = "META-INF/brix/plugin-manifest.yaml";

    @ParameterizedTest
    @ValueSource(strings = {"META-INF/plugin-manifest.json", "META-INF/plugin-manifest.yaml",
        "META-INF/plugin-manifest.yml", "META-INF/brix/plugin-manifest.json", "META-INF/brix/plugin-manifest.yml"})
    @DisplayName("A host does not start with a plugin manifest at any other place on its class path, whether or not the "
        + "artifact publishes a plugin")
    void aHostRefusesAManifestAtAnotherPlace(String place, @TempDir Path artifact) throws Exception {
        Path manifest = write(artifact, place, "{\"pluginId\": \"left-over\"}\n");
        try (URLClassLoader classPath = classPathWith(artifact)) {
            ServiceLoaderPluginDiscovery discovery = new ServiceLoaderPluginDiscovery(classPath);

            PluginRuntimeException refused = assertThrows(PluginRuntimeException.class, discovery::discover);

            assertTrue(refused.getMessage().contains(manifest.toUri().toURL().toString()), refused.getMessage());
            assertTrue(refused.getMessage().contains(MANIFEST), refused.getMessage());
        }
    }

    @Test
    @DisplayName("A JSON manifest declares nothing: its artifact's plugin has no descriptor")
    void aJsonManifestDeclaresNoPlugin(@TempDir Path artifact) throws Exception {
        write(artifact, "META-INF/plugin-manifest.json",
            "{\"pluginId\": \"json-plugin\", \"endpoints\": [{\"id\": \"json-plugin.read.v1\"}]}\n");
        try (PluginArtifact classPath = new PluginArtifact(artifact)) {
            BrixPlugin plugin = classPath.plugin();
            assertEquals(artifact.toUri().toURL(), plugin.getClass().getProtectionDomain().getCodeSource().getLocation());

            assertEquals(Optional.empty(), new ClasspathPluginRuntimeDescriptorResolver(classPath).resolve(plugin));
        }
    }

    @Test
    @DisplayName("An artifact's manifest at its place declares its plugin")
    void theManifestAtItsPlaceDeclaresThePlugin(@TempDir Path artifact) throws Exception {
        try (var manifest = getClass().getClassLoader().getResourceAsStream(MANIFEST)) {
            write(artifact, MANIFEST, new String(manifest.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)
                .replace("pluginId: service-loaded-test", "pluginId: yaml-plugin"));
        }
        try (PluginArtifact classPath = new PluginArtifact(artifact)) {
            assertEquals("yaml-plugin", new ClasspathPluginRuntimeDescriptorResolver(classPath)
                .resolve(classPath.plugin()).orElseThrow().identity().pluginId());
        }
    }

    private static Path write(Path artifact, String resource, String text) throws IOException {
        Path file = artifact.resolve(resource);
        Files.createDirectories(file.getParent());
        return Files.writeString(file, text);
    }

    private static URLClassLoader classPathWith(Path artifact) throws IOException {
        return new URLClassLoader(new URL[] {artifact.toUri().toURL()},
            PluginManifestPlacesTest.class.getClassLoader());
    }

    /** A class path on which the test plugin is an artifact of its own, as a plugin's server artifact is on a host's. */
    private static final class PluginArtifact extends URLClassLoader {

        private static final String PLUGIN = ServiceLoadedTestPlugin.class.getName();

        private static final String CLASS_FILE = PLUGIN.replace('.', '/') + ".class";

        PluginArtifact(Path artifact) throws IOException {
            super(new URL[] {artifact.toUri().toURL()}, PluginManifestPlacesTest.class.getClassLoader());
            Path file = artifact.resolve(CLASS_FILE);
            Files.createDirectories(file.getParent());
            try (var compiled = PluginManifestPlacesTest.class.getClassLoader().getResourceAsStream(CLASS_FILE)) {
                Files.write(file, compiled.readAllBytes());
            }
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            // The artifact's own copy of the plugin's class comes before the test class path's.
            return PLUGIN.equals(name) && findLoadedClass(name) == null ? findClass(name)
                : super.loadClass(name, resolve);
        }

        BrixPlugin plugin() throws ReflectiveOperationException {
            return (BrixPlugin) loadClass(PLUGIN).getDeclaredConstructor().newInstance();
        }
    }
}
