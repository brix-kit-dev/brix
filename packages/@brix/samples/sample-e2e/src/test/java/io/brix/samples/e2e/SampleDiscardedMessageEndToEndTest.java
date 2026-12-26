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
import static io.brix.samples.e2e.SampleInfrastructure.count;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.sql.DataSource;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import io.runtime.orchestrator.bootstrap.RuntimeShellBootstrap;
import io.runtime.orchestrator.event.ConsumedSubscription;
import io.runtime.orchestrator.event.EventsEndpoint;
import io.runtime.orchestrator.event.MicrometerEventSubscriptionMetrics;
import io.runtime.orchestrator.event.ParkedEvent;
import io.runtime.orchestrator.outbox.MessageOperationAudit;

/**
 * What an operator discards stays discarded, end to end on PostgreSQL and Kafka (Kafka design D33; standard-link plan
 * point 45h-2, D301). A handler cannot take a message, so its subscription parks it, and an operator discards it. The
 * discard is in the subscriber's inbox, and a command's outcome with it, so the handler does not get the message when
 * its publisher's outbox sends it again, even though it could take it by then.
 */
@SpringBootTest(classes = {SampleHost.class, SampleDiscardedMessageEndToEndTest.Audit.class},
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
    "spring.jpa.open-in-view=false",
    "brix.capability.required[0]=io.runtime.sdk.capability.IdGeneratorCapability",
    "brix.runtime-shell.required-plugins[0]=sample-orders",
    "brix.runtime-shell.required-plugins[1]=sample-shipping",
    "brix.outbox.relay.enabled=true",
    "brix.outbox.relay.persistence.enabled=true",
    "brix.outbox.relay.owner=sample-e2e",
    "brix.outbox.relay.transport=kafka",
    "brix.outbox.relay.poll-delay=100ms",
    "brix.outbox.relay.max-attempts=2",
    "brix.outbox.relay.retry-backoff-base=200ms",
    "brix.outbox.relay.retry-jitter-max=50ms",
    "brix.query.max-deadline=5s",
    "brix.tasks.min-interval=1s",
    "management.server.port=0",
    "management.endpoints.web.exposure.include=events,outbox",
    "management.endpoint.events.access=unrestricted",
    "management.endpoint.outbox.access=unrestricted",
    // printf %s the-key-of-alice | sha256sum
    "brix.runtime-shell.operators=ops-alice:c56afa272807529f1103b55a4419e3c9770a6782759bfedfaeffe2eecbfbfae5"
})
@EnabledIfEnvironmentVariable(named = "BRIX_P0_POSTGRES_URL", matches = ".+",
    disabledReason = "needs a throwaway PostgreSQL in BRIX_P0_POSTGRES_URL, _USER and _PASSWORD")
class SampleDiscardedMessageEndToEndTest {

    private static final String ORDER_PLACED = "SampleOrderPlaced";
    private static final String CANCEL_ORDER = "sample-orders.cancel-order";
    private static final String PREPARE_SHIPMENT = "sample-shipping.prepare-shipment.v1";
    private static final String SHIPMENTS =
        new ConsumedSubscription("sample-shipping", PREPARE_SHIPMENT, ORDER_PLACED, ConsumedSubscription.EVENT).name();
    private static final String CANCELLATIONS = new ConsumedSubscription("sample-orders",
        "sample-orders.cancel-order.v1", CANCEL_ORDER, ConsumedSubscription.COMMAND).name();

    private static final SampleInfrastructure INFRASTRUCTURE = new SampleInfrastructure();
    private static final AtomicBoolean STARTED = new AtomicBoolean();
    private static final String ALICE = "Basic "
        + Base64.getEncoder().encodeToString("ops-alice:the-key-of-alice".getBytes(StandardCharsets.UTF_8));

    @LocalServerPort
    private int port;

    @Autowired
    private RuntimeShellBootstrap runtime;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private MeterRegistry meters;

    @Autowired
    private EventsEndpoint events;

