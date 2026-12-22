/*
 * Copyright 2026 Brix Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.persistence.jpa.config;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.orm.jpa.support.OpenEntityManagerInViewFilter;

/**
 * An owner's unit of work has a persistence context and a connection of its own (root BRX-RS-DATA-028, DATA-029;
 * convergence list point 45s-3), so a host that keeps an entity manager open for every request does not start.
 */
class OpenEntityManagerInViewTest {

    private static final String OPEN_IN_VIEW = "spring.jpa.open-in-view=";

    private final WebApplicationContextRunner host = new WebApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(DataSourceAutoConfiguration.class, HibernateJpaAutoConfiguration.class,
            JpaPersistenceAutoConfiguration.class))
        .withPropertyValues("spring.datasource.url=jdbc:h2:mem:in-view-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1",
            "spring.jpa.hibernate.ddl-auto=none");

    @Test
    void aWebHostAsSpringBootSetsItUpDoesNotStart() {
        assertRefused(host, "OpenEntityManagerInViewInterceptor");
        assertRefused(host.withPropertyValues(OPEN_IN_VIEW + true), "OpenEntityManagerInViewInterceptor");
    }

    @Test
    void aHostsOwnFilterOfTheKindStopsItToo() {
        assertRefused(host.withPropertyValues(OPEN_IN_VIEW + false).withBean(OpenEntityManagerInViewFilter.class),
            "OpenEntityManagerInViewFilter");
    }

    @Test
    void aHostThatSwitchesItOffStarts() {
        host.withPropertyValues(OPEN_IN_VIEW + false).run(context -> assertNull(context.getStartupFailure()));
    }

    @Test
    void aHostWithoutSpringWebStarts() {
        // Neither class loads there: both need Spring Web.
        new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(DataSourceAutoConfiguration.class,
                HibernateJpaAutoConfiguration.class, JpaPersistenceAutoConfiguration.class))
            .withPropertyValues("spring.datasource.url=jdbc:h2:mem:no-view-" + UUID.randomUUID(),
                "spring.jpa.hibernate.ddl-auto=none")
            .withClassLoader(new FilteredClassLoader("org.springframework.orm.jpa.support", "org.springframework.web"))
            .run(context -> assertNull(context.getStartupFailure()));
    }

    private static void assertRefused(WebApplicationContextRunner host, String by) {
        host.run(context -> {
            assertNotNull(context.getStartupFailure(), "the host started");
            String message = NestedExceptionUtils.getMostSpecificCause(context.getStartupFailure()).getMessage();
            assertTrue(message.contains("by an " + by + ",")
                && message.contains("set spring.jpa.open-in-view to false"), message);
        });
    }
}
