/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.tenant.support;

import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * A test on the tenant owner's tables, made by its own migrations. The classes that extend it share the tables and the
 * Spring context for a whole run, as making them takes most of the time; so each test empties what it fills. Each class
 * names {@code BRIX_P0_POSTGRES_URL} as its condition itself, since JUnit takes no condition from a superclass.
 */
@DataJpaTest(properties = {"spring.jpa.hibernate.ddl-auto=none", "spring.flyway.enabled=false"})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ContextConfiguration(classes = TenantDatabaseTest.JpaConfig.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
public abstract class TenantDatabaseTest {

    protected static final TenantPostgres DATABASE = new TenantPostgres();

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        DATABASE.migrate();
        DATABASE.dropAtTheEnd();
        DATABASE.nameTo(registry);
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    @EnableJpaRepositories(basePackages = "io.brix.platform.tenant.repository")
    @EntityScan(basePackages = "io.brix.platform.tenant.entity")
    static class JpaConfig {
    }
}
