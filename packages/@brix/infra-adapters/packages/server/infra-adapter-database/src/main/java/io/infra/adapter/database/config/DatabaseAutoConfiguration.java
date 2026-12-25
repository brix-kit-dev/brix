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
package io.infra.adapter.database.config;

import io.infra.adapter.database.LostHostDetection;
import io.infra.adapter.database.SilentDatabaseDetection;
import io.infra.adapter.database.health.DatabaseHealthIndicator;
import io.infra.adapter.database.metrics.HikariPoolMetricsExporter;

import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;

/**
 * What the platform adds to the host's own connection pool, which Spring Boot makes from {@code spring.datasource}: the
 * database notices a lost host ({@link LostHostDetection}), the host notices a database that does not answer
 * ({@link SilentDatabaseDetection}), the pool shows in the host's health, and its metrics are exported. It makes no pool
 * and gives a plugin nothing: a plugin reaches its data through its {@code PersistenceCapability} (root
 * BRX-RS-DATA-025, DATA-041). {@code brix.infra.database.enabled=false} leaves it out.
 *
 * @author Brix Platform Authors
 * @since 3.0.0
 */
@AutoConfiguration
@ConditionalOnClass(HikariDataSource.class)
@ConditionalOnProperty(name = "brix.infra.database.enabled", havingValue = "true", matchIfMissing = true)
public class DatabaseAutoConfiguration {

    /**
     * Has the database notice when this host is lost, and this host when the database is silent, whoever makes the pool:
     * Spring Boot's own has its settings bound before this sees it, and has opened no connection yet.
     */
    @Bean
    static BeanPostProcessor connectionSettings() {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessBeforeInitialization(Object bean, String beanName) {
                if (bean instanceof HikariDataSource pool) {
                    LostHostDetection.apply(pool);
                    SilentDatabaseDetection.apply(pool);
                }
                return bean;
            }
        };
    }

    /**
     * Configures database health indicator for Actuator.
     *
     * <p>Reports database connectivity status at /actuator/health endpoint.
     * Includes HikariCP pool statistics for monitoring.</p>
     *
     * @param dataSource HikariCP data source for health checks
     * @return DatabaseHealthIndicator instance
     */
    @Bean
    @ConditionalOnMissingBean(DatabaseHealthIndicator.class)
    public DatabaseHealthIndicator databaseHealthIndicator(HikariDataSource dataSource) {
        return new DatabaseHealthIndicator(dataSource);
    }

    /**
     * Registers HikariCP connection pool metrics with Micrometer for Prometheus export.
     *
     * <p>Phase 5.2: Exports detailed HikariCP metrics under the {@code brix.hikari.connections.*}
     * namespace. These metrics are automatically available at {@code /actuator/prometheus}
     * when the Prometheus endpoint is enabled.</p>
     *
     * <p>Activates only when Micrometer's {@link MeterRegistry} is on the classpath,
     * ensuring this adapter remains usable without the observability stack.</p>
     *
     * <h4>Exported Metric Examples</h4>
     * <pre>
     * brix_hikari_connections_active{pool="HikariPool-1"}  5
     * brix_hikari_connections_idle{pool="HikariPool-1"}    15
     * brix_hikari_connections_usage_ratio{pool="HikariPool-1"}  0.25
     * </pre>
     *
     * @param dataSource    the HikariCP data source to monitor
     * @param meterRegistry the Micrometer meter registry
     * @return HikariCP metrics exporter bean
     */
    @Bean
    @ConditionalOnClass(MeterRegistry.class)
    @ConditionalOnBean(MeterRegistry.class)
    @ConditionalOnMissingBean(HikariPoolMetricsExporter.class)
    public HikariPoolMetricsExporter hikariPoolMetricsExporter(
            HikariDataSource dataSource,
            MeterRegistry meterRegistry) {
        return new HikariPoolMetricsExporter(dataSource, meterRegistry);
    }
}
