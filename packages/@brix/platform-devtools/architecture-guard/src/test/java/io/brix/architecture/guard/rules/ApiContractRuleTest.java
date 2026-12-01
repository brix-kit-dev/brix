/*
 * Copyright 2026 Brix Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 */
package io.brix.architecture.guard.rules;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import io.brix.platform.fixtureapi.listed.ListedLegacyRequest;
import io.brix.platform.fixtureapi.listed.UnlistedRequest;
import io.brix.samples.fixtureapi.runtime.ExtendsModule;
import io.brix.samples.fixtureapi.runtime.HandlesEvents;
import io.brix.samples.fixtureapi.runtime.HoldsCapability;
import io.brix.samples.fixtureapi.runtime.HoldsPluginContext;
import io.brix.samples.fixtureapi.runtime.KnowsHost;
import io.brix.samples.fixtureapi.runtime.LooksUpRegistry;
import io.brix.samples.fixtureapi.runtime.MakesHandlers;
import io.brix.samples.fixtureapi.runtime.MarkedModule;
import io.brix.samples.fixtureapi.runtime.ProvidesContract;
import io.brix.samples.fixtureapi.runtime.ReadsRuntimeContext;
import io.brix.samples.fixtureapi.runtime.RecordsInvocation;
import io.brix.samples.fixtureapi.runtime.TakesUnitOfWork;
import io.brix.samples.fixtureapi.split.Header;
import io.brix.samples.fixtureapi.split.Letter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Proves the rules of an api artifact (root BRX-RS-MANIFEST-006). The contract rule: a contract written with the JDK,
 * the L2A contract types and its own classes passes; a framework or library type, annotation-only or class-retained,
 * another plugin's type and a JDK type outside the {@code java} packages each fail, named; an annotation counts with
 * what the class sets on it, not with its members' defaults; a class the module lists passes this rule only. The
 * runtime rule: each kind of the L2A runtime side fails, an internal contract in L2A value types passes. A module
 * without classes fails both.
 */
class ApiContractRuleTest {

    private static final String FIXTURES = "io.brix.samples.fixtureapi.";

    @Test
    @DisplayName("A contract of generated records and constants over the JDK, the L2A contract and its own classes passes")
    void contractTypesPass() {
        JavaClasses contract = new ClassFileImporter().importPackages(FIXTURES + "api");

        assertDoesNotThrow(() -> ApiContractRule.onlyContractTypes().check(contract));
    }

    @Test
    @DisplayName("A framework or library type, another plugin's type and a javax type each fail, named with the class, on a "
        + "type, a field, a method, a parameter or inside a nested annotation")
    void otherTypesFail() {
        Map<String, String> refused = Map.of(
            "validated", "<jakarta.validation.constraints.NotBlank>",
            "paramonly", "<jakarta.validation.constraints.NotBlank>",
            "swagger", "<io.swagger.v3.oas.annotations.media.Schema>",
            "jackson", "<com.fasterxml.jackson.annotation.JsonFormat>",
            "paged", "<org.springframework.data.domain.Pageable>",
            "lombok", "<lombok.Generated>",
            "nested", "names <org.springframework.data.domain.Page> in @Example(type)",
            "other", "<io.brix.samples.fixtureotherapi.api.OtherReference>",
            "jdk", "<javax.sql.DataSource>");
        refused.forEach((module, type) -> {
            JavaClasses classes = new ClassFileImporter().importPackages(FIXTURES + module);
            AssertionError error = assertThrows(AssertionError.class,
                () -> ApiContractRule.onlyContractTypes().check(classes), module);
            assertTrue(error.getMessage().contains(type), type + " in " + error.getMessage());
            assertTrue(error.getMessage().contains(FIXTURES + module + "."), module + " in " + error.getMessage());
        });
    }

    @Test
    @DisplayName("A service signature with Spring Data's Page and Pageable fails for both, its own view type does not")
    void springDataPagingFails() {
        JavaClasses classes = new ClassFileImporter().importPackages(FIXTURES + "paged");

        AssertionError error = assertThrows(AssertionError.class, () -> ApiContractRule.onlyContractTypes().check(classes));
        assertTrue(error.getMessage().contains("<org.springframework.data.domain.Page>"), error.getMessage());
        assertTrue(error.getMessage().contains("<org.springframework.data.domain.Pageable>"), error.getMessage());
        assertFalse(error.getMessage().contains("OrderView>"), error.getMessage());
    }

    @Test
    @DisplayName("An annotation counts with the values a class sets on it, not with its members' defaults")
    void annotationDefaultsDoNotCount() {
        JavaClasses dated = new ClassFileImporter().importClasses(io.brix.samples.fixtureapi.jackson.JsonDated.class);
        JavaClasses shaped = new ClassFileImporter().importClasses(io.brix.samples.fixtureapi.jackson.JsonShaped.class);

        AssertionError byDefault = assertThrows(AssertionError.class,
            () -> ApiContractRule.onlyContractTypes().check(dated));
        assertTrue(byDefault.getMessage().contains("is annotated with <com.fasterxml.jackson.annotation.JsonFormat>"),
            byDefault.getMessage());
        assertFalse(byDefault.getMessage().contains("JsonFormat$Shape"), byDefault.getMessage());
        AssertionError setByTheClass = assertThrows(AssertionError.class,
            () -> ApiContractRule.onlyContractTypes().check(shaped));
        assertTrue(setByTheClass.getMessage().contains(
            "names <com.fasterxml.jackson.annotation.JsonFormat$Shape> in @JsonFormat(shape)"), setByTheClass.getMessage());
    }