    @LocalManagementPort
    private int management;

    /** Who the audit says acted, and what they did. */
    private static final List<String> AUDITED = new CopyOnWriteArrayList<>();

    /** Stands for platform-audit, which this host does not carry: without an audit every discard is refused. */
    @TestConfiguration
    static class Audit {

        @Bean
        MessageOperationAudit messageOperationAudit() {
            return operation -> AUDITED.add(operation.operator() + " " + operation.action());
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
    }

    @Test
    void aDiscardedEventIsNotHandledWhenItsOutboxSendsItAgain() throws Exception {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("ALTER TABLE sample_shipping_shipment ADD CONSTRAINT refused CHECK (sku <> 'sku-refused')");
        String orderId = place("sku-refused");
        String eventId = jdbc.queryForObject("SELECT event_id FROM sample_orders_outbox WHERE partition_key = ?",
            String.class, "order." + orderId);
        await("sample-shipping parked the event", () -> parked(SHIPMENTS).contains(eventId));

        discard(SHIPMENTS, eventId);

        assertEquals(List.of(SampleHost.TENANT), jdbc.queryForList("SELECT tenant_id FROM sample_shipping_inbox"
            + " WHERE handler_id = ? AND message_id = ? AND status = 'PROCESSED'", Long.class, PREPARE_SHIPMENT,
            eventId));
        jdbc.execute("ALTER TABLE sample_shipping_shipment DROP CONSTRAINT refused");
        sendAgain(eventId, ORDER_PLACED);
        assertEquals(0, count(jdbc, "SELECT COUNT(*) FROM sample_shipping_shipment WHERE order_id = ?", orderId));
        await("the event is not parked again", () -> !parked(SHIPMENTS).contains(eventId));
    }

    @Test
    void aDiscardedCommandDoesNotRunWhenItsOutboxSendsItAgainAndItsSenderReadsThat() throws Exception {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        String orderId = place("sku-1");
        await("sample-shipping prepared the shipment", () -> count(jdbc,
            "SELECT COUNT(*) FROM sample_shipping_shipment WHERE order_id = ?", orderId) == 1);
        jdbc.execute("ALTER TABLE sample_orders_order ADD CONSTRAINT refused CHECK (status <> 'CANCELLED')");
        HttpResponse<String> refusal = SampleInfrastructure.post(port,
            "/api/sample-shipping/shipments/" + orderId + "/refuse", Map.of());
        assertEquals(202, refusal.statusCode(), refusal.body());
        String commandId = JSON.readTree(refusal.body()).get("commandId").asString();
        await("sample-orders parked the command", () -> parked(CANCELLATIONS).contains(commandId));
        assertEquals("PARKED", cancellation(commandId));

        discard(CANCELLATIONS, commandId);

        assertEquals("DISCARDED", cancellation(commandId));
        jdbc.execute("ALTER TABLE sample_orders_order DROP CONSTRAINT refused");
        sendAgain(commandId, CANCEL_ORDER);
        assertEquals("PLACED", jdbc.queryForObject("SELECT status FROM sample_orders_order WHERE id = ?", String.class,
            Long.parseLong(orderId)));
        assertEquals("DISCARDED", cancellation(commandId));
    }

    @Test
    void whatTheInboxCannotHoldIsDiscardedTooForItCanNeverBeHandled() throws Exception {
        // Two records that something else wrote to the topic, so that their publisher is refused: one of the platform,
        // in no tenant, and one whose id is longer than the inbox's column.
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        String stranger = "stranger-" + UUID.randomUUID();
        String tooLong = stranger + "-" + "x".repeat(64);
        for (String eventId : List.of(stranger, tooLong)) {
            INFRASTRUCTURE.send(INFRASTRUCTURE.topic("brix.event." + ORDER_PLACED), eventId,
                JSON.writeValueAsString(fromNobody(eventId)));
        }
        await("both are parked", () -> parked(SHIPMENTS).containsAll(List.of(stranger, tooLong)));

        discard(SHIPMENTS, stranger);
        discard(SHIPMENTS, tooLong);

        assertEquals(1, count(jdbc, "SELECT COUNT(*) FROM sample_shipping_inbox WHERE message_id = ?"
            + " AND tenant_id IS NULL AND status = 'PROCESSED'", stranger));
        assertEquals(0, count(jdbc, "SELECT COUNT(*) FROM sample_shipping_inbox WHERE message_id = ?", tooLong));
        await("neither is parked", () -> !parked(SHIPMENTS).contains(stranger) && !parked(SHIPMENTS).contains(tooLong));
    }

