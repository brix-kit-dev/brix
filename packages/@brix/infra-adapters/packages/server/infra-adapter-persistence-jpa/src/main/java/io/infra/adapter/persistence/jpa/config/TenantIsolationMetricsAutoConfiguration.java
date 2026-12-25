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
package io.infra.adapter.persistence.jpa.config;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.context.annotation.Bean;

import io.infra.adapter.persistence.jpa.ConnectionAcquisition;

/**
 * Counts the adapter's tenant isolation in the Host's meter registry (multi-tenant isolation
 * design §4.6), and shows how many threads wait for a connection there. Active when Micrometer is on the class path;
 * Spring Boot binds the binders to the registry the Host configures.
 */
@AutoConfiguration(after = JpaPersistenceAutoConfiguration.class)
@ConditionalOnClass(MeterBinder.class)
public class TenantIsolationMetricsAutoConfiguration {

    @Bean
    public TenantIsolationMeterBinder tenantIsolationMeterBinder() {
        return new TenantIsolationMeterBinder();
    }

    /**
     * Shows the threads that wait for a connection before the pool is asked, which the pool's own
     * {@code hikaricp.connections.pending} does not count, and the calls that got none.
     *
     * @param acquisition how Hibernate takes connections
     * @return the gauge {@value ConnectionAcquisition#WAITING} and the counter {@value ConnectionAcquisition#REFUSED}
     */
    @Bean
    @ConditionalOnBean(ConnectionAcquisition.class)
    public MeterBinder connectionWaitsMeterBinder(ConnectionAcquisition acquisition) {
        return registry -> {
            Gauge.builder(ConnectionAcquisition.WAITING, acquisition, ConnectionAcquisition::waiting)
                .description("Threads that wait until their endpoint or plugin may have one more connection, or until one "
                    + "becomes free that is not kept for work already begun")
                .register(registry);
            acquisition.countRefusals(entry -> Counter.builder(ConnectionAcquisition.REFUSED)
                .description("Calls that got no connection because their endpoint or plugin had as many as it may, or "
                    + "because too many requests waited for one")
                .tag("module", entry.module())
                .tag("kind", entry.kind())
                .tag("entry", entry.id())
                .register(registry)
                .increment());
        };
    }
}
