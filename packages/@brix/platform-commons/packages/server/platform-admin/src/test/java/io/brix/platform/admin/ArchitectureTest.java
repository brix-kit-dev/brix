/*
 * Copyright 2026 Brix Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.admin;

import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.junit.ArchTests;
import io.brix.architecture.guard.BrixArchitectureRules;
import io.brix.architecture.guard.ModuleClasses;

/**
 * platform-admin is a {@code moduleKind=platform-operational} module (root BRX-RS-LAYER-017): it runs the operational
 * profile over all its classes.
 *
 * <p>The test reads the module's own classes with {@link ModuleClasses}, whatever their packages, and no other
 * module's (standard-link queue item 25, 25b, D197).</p>
 */
@AnalyzeClasses(locations = ModuleClasses.class)
class ArchitectureTest {

    @ArchTest
    static final ArchTests operationalRules = BrixArchitectureRules.operationalProfile();
}
