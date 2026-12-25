/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.database.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import io.infra.adapter.database.ProbingSocketFactory;
import io.infra.adapter.database.SilentDatabaseDetection;

/** What a pool's connections are given to notice a silent database; {@link SilentDatabaseTest} has what comes of it. */
@ExtendWith(OutputCaptureExtension.class)
class SilentDatabaseDetectionTest {

    @Test
    void everyConnectionGetsItsLimits() {
        HikariConfig pool = pool("jdbc:postgresql://db/brix");

        SilentDatabaseDetection.apply(pool);
        SilentDatabaseDetection.apply(pool);

        assertThat(pool.getDataSourceProperties()).containsOnly(entry("socketTimeout", "60"),
            entry("cancelSignalTimeout", "2"), entry("tcpKeepAlive", "true"),
            entry("socketFactory", ProbingSocketFactory.class.getName()));
        assertThat(pool.getValidationTimeout()).isEqualTo(1000);
    }

    @Test
    void theHostsOwnLimitsStay() {
        HikariConfig pool = pool("jdbc:postgresql://db/brix");
        pool.addDataSourceProperty("socketTimeout", "90");
        pool.addDataSourceProperty("cancelSignalTimeout", "1");
        pool.addDataSourceProperty("tcpKeepAlive", "false");
        pool.addDataSourceProperty("socketFactory", "com.example.Tunnel");
        pool.setValidationTimeout(8000);

        SilentDatabaseDetection.apply(pool);

        assertThat(pool.getDataSourceProperties()).containsOnly(entry("socketTimeout", "90"),
            entry("cancelSignalTimeout", "1"), entry("tcpKeepAlive", "false"),
            entry("socketFactory", "com.example.Tunnel"));
        assertThat(pool.getValidationTimeout()).isEqualTo(8000);
    }

    @Test
    void anotherDatabaseKeepsItsSettings() {
        HikariConfig pool = pool("jdbc:h2:mem:silent");

        SilentDatabaseDetection.apply(pool);

        assertThat(pool.getDataSourceProperties()).isEmpty();
        assertThat(pool.getValidationTimeout()).isEqualTo(5000);
    }

    @Test
    void aPoolThatStartedBeforeIsLeftAsItIsAndReported(CapturedOutput output) {
        // It opens its first connection when somebody asks, so no database is needed to start it.
        HikariConfig settings = pool("jdbc:postgresql://127.0.0.1:1/none");
        settings.setPoolName("started-before");
        settings.setMinimumIdle(0);
        settings.setInitializationFailTimeout(-1);
        try (HikariDataSource started = new HikariDataSource(settings)) {
            SilentDatabaseDetection.apply(started);

            assertThat(started.getDataSourceProperties()).isEmpty();
            assertThat(output).contains("event=connection_pool.silent_database_not_detected pool=started-before");
        }
    }

    private static HikariConfig pool(String url) {
        HikariConfig pool = new HikariConfig();
        pool.setJdbcUrl(url);
        return pool;
    }
}
