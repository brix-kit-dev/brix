/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.Set;

import org.apache.kafka.clients.CommonClientConfigs;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.common.errors.SecurityDisabledException;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.EmbeddedKafkaKraftBroker;

/**
 * Standard-link plan item 8 of 22, on a broker: who may write to the platform's topics is for the brokers to decide, so a
 * production host prepares nothing on brokers that let everybody do everything.
 */
class KafkaAccessControlTest {

    @Test
    void aProductionHostPreparesNothingOnBrokersWithoutAnAuthorizer() throws Exception {
        EmbeddedKafkaBroker kafka = new EmbeddedKafkaKraftBroker(1, 3);
        kafka.afterPropertiesSet();
        Map<String, Object> client = Map.of(CommonClientConfigs.BOOTSTRAP_SERVERS_CONFIG, kafka.getBrokersAsString());
        KafkaEventSettings settings = new KafkaEventSettings(12, (short) 1, (short) 1, Duration.ofDays(1), 10,
            Duration.ofMillis(100), Duration.ofMillis(200), Duration.ofSeconds(10), Duration.ofSeconds(10));
        try (Admin admin = Admin.create(client);
                KafkaEventBroker broker = new KafkaEventBroker(Admin.create(client), new KafkaEventTopics(""), settings, true,
                    Clock.systemUTC())) {
            assertThatThrownBy(() -> broker.ensureCommandTopics(Set.of("orders.cancel-order")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("have no authorizer")
                .hasCauseInstanceOf(SecurityDisabledException.class);

            assertThat(admin.listTopics().names().get()).isEmpty();
        } finally {
            kafka.destroy();
        }
    }
}
