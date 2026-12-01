/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.samples.fixtureapi.jdk;

import javax.sql.DataSource;

/** An api type that uses a JDK type outside the {@code java} packages. */
public final class UsesJavaxSql {

    /**
     * The JDK type.
     *
     * @return the class
     */
    public Class<DataSource> dataSource() {
        return DataSource.class;
    }
}
