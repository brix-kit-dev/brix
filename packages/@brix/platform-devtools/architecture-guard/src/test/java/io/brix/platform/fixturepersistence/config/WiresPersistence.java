/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.platform.fixturepersistence.config;

import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;

/**
 * A platform plugin's configuration that lets the container build its repositories, register its entities and scan its
 * components, and that reaches for Spring Data's repository factory: forbidden (root BRX-RS-DATA-025, DATA-026, DATA-027).
 */
@EnableJpaRepositories(basePackages = "io.brix.platform.fixturepersistence")
@EntityScan(basePackages = "io.brix.platform.fixturepersistence")
@ComponentScan(basePackages = "io.brix.platform.fixturepersistence",
        excludeFilters = @ComponentScan.Filter(classes = WiresPersistence.class))
public final class WiresPersistence {

    /**
     * Spring Data's repository factory.
     *
     * @return the type
     */
    public Class<JpaRepositoryFactory> factory() {
        return JpaRepositoryFactory.class;
    }
}
