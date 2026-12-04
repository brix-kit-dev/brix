/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.samples.shipping.core;

import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.junit.ArchTests;

import io.brix.architecture.guard.BrixArchitectureRules;
import io.brix.architecture.guard.ModuleClasses;

/**
 * The guard's plugin rules on sample-shipping-core: no other plugin's implementation, no Runtime implementation,
 * no infrastructure clients (standard-link plan §11 point 1).
 *
 * <p>The test reads the module's own classes with {@link ModuleClasses}, whatever their packages, and no other
 * module's (standard-link queue item 25, 25b, D197).</p>
 */
@AnalyzeClasses(locations = ModuleClasses.class)
class ArchitectureTest {

    @ArchTest
    static final ArchTests rules = BrixArchitectureRules.pluginProfile();
}
