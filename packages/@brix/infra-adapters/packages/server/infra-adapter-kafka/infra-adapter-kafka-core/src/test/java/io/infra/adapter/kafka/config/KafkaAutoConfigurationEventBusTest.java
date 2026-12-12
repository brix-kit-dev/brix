/*
 * Copyright 2026 Brix Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.kafka.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import io.runtime.orchestrator.autoconfigure.HostEventBusGuardAutoConfiguration;
import io.runtime.orchestrator.outbox.OutboxTransport;
import io.runtime.sdk.capability.EventBusCapability;

/**
 * The Kafka adapter assembles no event bus: a plugin publishes only through its own Owner bus, whose events the adapter
 * carries as the relay's transport (standard-link plan D249); the host's direct bus and its helper were removed (queue
 * item 40, 40d-3). So a host built on the adapter passes the Host's guard, which refuses an event bus plain injection
 * can take (D259).
 */
class KafkaAutoConfigurationEventBusTest {

    private final ApplicationContextRunner host = new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(KafkaAutoConfiguration.class, HostEventBusGuardAutoConfiguration.class))
        .withPropertyValues("brix.infra.kafka.bootstrap-servers=localhost:9");

    @Test
    void theKafkaAdapterAssemblesNoEventBusAndItsHostStarts() {
        host.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(EventBusCapability.class);
            assertThat(context).hasSingleBean(OutboxTransport.class);
        });
    }

    @Test
    void theDirectBusIsGone() {
        assertThatThrownBy(() -> Class.forName("io.infra.adapter.kafka.KafkaEventBusCapability"))
            .isInstanceOf(ClassNotFoundException.class);
        assertThatThrownBy(() -> Class.forName("io.infra.adapter.kafka.IntegrationEventMetadataSupport"))
            .isInstanceOf(ClassNotFoundException.class);
    }
}
