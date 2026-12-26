/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.samples.e2e;

import static io.brix.samples.e2e.SampleInfrastructure.JSON;
import static io.brix.samples.e2e.SampleInfrastructure.WAIT;
import static io.brix.samples.e2e.SampleInfrastructure.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.net.http.HttpResponse;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import javax.sql.DataSource;

import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import io.runtime.orchestrator.bootstrap.RuntimeShellBootstrap;
import io.runtime.orchestrator.event.ConsumedSubscription;
import io.runtime.orchestrator.event.EventsEndpoint;
import io.runtime.orchestrator.event.MicrometerEventSubscriptionMetrics;
import tools.jackson.databind.node.ObjectNode;

/**
 * Events of different keys do not wait for each other, also in one partition, end to end on PostgreSQL and Kafka (review
 * of 2026-12-25, finding 19; waits and connections design §3.2, D394, D395). An event that keeps failing holds up only
 * what comes after it with the same key, until it is parked. When one event after another fails, their subscription
 * pauses, and none is parked. And two handlers that change one row side by side keep both changes.
 *
 * <p>Every topic has one partition here, and an event that fails is tried once more, ten seconds later.</p>
 */
@SpringBootTest(classes = {SampleHost.class, SampleKeysApartEndToEndTest.Setup.class},
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
    "spring.jpa.open-in-view=false",
    "brix.capability.required[0]=io.runtime.sdk.capability.IdGeneratorCapability",
    "brix.runtime-shell.required-plugins[0]=sample-orders",
    "brix.runtime-shell.required-plugins[1]=sample-shipping",
    "brix.runtime-shell.required-operational-modules[0]=sample-operations",
    "brix.outbox.relay.enabled=true",
    "brix.outbox.relay.persistence.enabled=true",
    "brix.outbox.relay.owner=sample-e2e",
    "brix.outbox.relay.transport=kafka",
    "brix.outbox.relay.poll-delay=100ms",
    "brix.outbox.relay.max-attempts=2",
    "brix.outbox.relay.retry-backoff-base=10s",
    "brix.outbox.relay.retry-jitter-max=50ms",
    "brix.infra.kafka.events.partitions=1",
    "brix.infra.kafka.outbox.publish-timeout-ms=3000",
    "brix.query.max-deadline=5s",
    "brix.tasks.min-interval=1s"
})
@EnabledIfEnvironmentVariable(named = "BRIX_P0_POSTGRES_URL", matches = ".+",
    disabledReason = "needs a throwaway PostgreSQL in BRIX_P0_POSTGRES_URL, _USER and _PASSWORD")
class SampleKeysApartEndToEndTest {

    private static final String SHIPMENTS = new ConsumedSubscription("sample-shipping",
        "sample-shipping.prepare-shipment.v1", "SampleOrderPlaced", ConsumedSubscription.EVENT).name();
    private static final SampleInfrastructure INFRASTRUCTURE = new SampleInfrastructure();
    private static final AtomicBoolean STARTED = new AtomicBoolean();

    /** The trace of the event whose handler always fails, and how often it was tried. */
    private static final String FAILS = "bad00000000000000000000000000001";
    private static final AtomicInteger TRIES = new AtomicInteger();

    /** The trace of the events whose handler fails while it is broken, and how often it was tried with them. */
    private static final String FAILS_WHILE_BROKEN = "bad00000000000000000000000000002";
    private static final AtomicBoolean BROKEN = new AtomicBoolean();
    private static final AtomicInteger TRIES_WHILE_BROKEN = new AtomicInteger();

    /** The next change of an order waits before it is written, until the test lets it go on. */
    private static final AtomicBoolean HOLD = new AtomicBoolean();
    private static final CountDownLatch HELD = new CountDownLatch(1);
    private static final CountDownLatch GO_ON = new CountDownLatch(1);

    @LocalServerPort
    private int port;

    @Autowired
    private RuntimeShellBootstrap runtime;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private EventsEndpoint events;

