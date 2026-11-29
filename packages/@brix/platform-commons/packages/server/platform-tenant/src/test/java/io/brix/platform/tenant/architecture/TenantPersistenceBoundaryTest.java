/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 */
package io.brix.platform.tenant.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import org.junit.jupiter.api.Test;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;


/**
 * platform-tenant leaves tenant isolation to the runtime and the persistence adapter.
 *
 * <p>Its {@code ArchitectureTest} runs the plugin profile, whose persistence rules hold the module to
 * PersistenceCapability: no JDBC, no entity manager or Hibernate API (its filters, statement inspectors, events and
 * boot SPI included), no Spring transactions, no Spring DAO exceptions, no repositories the container builds, no native
 * SQL (standard-link plan queue item 23). What stays here is outside those rules: platform-tenant guards no tenant with
 * aspects of its own.</p>
 */
class TenantPersistenceBoundaryTest {

    private static final JavaClasses TENANT = new ClassFileImporter()
        .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
        .importPackages("io.brix.platform.tenant");

    @Test
    void tenantDoesNotGuardTenantsWithAspects() {
        noClasses()
            .should().dependOnClassesThat().resideInAnyPackage("org.aspectj..")
            .because("the runtime binds the tenant scope and the persistence adapter enforces it "
                + "(BRX-RS-DATA-040, multi-tenant T-21)")
            .check(TENANT);
    }
}
