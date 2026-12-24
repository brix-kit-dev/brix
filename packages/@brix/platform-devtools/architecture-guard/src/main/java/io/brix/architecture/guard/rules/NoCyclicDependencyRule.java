/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.architecture.guard.rules;

import com.tngtech.archunit.lang.ArchRule;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/**
 * No Circular Dependency Rules - Red Line 11.
 *
 * <p>Inside a module the layers depend downward: server on core, core on domain. Between modules Maven refuses a
 * cycle, and between plugins the runtime refuses required queries that form one (root BRX-RS-LIFE-011).
 * runtime-sdk-api's independence from implementation layers is checked by {@code SdkProfile}.</p>
 *
 * <h2>Source</h2>
 * Clean Architecture / SOLID Dependency Inversion Principle
 *
 * @author Brix Architecture Team
 * @since 3.1.0
 */
public final class NoCyclicDependencyRule {

    private NoCyclicDependencyRule() {
        throw new UnsupportedOperationException("Utility class");
    }

    // ==================== Layer Rules ====================

    /**
     * Core layer must not depend on Server layer.
     *
     * <p>Dependencies should only flow downward: Server -&gt; Core -&gt; Domain.</p>
     *
     * @return ArchUnit rule instance
     */
    public static ArchRule coreNotDependOnServer() {
        return noClasses()
                .that().resideInAPackage("..core..")
                .should().dependOnClassesThat()
                .resideInAPackage("..server..")
                .because("Red Line 11: Core layer must not depend on Server layer. " +
                        "Only downward dependencies allowed.")
                .allowEmptyShould(true);
    }

    /**
     * Core layer must not depend on Adapter layer.
     *
     * @return ArchUnit rule instance
     */
    public static ArchRule coreNotDependOnAdapter() {
        return noClasses()
                .that().resideInAPackage("..core..")
                .should().dependOnClassesThat()
                .resideInAPackage("..adapter..")
                .because("Red Line 11: Core layer must not depend on Adapter layer.")
                .allowEmptyShould(true);
    }

    /**
     * Domain layer must not depend on infrastructure.
     *
     * @return ArchUnit rule instance
     */
    public static ArchRule domainNotDependOnInfrastructure() {
        return noClasses()
                .that().resideInAPackage("..domain..")
                .should().dependOnClassesThat()
                .resideInAnyPackage(
                        "..server..",
                        "..adapter..",
                        "..repository..",
                        "org.springframework.web..",
                        "org.springframework.data.."
                )
                .because("Red Line 11: Domain layer must be pure and not depend on infrastructure.")
                .allowEmptyShould(true);
    }
}
