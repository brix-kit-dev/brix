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

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import com.zaxxer.hikari.HikariDataSource;

/**
 * The adapter works on the host's own connection pool (convergence list point 45v-4): it makes no second one, whatever
 * {@code brix.infra.database.url} says, and hands nobody a connection.
 */
class DatabaseAutoConfigurationTest {

    @Test
    void itAddsTheseBeansToTheHostsPoolAndNoOther() {
        new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(DataSourceAutoConfiguration.class,
                DatabaseAutoConfiguration.class))
            .withBean(MeterRegistry.class, SimpleMeterRegistry::new)
            .withPropertyValues("spring.datasource.url=jdbc:h2:mem:the-host",
                "brix.infra.database.url=jdbc:h2:mem:second")
            .run(context -> {
                assertThat(context).hasSingleBean(HikariDataSource.class);
                assertThat(context.getBean(HikariDataSource.class).getJdbcUrl()).isEqualTo("jdbc:h2:mem:the-host");
                assertThat(Arrays.stream(context.getBeanDefinitionNames())
                        .filter(name -> String.valueOf(context.getBeanFactory().getBeanDefinition(name)
                            .getResourceDescription()).contains("DatabaseAutoConfiguration")))
                    .containsExactlyInAnyOrder("connectionSettings", "databaseHealthIndicator",
                        "hikariPoolMetricsExporter");
            });
    }
}
