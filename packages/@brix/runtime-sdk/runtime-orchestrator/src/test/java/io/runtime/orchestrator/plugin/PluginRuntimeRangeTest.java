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

import static io.runtime.orchestrator.plugin.TestPluginRuntimes.start;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import io.runtime.manifest.version.ArtifactVersion;
import io.runtime.orchestrator.capability.DefaultCapabilityRegistry;
import io.runtime.sdk.plugin.BrixPlugin;
import io.runtime.sdk.plugin.PluginLifecycleState;

/**
 * A plugin's manifest says which runtime versions it supports, and a host loads it only when the runtime SDK it carries
 * is one of them (root BRX-RS-CAP-012, CAP-016; standard-link plan point 45h-2, D301).
 */
class PluginRuntimeRangeTest {

    private static final String PLUGIN_ID = "service-loaded-test";

    @ParameterizedTest(name = "{1}")
    @CsvSource({
        "9.0.0, '>=9.0.0 <10.0.0'",
        "3.0.10, '>=3.0.10 <3.1.0'",
        "3.1.0, 3.1.0"})
    @DisplayName("A host does not start with a required plugin that does not support its runtime")
    void aRequiredPluginThatDoesNotSupportTheRuntimeStopsTheHost(String compiledAgainst, String supported,
            @TempDir Path artifact) throws Exception {
        try (PluginArtifact classPath = artifactFor(compiledAgainst, supported, artifact)) {
            PluginRuntimeManager manager = manager(classPath, List.of(PLUGIN_ID));

            PluginRuntimeException refused = assertThrows(PluginRuntimeException.class, () -> start(manager));

            assertEquals("Plugin '" + PLUGIN_ID + "' supports runtime-sdk-api " + supported + ", but this host carries "
                + ArtifactVersion.read("runtime-sdk-api", getClass().getClassLoader()), refused.getMessage());
        }
    }

    @Test
    @DisplayName("An optional plugin that does not support the host's runtime is left out")
    void anOptionalPluginThatDoesNotSupportTheRuntimeIsLeftOut(@TempDir Path artifact) throws Exception {
        try (PluginArtifact classPath = artifactFor("9.0.0", ">=9.0.0 <10.0.0", artifact)) {
            PluginRuntimeState state = start(manager(classPath, List.of())).get(0);

            assertEquals(PLUGIN_ID, state.identity().pluginId());
            assertEquals(PluginLifecycleState.STOPPED, state.lifecycleState());
        }
    }

    @Test
    @DisplayName("A plugin that supports the host's runtime starts")
    void aPluginThatSupportsTheRuntimeStarts(@TempDir Path artifact) throws Exception {
        try (PluginArtifact classPath = artifactFor("3.2.0", ">=3.2.0 <4.0.0", artifact)) {
            PluginRuntimeState state = start(manager(classPath, List.of(PLUGIN_ID))).get(0);

            assertEquals(PluginLifecycleState.STARTED, state.lifecycleState());
        }
    }

    private static PluginArtifact artifactFor(String compiledAgainst, String supported, Path artifact)
            throws Exception {
        String manifest = PluginArtifact.manifest()
            .replace("compiledAgainst: 3.0.10", "compiledAgainst: " + compiledAgainst)
            .replace("supportedRange: \">=3.0.10 <4.0.0\"", "supportedRange: \"" + supported + "\"")
            .replace("""
                  required:
                    - id: io.example.capability.TestCapability
                      version: ">=3.0.10 <4.0.0"
                """, "  required: []\n");
        assertTrue(manifest.contains("supportedRange: \"" + supported + "\"")
            && manifest.contains("required: []"), manifest);
        PluginArtifact.write(artifact, "META-INF/brix/plugin-manifest.yaml", manifest);
        return new PluginArtifact(artifact);
    }

    private static PluginRuntimeManager manager(PluginArtifact classPath, List<String> required) throws Exception {
        BrixPlugin plugin = classPath.plugin();
        return TestPluginRuntimes.manager(
            () -> List.of(plugin),
            new ClasspathPluginRuntimeDescriptorResolver(classPath),
            new DefaultCapabilityRegistry(),
            required);
    }
}
