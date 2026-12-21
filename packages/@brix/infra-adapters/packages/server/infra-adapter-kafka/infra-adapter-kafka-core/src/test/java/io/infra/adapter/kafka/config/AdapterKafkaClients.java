/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.kafka.config;

import java.util.Map;

import org.springframework.context.ApplicationContext;

import io.infra.adapter.kafka.KafkaClientSettings;

/**
 * What the adapter's tests in other packages read of its Kafka clients, which are internal to this package
 * (convergence list point 45p-1).
 */
public final class AdapterKafkaClients {

    private AdapterKafkaClients() {
    }

    /** The brokers, TLS and client identity the host's Kafka clients start from. */
    public static KafkaClientSettings settingsOf(ApplicationContext host) {
        return host.getBean(KafkaClients.class).settings();
    }

    /** The settings of the producer the adapter makes. */
    public static Map<String, Object> producerConfigs(KafkaEventBusProperties properties, KafkaClientSettings client) {
        return KafkaAutoConfiguration.producerConfigs(properties, client);
    }
}
