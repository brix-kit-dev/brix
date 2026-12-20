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
package io.brix.architecture.guard.rules;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tngtech.archunit.core.importer.ClassFileImporter;
import io.brix.samples.fixturebeta.api.BetaStockQuery;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.jar.JarFile;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PluginManifestResourceRuleTest {

    private static final String MANIFEST = "META-INF/brix/plugin-manifest.yaml";

    private static final String PROVIDER = "META-INF/services/io.runtime.sdk.plugin.BrixPlugin";

    @TempDir
    Path directory;

    @Test
    @DisplayName("A plugin's artifact with its one manifest passes, and so does an artifact that publishes no plugin")
    void acceptsTheOneManifest() throws IOException {
        write(directory.resolve("server"), PROVIDER, MANIFEST);
        write(directory.resolve("api"));

        assertDoesNotThrow(() -> check(directory.resolve("server")));
        assertDoesNotThrow(() -> check(directory.resolve("api")));
    }

    @Test
    @DisplayName("A manifest at any other place fails, next to the manifest or alone, whether or not the artifact "
        + "publishes a plugin")
    void refusesAManifestAtAnotherPlace() throws IOException {
        for (String place : List.of("META-INF/plugin-manifest.json", "META-INF/plugin-manifest.yaml",
                "META-INF/plugin-manifest.yml", "META-INF/brix/plugin-manifest.json",
                "META-INF/brix/plugin-manifest.yml")) {
            Path module = directory.resolve(place.replace('/', '_'));
            write(module.resolve("server"), PROVIDER, MANIFEST, place);
            write(module.resolve("api"), place);

            for (String artifact : List.of("server", "api")) {
                AssertionError refused = assertThrows(AssertionError.class, () -> check(module.resolve(artifact)), place);
                assertTrue(refused.getMessage().contains(artifact + "/" + place), refused.getMessage());
            }
        }
    }

    @Test
    @DisplayName("A provider without the manifest fails, in a module's classes and in a JAR")
    void refusesAProviderWithoutItsManifest() throws IOException {
        write(directory.resolve("server"), PROVIDER);
        Path jar = directory.resolve("server.jar");
        try (FileSystem contents = FileSystems.newFileSystem(URI.create("jar:" + jar.toUri()), Map.of("create", "true"))) {
            write(contents.getPath("/"), PROVIDER);
        }

        for (Path artifact : List.of(directory.resolve("server"), jar)) {
            AssertionError refused = assertThrows(AssertionError.class, () -> check(artifact));
            assertTrue(refused.getMessage().contains("BrixPlugin provider without " + MANIFEST), refused.getMessage());
            assertTrue(refused.getMessage().contains(artifact.getFileName().toString()), refused.getMessage());
        }
    }

    @Test
    @DisplayName("A manifest whose artifact publishes no plugin fails (root BRX-RS-MANIFEST-011)")
    void refusesAManifestWithoutItsProvider() throws IOException {
        write(directory.resolve("server"), MANIFEST);

        AssertionError refused = assertThrows(AssertionError.class, () -> check(directory.resolve("server")));

        assertTrue(refused.getMessage().contains("Plugin manifest without " + PROVIDER), refused.getMessage());
        assertTrue(refused.getMessage().contains("server/"), refused.getMessage());
    }

    private static void check(Path artifact) throws IOException {
        if (Files.isDirectory(artifact)) {
            PluginManifestResourceRule.rule().check(new ClassFileImporter().importPath(artifact));
            return;
        }
        try (JarFile jar = new JarFile(artifact.toFile())) {
            PluginManifestResourceRule.rule().check(new ClassFileImporter().importJar(jar));
        }
    }

    /** Writes an artifact with one class and the given resources. */
    private static void write(Path artifact, String... resources) throws IOException {
        String classFile = BetaStockQuery.class.getName().replace('.', '/') + ".class";
        Files.createDirectories(artifact.resolve(classFile).getParent());
        try (InputStream compiled = BetaStockQuery.class.getClassLoader().getResourceAsStream(classFile)) {
            Files.write(artifact.resolve(classFile), compiled.readAllBytes());
        }
        for (String resource : resources) {
            Files.createDirectories(artifact.resolve(resource).getParent());
            Files.writeString(artifact.resolve(resource), "any text");
        }
    }
}
