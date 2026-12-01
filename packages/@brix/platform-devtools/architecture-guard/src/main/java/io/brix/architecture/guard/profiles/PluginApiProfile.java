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
package io.brix.architecture.guard.profiles;

import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.junit.ArchTests;
import com.tngtech.archunit.lang.ArchRule;
import io.brix.architecture.guard.rules.ApiContractRule;

/**
 * Rules for a plugin's api artifact, the module of {@code moduleKind=plugin-api} (root BRX-RS-MANIFEST-006): every rule
 * of the plugin profile, and the rules of a published contract on top.
 *
 * <p>The module's test chooses this profile by its moduleKind (root BRX-RS-MANIFEST-009) and imports the module's own
 * classes, which the contract rule takes as the module:</p>
 * <pre>{@code
 * @AnalyzeClasses(locations = ModuleClasses.class)
 * class ArchitectureTest {
 *     @ArchTest
 *     static final ArchTests apiRules = BrixArchitectureRules.pluginApiProfile();
 * }
 * }</pre>
 *
 * @author Brix Architecture Team
 * @since 3.3.0
 */
public final class PluginApiProfile {

    private PluginApiProfile() {
    }

    /** Every rule of the plugin profile: an api artifact is plugin code. */
    @ArchTest
    static final ArchTests pluginBaseline = ArchTests.in(PluginProfile.class);

    /**
     * Only the contract types: the JDK's {@code java} packages, the L2A contract and the module's own classes, judged by
     * what a class writes (root BRX-RS-MANIFEST-006, §3.2, BRX-RS-LAYER-004); a module lists the classes that already
     * used more
     */
    @ArchTest
    static final ArchRule onlyContractTypes = ApiContractRule.onlyContractTypes();

    /**
     * No implementation: nothing of the runtime side of the L2A contract, the plugin SPI and its contexts, internal
     * contract providers, capabilities, their handles and registry, the old runtime entry, the host and the tracing types
     * (root BRX-RS-MANIFEST-006, MANIFEST-011, LAYER-005)
     */
    @ArchTest
    static final ArchRule noRuntimeSide = ApiContractRule.noRuntimeSide();
}
