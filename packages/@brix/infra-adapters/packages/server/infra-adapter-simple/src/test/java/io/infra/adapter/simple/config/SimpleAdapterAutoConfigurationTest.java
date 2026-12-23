/*
 * Copyright 2026 Brix Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.simple.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Arrays;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import io.runtime.sdk.capability.EventBusCapability;
import io.runtime.sdk.capability.LockCapability;
import io.runtime.sdk.capability.StateStoreCapability;

/**
 * The simple adapter assembles no event bus: a plugin publishes only through its Owner bus, over Kafka on every host
 * (standard-link plan D249, D250); the in-memory event bus was removed with the webhook adapter (queue item 40, 40c).
 * Its other in-memory capabilities stay.
 */
class SimpleAdapterAutoConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(SimpleAdapterAutoConfiguration.class))
        .withPropertyValues("brix.infra.simple.enabled=true");

    @Test
    void theSimpleAdapterAssemblesNoEventBus() {
        contextRunner.withPropertyValues("spring.profiles.active=embedded").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(EventBusCapability.class);
            assertThat(context).hasSingleBean(StateStoreCapability.class);
            assertThat(context).hasSingleBean(LockCapability.class);
        });
    }

    /** Convergence list points 45v-2 and 45v-3: no HTTP client that takes any URL, and no scheduler. */
    @Test
    void itMakesTheseCapabilitiesAndNoOther() {
        contextRunner.run(context -> assertThat(Arrays.stream(context.getBeanDefinitionNames())
                .filter(name -> name.endsWith("Capability")))
            .containsExactlyInAnyOrder("stateStoreCapability", "lockCapability"));
    }

    @Test
    void theInMemoryEventBusIsGone() {
        assertThatThrownBy(() -> Class.forName("io.infra.adapter.simple.InMemoryEventBusCapability"))
            .isInstanceOf(ClassNotFoundException.class);
    }
}
