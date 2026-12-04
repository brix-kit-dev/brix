/*
 * Copyright 2026 Brix Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.audit.server;

import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.junit.ArchTests;
import io.brix.architecture.guard.BrixArchitectureRules;
import io.brix.architecture.guard.ModuleClasses;

/**
 * platform-audit-server is the {@code moduleKind=plugin-server} artifact of the platform-audit Data Owner. It runs the plugin profile, by its moduleKind (root BRX-RS-MANIFEST-009), and the commons profile, which checks
 * the whole module for business plugins, Host source and the Runtime implementation (standard-link queue item 15,
 * D134).
 *
 * <p>The test reads the module's own classes with {@link ModuleClasses}, whatever their packages, and no other
 * module's (standard-link queue item 25, 25b, D197).</p>
 */
@AnalyzeClasses(locations = ModuleClasses.class)
class ArchitectureTest {

    @ArchTest
    static final ArchTests pluginRules = BrixArchitectureRules.pluginProfile();

    @ArchTest
    static final ArchTests platformRules = BrixArchitectureRules.commonsProfile();
}
