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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ServiceLoaderPluginDiscoveryTest {

    private static final String MANIFEST = "META-INF/brix/plugin-manifest.yaml";

    @Test
    void discoversBrixPluginProviderFromServiceLoaderFile() {
        ServiceLoaderPluginDiscovery discovery = new ServiceLoaderPluginDiscovery(
            Thread.currentThread().getContextClassLoader());

        assertTrue(discovery.discover().stream().anyMatch(ServiceLoadedTestPlugin.class::isInstance));
    }

    @Test
    @DisplayName("A host does not start with the manifest of a plugin-server artifact that publishes no plugin (root "
        + "BRX-RS-MANIFEST-011)")
    void aServersManifestNeedsItsPlugin(@TempDir Path artifact) throws Exception {
        Path manifest = writeManifest(artifact, "plugin-server");
        try (URLClassLoader classPath = classPathWith(artifact)) {
            PluginRuntimeException refused = assertThrows(PluginRuntimeException.class,
                new ServiceLoaderPluginDiscovery(classPath)::discover);

            assertTrue(refused.getMessage().contains("[" + manifest.toUri().toURL() + "]"), refused.getMessage());
            assertTrue(refused.getMessage().contains("META-INF/services/io.runtime.sdk.plugin.BrixPlugin"),
                refused.getMessage());
        }
    }

    @Test
    @DisplayName("The manifest of a plugin without a server, such as a UI-only one, needs no provider (root "
        + "BRX-RS-MANIFEST-010)")
    void aPluginWithoutAServerNeedsNoProvider(@TempDir Path artifact) throws Exception {
        writeManifest(artifact, "ui-web");
        try (URLClassLoader classPath = classPathWith(artifact)) {
            assertEquals(1, new ServiceLoaderPluginDiscovery(classPath).discover().size());
        }
    }

    /** Writes the test plugin's manifest under another plugin id, with its one module of this kind. */
    private static Path writeManifest(Path artifact, String moduleKind) throws IOException {
        Path file = artifact.resolve(MANIFEST);
        Files.createDirectories(file.getParent());
        try (var manifest = ServiceLoaderPluginDiscoveryTest.class.getClassLoader().getResourceAsStream(MANIFEST)) {
            return Files.writeString(file, new String(manifest.readAllBytes(), StandardCharsets.UTF_8)
                .replace("pluginId: service-loaded-test", "pluginId: without-provider")
                .replace("moduleKind: plugin-server", "moduleKind: " + moduleKind));
        }
    }

    private static URLClassLoader classPathWith(Path artifact) throws IOException {
        return new URLClassLoader(new URL[] {artifact.toUri().toURL()},
            ServiceLoaderPluginDiscoveryTest.class.getClassLoader());
    }
}
