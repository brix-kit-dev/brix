/*
 * Copyright 2026 Brix Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 */
package io.brix.architecture.guard.profiles;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.junit.ArchTests;
import com.tngtech.archunit.lang.ArchRule;
import io.brix.architecture.guard.BrixArchitectureRules;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Proves that the api profile (root BRX-RS-MANIFEST-006) runs every rule of the plugin profile and the api's own rules,
 * each a static {@code @ArchTest} field, and that {@code BrixArchitectureRules.pluginApiProfile()} is this profile.
 */
class PluginApiProfileTest {

    /** The api's own rules, next to the plugin profile. */
    private static final Set<String> API_RULES = Set.of("onlyContractTypes", "noRuntimeSide");

    @Test
    @DisplayName("The entry point is the api profile, and the api profile runs the whole plugin profile")
    void entryPointRunsThePluginProfileAndTheApiRules() throws ReflectiveOperationException {
        assertEquals(PluginApiProfile.class, BrixArchitectureRules.pluginApiProfile().getDefinitionLocation());
        Field baseline = PluginApiProfile.class.getDeclaredField("pluginBaseline");
        assertTrue(baseline.isAnnotationPresent(ArchTest.class) && Modifier.isStatic(baseline.getModifiers()));
        assertEquals(PluginProfile.class, ((ArchTests) baseline.get(null)).getDefinitionLocation());
    }

    @Test
    @DisplayName("Every rule of its own is a static @ArchTest field")
    void everyApiRuleIsAnArchTest() {
        List<Field> rules = Arrays.stream(PluginApiProfile.class.getDeclaredFields())
            .filter(field -> ArchRule.class.isAssignableFrom(field.getType()))
            .toList();
        assertEquals(API_RULES, rules.stream().map(Field::getName).collect(Collectors.toCollection(TreeSet::new)));
        for (Field field : rules) {
            assertTrue(field.isAnnotationPresent(ArchTest.class) && Modifier.isStatic(field.getModifiers()),
                field.getName());
        }
    }

    @Test
    @DisplayName("The contract field runs the contract rule: a framework type in an api class fails, the contract passes")
    void contractFieldRunsTheContractRule() {
        JavaClasses validated = new ClassFileImporter().importPackages("io.brix.samples.fixtureapi.validated");
        JavaClasses contract = new ClassFileImporter().importPackages("io.brix.samples.fixtureapi.api");

        AssertionError error = assertThrows(AssertionError.class, () -> PluginApiProfile.onlyContractTypes.check(validated));
        assertTrue(error.getMessage().contains("<jakarta.validation.constraints.NotBlank>"), error.getMessage());
        assertDoesNotThrow(() -> PluginApiProfile.onlyContractTypes.check(contract));
    }

    @Test
    @DisplayName("The runtime field runs the runtime rule: a handler factory in an api class fails, a contract passes")
    void runtimeFieldRunsTheRuntimeRule() {
        JavaClasses factory = new ClassFileImporter().importClasses(
            io.brix.samples.fixtureapi.runtime.MakesHandlers.class);
        JavaClasses contract = new ClassFileImporter().importPackages("io.brix.samples.fixtureapi.internal");

        AssertionError error = assertThrows(AssertionError.class, () -> PluginApiProfile.noRuntimeSide.check(factory));
        assertTrue(error.getMessage().contains("<io.runtime.sdk.plugin.HandlerFactory>"), error.getMessage());
        assertDoesNotThrow(() -> PluginApiProfile.noRuntimeSide.check(contract));
    }
}
