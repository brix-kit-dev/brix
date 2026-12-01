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
package io.brix.architecture.guard;

import com.tngtech.archunit.junit.ArchTests;


import io.brix.architecture.guard.profiles.AdapterProfile;
import io.brix.architecture.guard.profiles.CommonsProfile;
import io.brix.architecture.guard.profiles.CoreProfileV2;
import io.brix.architecture.guard.profiles.HostProfile;
import io.brix.architecture.guard.profiles.PluginApiProfile;
import io.brix.architecture.guard.profiles.PluginProfile;
import io.brix.architecture.guard.profiles.OperationalProfile;
import io.brix.architecture.guard.profiles.SdkProfile;

/**
 * Brix Architecture Rules Entry Point
 *
 * <p>Provides preset rule profiles covering 13 architecture red lines.</p>
 *
 * <h2>Usage</h2>
 * <pre>{@code
 * @AnalyzeClasses(packages = "io.brix.samples.orders")
 * class ArchitectureTest {
 *     @ArchTest
 *     static final ArchTests rules = BrixArchitectureRules.pluginProfile();
 * }
 * }</pre>
 *
 * <h2>Rule Profiles</h2>
 * <table>
 *   <tr><th>Profile</th><th>Target Layer</th><th>Rules</th></tr>
 *   <tr><td>{@link #pluginProfile()}</td><td>Plugin (Business Modules)</td><td>13 red lines, every class of the module</td></tr>
 *   <tr><td>{@link #pluginApiProfile()}</td><td>Plugin api ({@code moduleKind=plugin-api})</td><td>Plugin profile plus
 *       the published contract's rules (root BRX-RS-MANIFEST-006)</td></tr>
 *   <tr><td>{@link #coreProfileV2()}</td><td>Plugin Core</td><td>Plugin baseline plus R1.1 core adjudication</td></tr>
 *   <tr><td>{@link #hostProfile()}</td><td>Host Layer</td><td>Ultra-thin shell rules</td></tr>
 *   <tr><td>{@link #adapterProfile()}</td><td>Infra Adapters</td><td>Adapter isolation rules</td></tr>
 *   <tr><td>{@link #sdkProfile()}</td><td>Runtime SDK</td><td>SDK API stability rules</td></tr>
 *   <tr><td>{@link #commonsProfile()}</td><td>Platform Commons</td><td>Utility library isolation</td></tr>
 * </table>
 *
 * <h2>Architecture Red Lines (13)</h2>
 * <ol>
 *   <li>Plugins must not directly depend on infrastructure</li>
 *   <li>Plugins must not bypass Runtime Shell</li>
 *   <li>Frontend View layer must not directly call Repository</li>
 *   <li>Host layer must be ultra-thin</li>
 *   <li>Plugins must support independent start/stop</li>
 *   <li>Frontend and backend physical separation</li>
 *   <li>Configuration must go through ConfigStore</li>
 *   <li>Data isolation (Data Ownership)</li>
 *   <li>API version compatibility</li>
 *   <li>Fault Isolation</li>
 *   <li>No circular dependencies</li>
 *   <li>Security boundary cannot be bypassed</li>
 *   <li>Cross-service event consistency (Transactional Outbox)</li>
 * </ol>
 *
 * @author Brix Architecture Team
 * @since 3.1.0
 */
public final class BrixArchitectureRules {

    private BrixArchitectureRules() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Plugin layer rule profile.
     *
     * <p>For all plugin modules (e.g., booking, identity, products), api, core and server alike.
     * Enforces all architecture constraints to prevent cross-layer access. The rules check every class the module's
     * test imports, so the test imports the module's own packages.</p>
     *
     * @return ArchTests rule set
     */
    public static ArchTests pluginProfile() {
        return ArchTests.in(PluginProfile.class);
    }

    /**
     * Plugin api rule profile (root BRX-RS-MANIFEST-006).
     *
     * <p>For {@code moduleKind=plugin-api} modules, a plugin's published contract: every rule of the plugin profile, and
     * the rules of an api artifact, which uses only the JDK, the L2A contract and its own classes. The module's test
     * chooses it by the module's moduleKind and imports the module's own classes ({@link ModuleClasses}).</p>
     *
     * @return ArchTests rule set
     */
    public static ArchTests pluginApiProfile() {
        return ArchTests.in(PluginApiProfile.class);
    }

    /**
     * Plugin-core rule profile for the v3.0.9 Phase 1 adjudication.
     *
     * <p>Use this profile for {@code *-core} modules. It keeps the plugin
     * red-line baseline and adds the R1.1 decision that plugin-core is
     * application core plus persistence contract: JPA/Jakarta persistence
     * contracts are allowed, while controllers, direct middleware clients,
     * infrastructure adapters, and misplaced transaction boundaries remain
     * forbidden.</p>
     *
     * @return ArchTests rule set
     */
    @Deprecated(since = "3.2.0", forRemoval = false)
    public static ArchTests coreProfileV2() {
        return ArchTests.in(CoreProfileV2.class);
    }

    /**
     * Host layer rule profile (relaxed constraints).
     *
     * <p>For host-shell-standalone and host-shell-embedded.
     * Host layer may use infrastructure adapters and Spring APIs directly,
     * but still follows HTTP client and event publishing constraints.</p>
     *
     * @return ArchTests rule set
     */
    @Deprecated(since = "3.2.0", forRemoval = false)
    public static ArchTests hostProfile() {
        return ArchTests.in(HostProfile.class);
    }

    /**
     * Infrastructure adapter layer rule profile.
     *
     * <p>For infra-adapter-* modules. Enforces adapter isolation
     * and prevents third-party type leakage.</p>
     *
     * @return ArchTests rule set
     */
    public static ArchTests adapterProfile() {
        return ArchTests.in(AdapterProfile.class);
    }

    /**
     * Runtime SDK layer rule profile.
     *
     * <p>For runtime-sdk-api module. Enforces API stability
     * and prevents dependency on implementation layers.</p>
     *
     * @return ArchTests rule set
     */
    public static ArchTests sdkProfile() {
        return ArchTests.in(SdkProfile.class);
    }

    /**
     * Platform commons layer rule profile.
     *
     * <p>For platform-commons modules. Enforces utility library
     * isolation and prevents business logic dependencies.</p>
     *
     * @return ArchTests rule set
     */
    public static ArchTests commonsProfile() {
        return ArchTests.in(CommonsProfile.class);
    }

    /**
     * Platform operational module rule profile (root A-26, BRX-RS-LAYER-015, LAYER-016).
     *
     * <p>For {@code moduleKind=platform-operational} modules, such as platform-admin. Every rule checks every class
     * the module's test imports and fails when it imports none, so the test imports the module's own classes only.</p>
     *
     * @return operational rule set
     */
    public static ArchTests operationalProfile() {
        return ArchTests.in(OperationalProfile.class);
    }
}
