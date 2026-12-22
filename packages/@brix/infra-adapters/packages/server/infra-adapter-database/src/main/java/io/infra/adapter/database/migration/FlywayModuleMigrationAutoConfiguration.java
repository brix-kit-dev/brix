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
package io.infra.adapter.database.migration;

import javax.sql.DataSource;

import org.flywaydb.core.Flyway;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.jpa.autoconfigure.EntityManagerFactoryDependsOnPostProcessor;
import org.springframework.context.annotation.Bean;

/**
 * Runs the migrations of the plugins and platform modules on the class path at startup ({@link
 * FlywayModuleMigrationRunner}). What to run is in their manifests, and there is nothing to set in the host but {@code
 * brix.infra.database.migration.enabled=false}, for a host whose schema somebody else creates; the persistence adapter
 * checks the tables of every Owner with persistence at start all the same.
 *
 * @author Brix Platform Authors
 * @since 3.1.0
 */
@AutoConfiguration
@ConditionalOnClass(Flyway.class)
@ConditionalOnProperty(name = "brix.infra.database.migration.enabled", havingValue = "true", matchIfMissing = true)
public class FlywayModuleMigrationAutoConfiguration {

    /**
     * Runs the migrations while the host starts.
     *
     * @param dataSource the database of the host
     * @return the runner, once every migration has run
     */
    @Bean
    public FlywayModuleMigrationRunner flywayModuleMigrationRunner(DataSource dataSource) {
        return new FlywayModuleMigrationRunner(dataSource);
    }

    /**
     * Ensures Spring Boot's auto-configured {@code entityManagerFactory} bean depends on
     * {@code flywayModuleMigrationRunner}, so all per-module Flyway migrations complete before
     * Hibernate initializes.
     *
     * <p>This is the canonical Spring Boot pattern (mirrors {@code FlywayDependsOnPostProcessor}
     * inside {@code FlywayAutoConfiguration}) for guaranteeing migration-before-Hibernate ordering.
     * Without this, Hibernate's {@code hbm2ddl} (even in {@code validate} mode) and JPA repository
     * initialization can race with Flyway and observe an incomplete schema.</p>
     *
     * @return a {@link BeanFactoryPostProcessor} that registers the dependency
     */
    @Bean
    public static BeanFactoryPostProcessor flywayModuleMigrationEntityManagerFactoryDependsOnPostProcessor() {
        return new EntityManagerFactoryDependsOnPostProcessor("flywayModuleMigrationRunner") {
        };
    }
}
