/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.platform.fixturepersistence.containerlisted;

import java.sql.Connection;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;

/**
 * A platform plugin's configuration that its module lists for the container rule
 * (META-INF/brix/guard/container-persistence-users.txt of the guard's test resources): that rule lets it through, its
 * nested class too. It also uses JDBC, which the list does not let through.
 */
@EnableJpaRepositories(basePackages = "io.brix.platform.fixturepersistence.containerlisted")
@EntityScan(basePackages = "io.brix.platform.fixturepersistence.containerlisted")
public final class ListedPersistenceConfiguration {

    /**
     * JDBC, refused whatever the container list says.
     *
     * @return the type
     */
    public Class<Connection> jdbc() {
        return Connection.class;
    }

    /** A nested class, listed with its outer class. */
    @ComponentScan(basePackages = "io.brix.platform.fixturepersistence.containerlisted")
    public static final class Inner {
    }
}