    @Autowired
    private MeterRegistry meters;

    private JdbcTemplate jdbc;

    @TestConfiguration
    static class Setup {

        @Bean
        static BeanPostProcessor onTheWayToTheDatabase() {
            return new BeforeEachStatement(sql -> {
                if (sql.startsWith("insert into sample_shipping_shipment") && FAILS.equals(MDC.get("traceId"))) {
                    TRIES.incrementAndGet();
                    throw new IllegalStateException("this one always fails");
                }
                if (sql.startsWith("insert into sample_shipping_shipment") && BROKEN.get()
                        && FAILS_WHILE_BROKEN.equals(MDC.get("traceId"))) {
                    TRIES_WHILE_BROKEN.incrementAndGet();
                    throw new IllegalStateException("every event fails now");
                }
                if (sql.startsWith("update sample_orders_order") && HOLD.compareAndSet(true, false)) {
                    HELD.countDown();
                    awaitTheOther();
                }
            });
        }
    }

    @BeforeAll
    static void startInfrastructure() throws SQLException {
        INFRASTRUCTURE.start();
    }

    @AfterAll
    static void stopInfrastructure() throws SQLException {
        INFRASTRUCTURE.stop();
    }

    @DynamicPropertySource
    static void connections(DynamicPropertyRegistry registry) {
        INFRASTRUCTURE.register(registry);
    }

    @BeforeEach
    void ready() throws Exception {
        // The cases share the host, which starts once.
        if (STARTED.compareAndSet(false, true)) {
            runtime.start().readyFuture().toCompletableFuture().get(WAIT.toSeconds(), TimeUnit.SECONDS);
        }
        jdbc = new JdbcTemplate(dataSource);
    }

    @Test
    void anEventThatKeepsFailingHoldsUpOnlyTheEventsOfItsKey() throws Exception {
        String topic = INFRASTRUCTURE.topic("brix.event.SampleOrderPlaced");
        shippedOrder();
        ObjectNode event = (ObjectNode) JSON.readTree(INFRASTRUCTURE.read(topic).get(0));
        List<String> others = IntStream.range(0, 20).mapToObj(order -> "other-" + order).toList();

        send(topic, event, "one", "one-1", FAILS);
        await("the event that fails was tried", () -> TRIES.get() == 1);
        send(topic, event, "one", "one-2", "0af7651916cd43dd8448eb211c80319c");
        sendEach(topic, event, others, "0af7651916cd43dd8448eb211c80319c");

        await("the events of the other keys were handled", () -> shipped().containsAll(others));
        assertEquals(1, TRIES.get(), "none of them waited until the one that fails was tried again");
        assertFalse(shipped().contains("one-2"), "the next event of its key waits for it");
        await("the event that fails was parked", () -> parked() == 1);
        await("the next event of its key was handled", () -> shipped().contains("one-2"));
        assertEquals(2, TRIES.get());
        assertFalse(shipped().contains("one-1"));
    }

    @Test
    void aHandlerThatFailsForEveryEventPausesItsSubscriptionWhichGoesOnByItself() throws Exception {
        String topic = INFRASTRUCTURE.topic("brix.event.SampleOrderPlaced");
        shippedOrder();
        ObjectNode event = (ObjectNode) JSON.readTree(INFRASTRUCTURE.read(topic).get(0));
        List<String> first = IntStream.range(0, 10).mapToObj(order -> "broken-" + order).toList();
        List<String> later = IntStream.range(10, 20).mapToObj(order -> "broken-" + order).toList();
        int parkedBefore = parked();

        BROKEN.set(true);
        sendEach(topic, event, first, FAILS_WHILE_BROKEN);
        await("the subscription pauses", () -> gauge(MicrometerEventSubscriptionMetrics.PAUSED) == 1);
        sendEach(topic, event, later, FAILS_WHILE_BROKEN);
        await("the host has read the others", () -> gauge(MicrometerEventSubscriptionMetrics.WINDOW) == 20);
        assertEquals(10, TRIES_WHILE_BROKEN.get(), "nothing starts during the pause");

        BROKEN.set(false);
        await("all were handled", () -> shipped().containsAll(first) && shipped().containsAll(later));
        assertEquals(10, TRIES_WHILE_BROKEN.get());
        assertEquals(parkedBefore, parked());
        await("the subscription goes on", () -> gauge(MicrometerEventSubscriptionMetrics.PAUSED) == 0);
    }

