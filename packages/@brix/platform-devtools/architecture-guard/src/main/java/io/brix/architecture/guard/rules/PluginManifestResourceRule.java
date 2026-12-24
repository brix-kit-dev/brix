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

import static com.tngtech.archunit.lang.SimpleConditionEvent.violated;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.all;

import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import java.util.List;

/**
 * A plugin is declared by one file, {@value #ACTIVE_MANIFEST} in the artifact that publishes its {@code BrixPlugin}
 * provider (root BRX-RS-MANIFEST-001, MANIFEST-003, MANIFEST-011).
 *
 * <p>The rule looks at the files next to the classes it is given: {@code target/classes} of a module, or the JAR the
 * classes come from. It refuses an artifact with a plugin manifest at another place, in JSON or in YAML, and an artifact
 * with a provider or a manifest but not both. The runtime reads that one file only, and a host with a manifest at
 * another place on its class path, or with one whose artifact publishes no plugin, does not start.</p>
 *
 * @author Brix Architecture Team
 * @since 3.0.10
 */
public final class PluginManifestResourceRule {

    /** The place of a plugin's manifest in its artifact. */
    public static final String ACTIVE_MANIFEST = "META-INF/brix/plugin-manifest.yaml";

    private static final String PLUGIN_PROVIDER = "META-INF/services/io.runtime.sdk.plugin.BrixPlugin";

    private static final List<String> OTHER_PLACES = List.of(
        "META-INF/plugin-manifest.json",
        "META-INF/plugin-manifest.yaml",
        "META-INF/plugin-manifest.yml",
        "META-INF/brix/plugin-manifest.json",
        "META-INF/brix/plugin-manifest.yml");

    private PluginManifestResourceRule() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Returns the rule.
     *
     * @return the rule
     */
    public static ArchRule rule() {
        return all(ModuleArtifact.artifactsOf(type -> true)).should(declareTheirPluginInOnePlace())
            .because("a plugin has one declaration, the one the runtime reads "
                + "(root BRX-RS-MANIFEST-001, MANIFEST-003, MANIFEST-011)");
    }

    private static ArchCondition<ModuleArtifact> declareTheirPluginInOnePlace() {
        return new ArchCondition<>("declare their plugin in " + ACTIVE_MANIFEST + " and nowhere else") {
            @Override
            public void check(ModuleArtifact artifact, ConditionEvents events) {
                for (String place : OTHER_PLACES) {
                    if (artifact.holds(place)) {
                        events.add(violated(artifact, "Plugin manifest at another place: " + artifact.root() + place));
                    }
                }
                boolean provider = artifact.holds(PLUGIN_PROVIDER);
                boolean manifest = artifact.holds(ACTIVE_MANIFEST);
                if (provider && !manifest) {
                    events.add(violated(artifact,
                        "BrixPlugin provider without " + ACTIVE_MANIFEST + ": " + artifact.root()));
                }
                if (manifest && !provider) {
                    events.add(violated(artifact,
                        "Plugin manifest without " + PLUGIN_PROVIDER + ": " + artifact.root()));
                }
            }
        };
    }
}
