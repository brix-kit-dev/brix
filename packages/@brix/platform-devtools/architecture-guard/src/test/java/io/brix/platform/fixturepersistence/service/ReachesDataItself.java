/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.platform.fixturepersistence.service;

import io.runtime.sdk.capability.DatabaseCapability;
import java.sql.Connection;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.springframework.jdbc.core.JdbcTemplate;

/** A platform plugin's service class that reaches the database itself: forbidden (root A-13, BRX-RS-DATA-025). */
public final class ReachesDataItself {

    /**
     * JDBC: takes a connection from a data source.
     *
     * @param dataSource the data source
     * @return a connection
     * @throws SQLException when the database refuses
     */
    public Connection connection(DataSource dataSource) throws SQLException {
        return dataSource.getConnection();
    }

    /**
     * JDBC: Spring's template.
     *
     * @return the type
     */
    public Class<JdbcTemplate> template() {
        return JdbcTemplate.class;
    }

    /**
     * Another way to data: the migration engine.
     *
     * @return the type
     */
    public Class<Flyway> migrate() {
        return Flyway.class;
    }

    /**
     * Another way to data: the deprecated capability that names the dialect.
     *
     * @param database the capability
     * @return the dialect
     */
    public String dialect(DatabaseCapability database) {
        return database.getDialect();
    }
}
