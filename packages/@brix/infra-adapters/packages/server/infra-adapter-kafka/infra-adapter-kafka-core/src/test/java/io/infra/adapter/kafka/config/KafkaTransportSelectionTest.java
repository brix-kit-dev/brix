/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.kafka.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import io.infra.adapter.kafka.CanonicalKafkaOutboxTransport;
import io.infra.adapter.kafka.KafkaEventSubscriptionTransport;
import io.runtime.orchestrator.event.EventSubscriptionTransport;
import io.runtime.orchestrator.outbox.OutboxTransport;

/**
 * Kafka is the transport of every host and the default of {@code brix.outbox.relay.transport} (standard-link plan
 * D250): the adapter provides the relay's transport and the subscriptions' consumers unless the property names
 * another transport, as an automated test does for the in-process test double.
 */
class KafkaTransportSelectionTest {

    private final ApplicationContextRunner host = new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(KafkaAutoConfiguration.class))
        .withPropertyValues("brix.infra.kafka.bootstrap-servers=localhost:9");

    @Test
    void aHostThatSetsNoTransportGetsKafkas() {
        host.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(OutboxTransport.class)).isInstanceOf(CanonicalKafkaOutboxTransport.class);
            assertThat(context.getBean(EventSubscriptionTransport.class)).isInstanceOf(KafkaEventSubscriptionTransport.class);
        });
    }

    @Test
    void aHostThatSaysKafkaGetsKafkas() {
        host.withPropertyValues("brix.outbox.relay.transport=kafka").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(OutboxTransport.class);
            assertThat(context).hasSingleBean(EventSubscriptionTransport.class);
        });
    }

    @Test
    void anotherTransportGetsNeither() {
        host.withPropertyValues("brix.outbox.relay.transport=in-process").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(OutboxTransport.class);
            assertThat(context).doesNotHaveBean(EventSubscriptionTransport.class);
        });
    }
}