    @Test
    void aCancellationAndAChangeOfQuantityThatMeetAreBothKept() throws Exception {
        String orderId = shippedOrder();

        // sample-orders' command handler has read the order and is about to write it.
        HOLD.set(true);
        HttpResponse<String> refused = SampleInfrastructure.post(port, "/api/sample-shipping/shipments/" + orderId
            + "/refuse", Map.of(), UUID.randomUUID().toString());
        assertEquals(2, refused.statusCode() / 100, refused.body());
        assertEquals(true, HELD.await(WAIT.toSeconds(), TimeUnit.SECONDS));
        HttpResponse<String> adjusted = SampleInfrastructure.postAsOperator(port, "/api/platform/sample-orders/"
            + SampleHost.TENANT + "/orders/" + orderId + "/quantity-adjustments", Map.of("delta", 2),
            UUID.randomUUID().toString());
        assertEquals(201, adjusted.statusCode(), adjusted.body());
        GO_ON.countDown();

        await("the order was cancelled", () -> "CANCELLED".equals(jdbc.queryForObject(
            "SELECT status FROM sample_orders_order WHERE id = ?", String.class, Long.valueOf(orderId))));
        assertEquals(Map.of("quantity", 5, "version", 3L), jdbc.queryForMap(
            "SELECT quantity, version FROM sample_orders_order WHERE id = ?", Long.valueOf(orderId)));
    }

    /** Places an order of three items, and waits until its shipment is prepared. */
    private String shippedOrder() throws Exception {
        HttpResponse<String> placed = SampleInfrastructure.place(port, Map.of("sku", "sku-1", "quantity", 3));
        assertEquals(201, placed.statusCode(), placed.body());
        String orderId = JSON.readTree(placed.body()).get("orderId").asString();
        await("the order was shipped", () -> shipped().contains(orderId));
        return orderId;
    }

    /** Sends an event as sample-orders' outbox does, about an order of its own. */
    private static void send(String topic, ObjectNode like, String key, String orderId, String trace) throws Exception {
        INFRASTRUCTURE.send(topic, key, event(like, key, orderId, trace));
    }

    /** The same for several orders, each with a key of its own. They are there well before the next try, ten seconds on. */
    private static void sendEach(String topic, ObjectNode like, List<String> orderIds, String trace) throws Exception {
        Map<String, String> events = new LinkedHashMap<>();
        for (String orderId : orderIds) {
            events.put(orderId, event(like, orderId, orderId, trace));
        }
        INFRASTRUCTURE.send(topic, events);
    }

    private static String event(ObjectNode like, String key, String orderId, String trace) {
        ObjectNode event = like.deepCopy();
        event.put("messageId", "event-" + orderId);
        event.put("eventId", "event-" + orderId);
        event.put("partitionKey", key);
        event.put("traceparent", "00-" + trace + "-b7ad6b7169203331-01");
        ((ObjectNode) event.get("payload")).put("orderId", orderId);
        return JSON.writeValueAsString(event);
    }

    private List<String> shipped() {
        return jdbc.queryForList("SELECT order_id FROM sample_shipping_shipment", String.class);
    }

    private double gauge(String name) {
        return meters.get(name).tag("subscription", SHIPMENTS).gauge().value();
    }

    private int parked() {
        EventsEndpoint.ParkedEvents parked = events.parked().getBody();
        return parked == null ? 0 : parked.subscriptions().getOrDefault(SHIPMENTS, List.of()).size();
    }

    private static void awaitTheOther() {
        try {
            GO_ON.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(interrupted);
        }
    }
}
