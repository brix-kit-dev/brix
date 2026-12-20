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

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import io.runtime.sdk.plugin.BrixPlugin;

/** A class path on which the test plugin is an artifact of its own, as a plugin's server artifact is on a host's. */
final class PluginArtifact extends URLClassLoader {

    private static final String PLUGIN = ServiceLoadedTestPlugin.class.getName();

    private static final String CLASS_FILE = PLUGIN.replace('.', '/') + ".class";

    PluginArtifact(Path artifact) throws IOException {
        super(new URL[] {artifact.toUri().toURL()}, PluginArtifact.class.getClassLoader());
        Path file = artifact.resolve(CLASS_FILE);
        Files.createDirectories(file.getParent());
        try (var compiled = PluginArtifact.class.getClassLoader().getResourceAsStream(CLASS_FILE)) {
            Files.write(file, compiled.readAllBytes());
        }
    }

    /** The text of the manifest that declares the test plugin on the test class path. */
    static String manifest() throws IOException {
        try (var manifest = PluginArtifact.class.getClassLoader()
                .getResourceAsStream("META-INF/brix/plugin-manifest.yaml")) {
            return new String(manifest.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    static Path write(Path artifact, String resource, String text) throws IOException {
        Path file = artifact.resolve(resource);
        Files.createDirectories(file.getParent());
        return Files.writeString(file, text);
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
