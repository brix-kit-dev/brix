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
package io.infra.adapter.persistence.jpa;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.runtime.manifest.loader.ManifestLoadException;
import io.runtime.manifest.loader.PluginManifestLoader;

/** What the host refuses of its plugins' manifests taken together. */
class OwnerDirectoryTest {

    @TempDir
    Path roots;

    @Test
    void twoPluginsWithOneStorageIdAreRefused() throws IOException {
        // Root BRX-RS-MESSAGE-023; standard-link plan item 11 of 22. The migrations refuse them first; this is for a
        // host whose schema somebody else creates.
        try (URLClassLoader manifests = new URLClassLoader(
                new URL[] {plugin("app-orders", "shop"), plugin("app-billing", "shop")}, null)) {
            OwnerDirectory owners = new OwnerDirectory(manifests, new PluginManifestLoader());

            assertEquals("The data.storageId 'shop' is declared by both 'app-orders' and 'app-billing'",
                assertThrows(ManifestLoadException.class, owners::ownerIds).getMessage());
        }
    }

    private URL plugin(String pluginId, String storageId) throws IOException {
        Path manifest = roots.resolve(pluginId + "/META-INF/brix/plugin-manifest.yaml");
        Files.createDirectories(manifest.getParent());
        Files.writeString(manifest, """
            apiVersion: brix.io/v1
            kind: Plugin
            metadata:
              pluginId: %1$s
              name: %1$s
              version: 3.3.0
              vendor: Brix
              license: Apache-2.0
            runtime:
              compiledAgainst: 3.2.0
              supportedRange: ">=3.2.0 <4.0.0"
            modules:
              - groupId: io.brix
                artifactId: %1$s-server
                version: 3.3.0
                moduleKind: plugin-server
            endpoints:
              provides: []
            capabilities:
              required: []
              optional: []
            queries:
              provides: []
              consumes: []
            commands:
              provides: []
              consumes: []
            events:
              publishes: []
              subscribes: []
            tasks:
              provides: []
            data:
              storageId: %2$s
              migrationLocation: db/migration/%1$s
            """.formatted(pluginId, storageId));
        return roots.resolve(pluginId).toUri().toURL();
    }
}