    private String place(String sku) throws Exception {
        HttpResponse<String> placed = SampleInfrastructure.place(port, Map.of("sku", sku, "quantity", 1));
        assertEquals(201, placed.statusCode(), placed.body());
        return JSON.readTree(placed.body()).get("orderId").asString();
    }

    /** What the command's sender reads of it. */
    private String cancellation(String commandId) throws Exception {
        HttpResponse<String> cancellation =
            SampleInfrastructure.get(port, "/api/sample-shipping/cancellations/" + commandId);
        assertEquals(200, cancellation.statusCode(), cancellation.body());
        return JSON.readTree(cancellation.body()).get("status").asString();
    }

    private List<String> parked(String subscription) {
        EventsEndpoint.ParkedEvents parked = events.parked().getBody();
        return parked == null ? List.of() : parked.subscriptions().getOrDefault(subscription, List.of()).stream()
            .map(ParkedEvent::eventId)
            .toList();
    }

    /** Discards it as an operator does: through the management port, with a key of their own. */
    private void discard(String subscription, String eventId) throws Exception {
        String path = "/actuator/events/" + subscription + "/" + eventId + "?reason=corrected%20by%20hand";
        assertEquals(401, SampleInfrastructure.delete(management, path).statusCode());

        HttpResponse<String> discarded = SampleInfrastructure.delete(management, path, "Authorization", ALICE);

        assertEquals(200, discarded.statusCode(), discarded.body());
        assertEquals("ops-alice " + MessageOperationAudit.DISCARDED, AUDITED.get(AUDITED.size() - 1));
    }

    /** Has the publisher's outbox send the message again, and waits until its one subscription is done with it. */
    private void sendAgain(String eventId, String type) throws Exception {
        double before = delivered(type);
        HttpResponse<String> sent = SampleInfrastructure.post(management, "/actuator/outbox/" + eventId + "/republish",
            HttpRequest.BodyPublishers.ofString("{\"reason\":\"another subscription needs it\"}"),
            "Content-Type", "application/json", "Authorization", ALICE);
        assertEquals(200, sent.statusCode(), sent.body());
        assertEquals("ops-alice " + MessageOperationAudit.REPUBLISHED, AUDITED.get(AUDITED.size() - 1));
        await("the message arrived again", () -> delivered(type) > before);
    }

    /** Deliveries of a message type that its subscription took, the ones its inbox skipped included. */
    private double delivered(String type) {
        return meters.find(MicrometerEventSubscriptionMetrics.DELIVERED).tag("type", type).counters().stream()
            .mapToDouble(Counter::count)
            .sum();
    }

    private static Map<String, Object> fromNobody(String eventId) {
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("messageId", eventId);
        envelope.put("eventId", eventId);
        envelope.put("messageKind", "EVENT");
        envelope.put("eventType", ORDER_PLACED);
        envelope.put("schemaVersion", "1.0.0");
        envelope.put("reliability", "STANDARD");
        envelope.put("producerPluginId", "nobody");
        envelope.put("scope", "PLATFORM");
        envelope.put("occurredAt", OffsetDateTime.now(ZoneOffset.UTC).toString());
        envelope.put("correlationId", "stranger");
        envelope.put("partitionKey", "stranger");
        envelope.put("payload", Map.of());
        return envelope;
    }
}
