/*
 * Copyright 2026 Brix Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.brix.architecture.guard.rules;

import com.tngtech.archunit.lang.ArchRule;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/**
 * A plugin reaches its data only through {@code PersistenceCapability} (root A-13, BRX-RS-DATA-024, DATA-025): it maps
 * its entities, declares Spring Data repository interfaces queried in JPQL, takes them from the capability and works in
 * the unit of work the runtime opens for it. The runtime's persistence adapter holds the connections, the ORM, the
 * transactions and the migrations, and turns failures into {@code PersistenceCapabilityException} codes.
 *
 * <p>Each rule refuses one part of DATA-025's list. A rule checks every class the module's test imports, whatever its
 * package, and fails when the test imports none (standard-link plan queue item 23, D185). JDBC drivers and connection
 * pools are refused by {@link NoInfrastructureSdkRule#noJdbcDriverOrPool()}.</p>
 *
 * @author Brix Architecture Team
 * @since 3.2.0
 */
public final class PersistenceBoundaryRule {

    /** JDBC: the JDK's {@code java.sql} and {@code javax.sql}, and Spring's JDBC templates and data source support. */
    private static final String[] JDBC = {
        "java.sql..", "javax.sql..", "org.springframework.jdbc.."
    };

    /**
     * The other ways to data: Spring's ORM and DAO support, their exception types included; the migration engines; the
     * SQL and ORM libraries other than the whitelisted Jakarta Persistence and Spring Data; the reactive drivers' SPI.
     */
    private static final String[] OTHER_DATA_ACCESS = {
        "org.springframework.orm..", "org.springframework.dao..",
        "org.flywaydb..", "liquibase..",
        "org.jooq..", "org.apache.ibatis..", "org.mybatis..", "com.baomidou..", "com.querydsl..",
        "org.eclipse.persistence..", "org.apache.openjpa..",
        "io.r2dbc.."
    };

    /** The deprecated capability that hands a plugin the database's dialect and names (root BRX-RS-DATA-041). */
    public static final String DATABASE_CAPABILITY = "io.runtime.sdk.capability.DatabaseCapability";

    private PersistenceBoundaryRule() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Refuses JDBC: a connection, a {@code DataSource}, a JDBC template, SQL of the plugin's own.
     *
     * @return ArchUnit rule instance
     */
    public static ArchRule noJdbcApi() {
        return noClasses()
                .should().dependOnClassesThat()
                .resideInAnyPackage(JDBC)
                .because("root A-13, DATA-025: a plugin holds no connection, DataSource or JDBC template and runs no SQL "
                        + "of its own. Use the repositories and the unit of work of PersistenceCapability");
    }

    /**
     * Refuses the other ways to data: Spring ORM and DAO, the migration engines, other SQL and ORM libraries, R2DBC and
     * {@value #DATABASE_CAPABILITY}.
     *
     * @return ArchUnit rule instance
     */
    public static ArchRule noOtherDataAccessApi() {
        return noClasses()
                .should().dependOnClassesThat()
                .resideInAnyPackage(OTHER_DATA_ACCESS)
                .orShould().dependOnClassesThat()
                .haveFullyQualifiedName(DATABASE_CAPABILITY)
                .because("root A-13, DATA-025, DATA-031, DATA-041, DATA-042: a plugin uses no other ORM, SQL library or "
                        + "migration engine, no Spring ORM or DAO support and no DatabaseCapability, and judges no ORM "
                        + "or database exception type. Data goes through PersistenceCapability, the runtime runs the "
                        + "migrations, and failures arrive as PersistenceCapabilityException codes");
    }
}
