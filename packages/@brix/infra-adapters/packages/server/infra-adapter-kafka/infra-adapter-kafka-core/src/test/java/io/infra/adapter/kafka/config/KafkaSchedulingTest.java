/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.kafka.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.config.TaskManagementConfigUtils;

/**
 * The Kafka adapter switches on no Spring scheduling: a bean's {@code @Scheduled} method, a plugin's too, does not run
 * because the adapter is there (root BRX-RS-MANIFEST-029, MANIFEST-030; convergence list point 45p-2). A plugin's
 * periodic work is a task the runtime runs.
 */
class KafkaSchedulingTest {

    @Test
    void theAdapterSwitchesOnNoSpringScheduling() {
        new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(KafkaAutoConfiguration.class))
            .withPropertyValues("brix.infra.kafka.bootstrap-servers=localhost:9")
            .withBean(Ticking.class)
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context.containsBean(TaskManagementConfigUtils.SCHEDULED_ANNOTATION_PROCESSOR_BEAN_NAME))
                    .as("Spring's processor of @Scheduled methods").isFalse();
                assertThat(context.getBean(Ticking.class).ticks.await(300, TimeUnit.MILLISECONDS))
                    .as("a @Scheduled method ran").isFalse();
            });
    }

    /** A bean with a method Spring would run every millisecond if scheduling were on. */
    static class Ticking {

        final CountDownLatch ticks = new CountDownLatch(1);

        @Scheduled(fixedDelay = 1)
        void tick() {
            ticks.countDown();
        }
    }
}