    @Test
    @DisplayName("The module is what the test imports: a type of the same package fails when it belongs to another module")
    void theModuleIsWhatTheTestImports() {
        JavaClasses both = new ClassFileImporter().importClasses(Letter.class, Header.class);
        JavaClasses letterOnly = new ClassFileImporter().importClasses(Letter.class);

        assertDoesNotThrow(() -> ApiContractRule.onlyContractTypes().check(both));
        AssertionError error = assertThrows(AssertionError.class,
            () -> ApiContractRule.onlyContractTypes().check(letterOnly));
        assertTrue(error.getMessage().contains("<" + Header.class.getName() + ">"), error.getMessage());
    }

    @Test
    @DisplayName("A class on the module's list and its nested class pass the contract rule, and only that rule")
    void listedClassPassesItsRuleOnly() {
        JavaClasses listed = new ClassFileImporter().importClasses(ListedLegacyRequest.class, ListedLegacyRequest.Inner.class);

        assertDoesNotThrow(() -> ApiContractRule.onlyContractTypes().check(listed));
        AssertionError error = assertThrows(AssertionError.class, () -> PersistenceBoundaryRule.noJdbcApi().check(listed));
        assertTrue(error.getMessage().contains("<java.sql.Connection>"), error.getMessage());
    }

    @Test
    @DisplayName("An unlisted class still fails the contract rule in a module that lists another class")
    void unlistedClassNextToAListedOneFails() {
        JavaClasses module = new ClassFileImporter().importClasses(ListedLegacyRequest.class,
            ListedLegacyRequest.Inner.class, UnlistedRequest.class);

        AssertionError error = assertThrows(AssertionError.class, () -> ApiContractRule.onlyContractTypes().check(module));
        assertTrue(error.getMessage().contains(UnlistedRequest.class.getName()), error.getMessage());
        assertFalse(error.getMessage().contains(ListedLegacyRequest.class.getName()), error.getMessage());
    }

    @Test
    @DisplayName("A module without classes fails: the rule must check something")
    void aModuleWithoutClassesFails(@TempDir Path directory) throws IOException {
        JavaClasses none = new ClassFileImporter().importPath(Files.createDirectories(directory.resolve("empty")));

        assertThrows(AssertionError.class, () -> ApiContractRule.onlyContractTypes().check(none));
        assertThrows(AssertionError.class, () -> ApiContractRule.noRuntimeSide().check(none));
    }

    @Test
    @DisplayName("Each kind of the L2A runtime side fails in an api class, on its own and named")
    void runtimeSideFails() {
        Map<Class<?>, String> refused = new LinkedHashMap<>();
        refused.put(MakesHandlers.class, "io.runtime.sdk.plugin.HandlerFactory");
        refused.put(HoldsPluginContext.class, "io.runtime.sdk.plugin.PluginContext");
        refused.put(ProvidesContract.class, "io.runtime.sdk.internalcontract.InternalContractProvider");
        refused.put(HoldsCapability.class, "io.runtime.sdk.capability.PersistenceCapability");
        refused.put(TakesUnitOfWork.class, "io.runtime.sdk.capability.UnitOfWork");
        refused.put(LooksUpRegistry.class, "io.runtime.sdk.capability.registry.CapabilityRegistry");
        refused.put(ExtendsModule.class, "io.runtime.sdk.support.AbstractModule");
        refused.put(ReadsRuntimeContext.class, "io.runtime.sdk.context.RuntimeContext");
        refused.put(MarkedModule.class, "io.runtime.sdk.annotation.Module");
        refused.put(HandlesEvents.class, "io.runtime.sdk.annotation.EventHandler");
        refused.put(KnowsHost.class, "io.runtime.sdk.host.HostType");
        refused.put(RecordsInvocation.class, "io.runtime.sdk.tracing.CapabilityInvocation");
        refused.forEach((type, target) -> {
            JavaClasses module = new ClassFileImporter().importClasses(type);
            AssertionError error = assertThrows(AssertionError.class, () -> ApiContractRule.noRuntimeSide().check(module),
                type.getSimpleName());
            assertTrue(error.getMessage().contains("<" + target + ">"), target + " in " + error.getMessage());
            assertTrue(error.getMessage().contains(type.getName()), type.getName() + " in " + error.getMessage());
        });
    }

    @Test
    @DisplayName("An internal contract in L2A value types passes both rules: its command names its target tenant")
    void internalContractInL2aValueTypesPasses() {
        JavaClasses contract = new ClassFileImporter().importPackages(FIXTURES + "internal", FIXTURES + "api");

        assertDoesNotThrow(() -> ApiContractRule.noRuntimeSide().check(contract));
        assertDoesNotThrow(() -> ApiContractRule.onlyContractTypes().check(contract));
    }
}
