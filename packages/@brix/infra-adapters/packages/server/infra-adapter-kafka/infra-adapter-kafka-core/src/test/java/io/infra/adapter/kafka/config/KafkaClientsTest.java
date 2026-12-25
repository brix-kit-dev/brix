/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.kafka.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.management.ManagementFactory;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import javax.management.MBeanServer;
import javax.management.ObjectName;

import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.producer.Producer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaAdminOperations;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.EmbeddedKafkaKraftBroker;

import io.infra.adapter.kafka.KafkaClientSettings;
import io.infra.adapter.kafka.KafkaEventBroker;
import io.infra.adapter.kafka.KafkaEventTopics;
import io.infra.adapter.kafka.health.KafkaHealthIndicator;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.runtime.orchestrator.event.EventSubscriptionTransport;
import io.runtime.orchestrator.outbox.CanonicalOutboxMessage;
import io.runtime.orchestrator.outbox.OutboxTransport;
import io.runtime.orchestrator.outbox.OutboxTransportException;

/**
 * The adapter keeps its Kafka clients to itself: the host's container hands out none of them (the event bus's row of
 * root §4.7, BRX-RS-MANIFEST-029; convergence list point 45p-1). What an operator sees of them is what it was when
 * they were beans, so the second test passes on the code before that point too.
 */
class KafkaClientsTest {

    private static EmbeddedKafkaBroker kafka;

    private final ApplicationContextRunner host = new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(KafkaAutoConfiguration.class))
        .withPropertyValues("brix.infra.kafka.bootstrap-servers=localhost:9");

    @BeforeAll
    static void startKafka() {
        kafka = new EmbeddedKafkaKraftBroker(1, 1).brokerProperties(Map.of("auto.create.topics.enable", "false"));
        kafka.afterPropertiesSet();
    }

    @AfterAll
    static void stopKafka() {
        kafka.destroy();
    }

    @Test
    void theHostsContainerHoldsNoKafkaClient() {
        host.run(context -> {
            assertThat(context).hasNotFailed();
            for (Class<?> client : List.of(ProducerFactory.class, KafkaOperations.class, KafkaAdminOperations.class,
                    ConsumerFactory.class, Producer.class, Consumer.class, Admin.class, KafkaClientSettings.class,
                    KafkaEventTopics.class, KafkaEventBroker.class)) {
                assertThat(context.getBeanNamesForType(client)).as(client.getName()).isEmpty();
            }
            assertThat(context).hasSingleBean(OutboxTransport.class);
            assertThat(context).hasSingleBean(EventSubscriptionTransport.class);
            assertThat(context).hasSingleBean(KafkaHealthIndicator.class);
        });
    }

    @Test
    void theSendTimerAndTheClientIdAreAsBeforeAndTheClientsCloseWithTheHost() throws Exception {
        MBeanServer jmx = ManagementFactory.getPlatformMBeanServer();
        ObjectName producer = new ObjectName("kafka.producer:type=app-info,id=timed-host-producer-1");
        ObjectName admins = new ObjectName("kafka.admin.client:type=app-info,id=*");
        MeterRegistry registry = new SimpleMeterRegistry();
        Set<ObjectName> otherAdmins = jmx.queryNames(admins, null);
        host.withBean(MeterRegistry.class, () -> registry)
            .withPropertyValues("spring.application.name=timed-host",
                "brix.infra.kafka.bootstrap-servers=" + kafka.getBrokersAsString(),
                "brix.infra.kafka.topic-prefix=timed-")
            .run(context -> {
                assertThat(context).hasNotFailed();
                context.getBean(OutboxTransport.class).publish(event("event-timed-1", "{\"memberId\":1}"));

                Timer sends = registry.find("spring.kafka.template").tag("name", "kafkaTemplate")
                    .tag("result", "success").timer();
                assertThat(sends).as("the template's timer of successful sends").isNotNull();
                assertThat(sends.count()).isEqualTo(1);
                assertThat(jmx.isRegistered(producer)).as("a producer named after the application").isTrue();
                assertThat(jmx.queryNames(admins, null)).as("the broker view's admin client")
                    .hasSizeGreaterThan(otherAdmins.size());
            });

        assertThat(registry.find("spring.kafka.template").timers()).isEmpty();
        assertThat(jmx.isRegistered(producer)).as("the producer after the host closed").isFalse();
        assertThat(jmx.queryNames(admins, null)).as("admin clients after the host closed").isEqualTo(otherAdmins);
    }

    @Test
    void aHostWhoseKafkaIsGoneDoesNotWaitForItWhenItStops() {
        // It waited half a minute for a record that nobody waits for any more (waits and connections design D387, D388).
        EmbeddedKafkaBroker gone = new EmbeddedKafkaKraftBroker(1, 1);
        gone.afterPropertiesSet();
        AtomicLong stops = new AtomicLong();
        host.withPropertyValues("brix.infra.kafka.bootstrap-servers=" + gone.getBrokersAsString(),
                "brix.infra.kafka.topic-prefix=gone-", "brix.infra.kafka.producer.linger-ms=50000",
                "brix.infra.kafka.outbox.publish-timeout-ms=90000")
            .run(context -> {
                // The producer keeps the record for a moment, and Kafka goes before it is sent.
                context.getBean(OutboxTransport.class).publishAsync(event("event-gone-1", "{\"memberId\":1}"));
                gone.destroy();
                stops.set(System.nanoTime());
            });

        assertThat(Duration.ofNanos(System.nanoTime() - stops.get())).isLessThan(Duration.ofSeconds(20));
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void aRecordKafkaRefusesIsLoggedOnceByWhoeverSendsIt(CapturedOutput output) {
        // Waits and connections design D388: a thousand BEST_EFFORT events can fail at once.
        String tooLarge = "\"" + "y".repeat(2_000_000) + "\"";
        host.withPropertyValues("brix.infra.kafka.bootstrap-servers=" + kafka.getBrokersAsString(),
                "brix.infra.kafka.topic-prefix=refused-")
            .run(context -> {
                OutboxTransport transport = context.getBean(OutboxTransport.class);

                assertThatThrownBy(() -> transport.publish(event("event-refused-1", tooLarge)))
                    .isInstanceOf(OutboxTransportException.class);
                assertThatThrownBy(() -> transport.publishAsync(event("event-refused-2", tooLarge)))
                    .isInstanceOf(OutboxTransportException.class);
            });

        assertThat(output).contains("event=kafka.send_failed type=MemberAccepted message_id=event-refused-1"
            + " code=KAFKA_RECORD_REJECTED");
        assertThat(output).as("the queue logs its own").doesNotContain("event-refused-2");
        assertThat(output).as("Spring Kafka's line for every record").doesNotContain("Exception thrown when sending");
    }

    private static CanonicalOutboxMessage event(String eventId, String payload) {
        return new CanonicalOutboxMessage(eventId, eventId, "EVENT", "MemberAccepted", "1.0.0", "CRITICAL",
            "timed-publisher", "TENANT", 910001L, "member-1", OffsetDateTime.parse("2026-12-22T03:00:00Z"),
            "correlation-" + eventId, null, null, null, payload, 1);
    }
}
