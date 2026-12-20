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
package io.runtime.manifest.version;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A host reads the version of the runtime it carries from the runtime's artifacts (standard-link plan D301). */
class ArtifactVersionTest {

    private static final String SDK = "runtime-sdk-api";

    @Test
    void itIsTheVersionTheArtifactIsBuiltAs() throws IOException {
        Matcher built = Pattern.compile("<artifactId>runtime-sdk-parent</artifactId>\\s*<version>([^<]+)</version>")
            .matcher(Files.readString(Path.of("../runtime-sdk-api/pom.xml")));
        assertThat(built.find()).isTrue();

        assertThat(ArtifactVersion.read(SDK, getClass().getClassLoader())).hasToString(built.group(1));
    }

    @Test
    void aHostWithoutTheArtifactIsRefused() throws IOException {
        assertRefused("exactly one runtime-sdk-api");
    }

    @Test
    void aHostWithTheArtifactTwiceIsRefused(@TempDir Path one, @TempDir Path other) throws IOException {
        URL first = artifact(one, "version=3.2.0\n");
        URL second = artifact(other, "version=3.3.0\n");

        assertRefused("exactly one runtime-sdk-api, which says its version in "
            + "META-INF/brix/runtime-sdk-api.properties; on this class path: ["
            + first + "META-INF/brix/runtime-sdk-api.properties, "
            + second + "META-INF/brix/runtime-sdk-api.properties]", first, second);
    }

    @Test
    void anArtifactThatDoesNotSayItsVersionIsRefused(@TempDir Path unfilled, @TempDir Path silent) throws IOException {
        assertRefused("does not say the artifact's version: ${project.version}",
            artifact(unfilled, "version=${project.version}\n"));
        assertRefused("does not say the artifact's version: null", artifact(silent, ""));
    }

    private static void assertRefused(String reason, URL... classPath) throws IOException {
        try (URLClassLoader classLoader = new URLClassLoader(classPath, null)) {
            assertThatThrownBy(() -> ArtifactVersion.read(SDK, classLoader)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(reason);
        }
    }

    private static URL artifact(Path directory, String properties) throws IOException {
        Path file = directory.resolve("META-INF/brix/" + SDK + ".properties");
        Files.createDirectories(file.getParent());
        Files.writeString(file, properties);
        return directory.toUri().toURL();
    }
}
