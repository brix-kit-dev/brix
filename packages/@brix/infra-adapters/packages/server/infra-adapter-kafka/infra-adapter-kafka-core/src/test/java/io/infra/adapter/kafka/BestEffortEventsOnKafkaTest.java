/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.kafka;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.EmbeddedKafkaKraftBroker;

import io.infra.adapter.kafka.config.KafkaAutoConfiguration;
import io.runtime.orchestrator.event.MicrometerBestEffortEventMetrics;
import io.runtime.orchestrator.event.QueuedBestEffortSender;
import io.runtime.orchestrator.outbox.CanonicalOutboxMessage;
import io.runtime.orchestrator.outbox.OutboxTransport;

/**
 * The host's queue of BEST_EFFORT events on Kafka (waits and connections design §3.3, D388): a run of them far longer
 * than the queue goes out whole and in order, because each leaves before the last one's answer is there. A queue that
 * waited for each answer would send a hundred or two a second and drop most of these. A machine that stands still for a
 * second would drop some too, so the run has three tries.
 */
class BestEffortEventsOnKafkaTest {

    private static final String PREFIX = "best-effort-";
    private static final String TOPIC = PREFIX + "brix.event.Heartbeat";
    private static final int EVENTS = 3 * QueuedBestEffortSender.MAX_EVENTS;
    private static final int KEYS = 7;

    private static EmbeddedKafkaBroker kafka;

    @BeforeAll
    static void startKafka() {
        kafka = new EmbeddedKafkaKraftBroker(1, 3).brokerProperties(Map.of("auto.create.topics.enable", "false"));
        kafka.afterPropertiesSet();
    }

    @AfterAll
    static void stopKafka() {
        kafka.destroy();
    }

    @Test
    void aThousandASecondGoOutWholeAndInOrder() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        AtomicInteger published = new AtomicInteger();
        new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(KafkaAutoConfiguration.class))
            .withPropertyValues("brix.infra.kafka.bootstrap-servers=" + kafka.getBrokersAsString(),
                "brix.infra.kafka.topic-prefix=" + PREFIX)
            .run(context -> {
                OutboxTransport transport = context.getBean(OutboxTransport.class);
                // The first one waits for its topic; a host's plugins publish long after that.
                transport.publish(event(0));
                QueuedBestEffortSender sender = new QueuedBestEffortSender(() -> transport,
                    new MicrometerBestEffortEventMetrics(() -> registry));
                sender.start();

                int droppedInThisTry = EVENTS;
                for (int tries = 0; tries < 3 && droppedInThisTry > 0; tries++) {
                    int before = dropped(registry);
                    for (int i = 0; i < EVENTS; i++) {
                        sender.send(event(published.incrementAndGet()));
                        LockSupport.parkNanos(Duration.ofMillis(1).toNanos());
                    }
                    droppedInThisTry = dropped(registry) - before;
                }
                sender.stop();

                assertThat(droppedInThisTry).as("dropped").isZero();
            });

        int wanted = published.get() + 1 - dropped(registry);
        List<ConsumerRecord<String, String>> sent = read(wanted);
        assertThat(sent).hasSize(wanted);
        for (int key = 0; key < KEYS; key++) {
            String heartbeat = "heartbeat-" + key;
            assertThat(sent.stream().filter(record -> heartbeat.equals(record.key())).map(record -> number(record.value())))
                .as(heartbeat).isSorted().doesNotHaveDuplicates();
        }
    }

    private static int dropped(SimpleMeterRegistry registry) {
        return (int) registry.find(MicrometerBestEffortEventMetrics.DROPPED).counters().stream()
            .mapToDouble(Counter::count).sum();
    }

    private static CanonicalOutboxMessage event(int number) {
        String id = "event-" + number;
        return new CanonicalOutboxMessage(id, id, "EVENT", "Heartbeat", "1.0.0", "BEST_EFFORT", "test-owner", "PLATFORM",
            null, "heartbeat-" + number % KEYS, OffsetDateTime.parse("2026-12-25T03:00:00Z"), id, null, null, null,
            "{\"number\":" + number + "}", 0);
    }

    private static int number(String envelope) {
        String after = envelope.substring(envelope.indexOf("\"number\":") + "\"number\":".length());
        return Integer.parseInt(after.substring(0, after.indexOf('}')));
    }

    /** Reads the topic from its start until it has given this many records, or nothing more for twenty seconds. */
    private static List<ConsumerRecord<String, String>> read(int wanted) {
        List<ConsumerRecord<String, String>> records = new ArrayList<>();
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBrokersAsString(),
                ConsumerConfig.GROUP_ID_CONFIG, "best-effort-reader",
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest"),
                new StringDeserializer(), new StringDeserializer())) {
            consumer.subscribe(List.of(TOPIC));
            long quietSince = System.nanoTime();
            while (records.size() < wanted && System.nanoTime() - quietSince < Duration.ofSeconds(20).toNanos()) {
                int before = records.size();
                consumer.poll(Duration.ofMillis(500)).forEach(records::add);
                if (records.size() > before) {
                    quietSince = System.nanoTime();
                }
            }
        }
        return records;
    }
}
