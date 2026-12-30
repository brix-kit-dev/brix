/*
 * Copyright 2026 Runtime SDK Authors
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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import io.runtime.orchestrator.bootstrap.RuntimeShellBootstrap;
import io.runtime.orchestrator.operational.RuntimeMessageView;
import io.runtime.orchestrator.operational.RuntimeMessageView.Handling;
import io.runtime.orchestrator.operational.RuntimeMessageView.Kind;
import io.runtime.orchestrator.operational.RuntimeMessageView.Message;
import io.runtime.orchestrator.operational.RuntimeMessageView.Overview;
import io.runtime.orchestrator.operational.RuntimeMessageView.Search;
import io.runtime.orchestrator.operational.RuntimeMessageView.Status;
import io.runtime.orchestrator.operational.RuntimeMessageView.Stopped;
import io.runtime.orchestrator.operational.RuntimeMessageView.Subscriber;
import io.runtime.orchestrator.operational.RuntimeMessageView.Subscription;
import io.runtime.sdk.capability.PersistenceCapabilityException;

/**
 * An operational module looks at the messages of a whole host, on PostgreSQL and Kafka (root BRX-RS-HOST-025; message page
 * design §6 point 3): how many wait, what has stopped, the way of one message and its content. Afterwards every table and
 * every position in Kafka is as it was, and while Kafka is down the rest is still told.
 */
@DirtiesContext
@SpringBootTest(classes = SampleHost.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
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
    "brix.infra.kafka.events.partitions=3",
    "brix.query.max-deadline=5s",
    "brix.tasks.min-interval=1s"
})
@EnabledIfEnvironmentVariable(named = "BRIX_P0_POSTGRES_URL", matches = ".+",
    disabledReason = "needs a throwaway PostgreSQL in BRIX_P0_POSTGRES_URL, _USER and _PASSWORD")
class SampleMessageViewEndToEndTest {

    private static final String ORDER_PLACED = "SampleOrderPlaced";
    private static final String CANCEL_ORDER = "sample-orders.cancel-order";
    private static final String CUSTOMER = "Hanako Yamada";

    @RegisterExtension
    private static final SampleInfrastructure INFRASTRUCTURE = new SampleInfrastructure();

    @LocalServerPort
    private int port;

    @Autowired
    private RuntimeShellBootstrap runtime;

    @Autowired
    private DataSource dataSource;

    @DynamicPropertySource
    static void connections(DynamicPropertyRegistry registry) {
        INFRASTRUCTURE.register(registry);
    }

    @Test
    void anOperatorSeesWhatBecameOfTheMessagesAndLeavesEverythingAsItWas() throws Exception {
        runtime.start().readyFuture().toCompletableFuture().get(WAIT.toSeconds(), TimeUnit.SECONDS);
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        RuntimeMessageView view = SampleOperationsModule.MESSAGES.get();
        assertNotNull(view, "the module lists the privilege in its platform-operational.yaml");

        // An order that is shipped; its shipment is refused twice, so a command cancels it and another finds that done.
        String order = place("sku-1");
        await("sample-shipping prepared the shipment", () -> count(jdbc,
            "SELECT COUNT(*) FROM sample_shipping_shipment WHERE order_id = ?", order) == 1);
        String cancelled = refuse(order);
        await("sample-orders cancelled the order", () -> count(jdbc,
            "SELECT COUNT(*) FROM sample_orders_inbox WHERE message_id = ?", cancelled) == 1);
        String again = refuse(order);
        await("sample-orders took the second command", () -> count(jdbc,
            "SELECT COUNT(*) FROM sample_orders_inbox WHERE message_id = ?", again) == 1);
        // An order whose shipment sample-shipping cannot write, and a record at the broker that is no message.
        jdbc.execute("ALTER TABLE sample_shipping_shipment ADD CONSTRAINT refused CHECK (sku <> 'sku-refused')");
        String stuck = eventOf(jdbc, place("sku-refused"));
        INFRASTRUCTURE.send(INFRASTRUCTURE.topic("brix.event." + ORDER_PLACED), "a key", "this is no message: " + CUSTOMER);

        // What the outbox may hold besides: 250 messages of one moment, one whose schema this host does not have, one of
        // the largest tenant number with a member no schema names, and one that names a person.
        String placed = eventOf(jdbc, order);
        copy(jdbc, placed, 250, "of-one-moment-", "1.0.0", null);
        copy(jdbc, placed, 1, "of-tomorrow-", "1.9.0", null);
        copy(jdbc, placed, 1, "largest-", "1.0.0", "{\"tenantId\": 9223372036854775807, \"orderId\": \"9223372036854775806\","
            + " \"sku\": \"sku-1\", \"quantity\": 1, \"version\": 1, \"" + CUSTOMER + "\": \"" + CUSTOMER + "\"}");
        copy(jdbc, placed, 1, "named-", "1.1.0", "{\"tenantId\": 42, \"orderId\": \"7\", \"customer\": \"" + CUSTOMER
            + "\", \"note\": \"for " + CUSTOMER + "\"}");
        jdbc.update("UPDATE sample_orders_outbox SET tenant_id = 9223372036854775807 WHERE event_id = 'largest-1'");
        await("both are parked, and nothing is on its way any more", () -> count(jdbc, "SELECT COUNT(*) FROM (SELECT"
            + " status FROM sample_orders_outbox UNION ALL SELECT status FROM sample_shipping_outbox) AS messages"
            + " WHERE status IN ('PENDING', 'IN_FLIGHT')") == 0 && INFRASTRUCTURE.parkedAndAllElseFinished(2));

        // Nobody has looked yet: what the first look of a host may leave behind would show too.
        Map<String, Object> positions = INFRASTRUCTURE.positions();
        Map<String, String> tables = tables(jdbc);

        // How many wait and have stopped, and why. The oldest that stopped comes first.
        Overview overview = view.overview(Search.LATEST);
        assertEquals(List.of(
            new Subscription("sample-orders", Kind.COMMAND, CANCEL_ORDER, 0L, 0L),
            new Subscription("sample-shipping", Kind.EVENT, ORDER_PLACED, 0L, 2L),
            new Subscription("sample-shipping", Kind.EVENT, "SampleOrderQuantityAdjusted", 0L, 0L)),
            overview.subscriptions());
        assertEquals(0, overview.backlog().parkedInOutboxes());
        assertEquals(Set.of(stuck + " EVENT_HANDLER_FAILED 2 42", "null EVENT_ENVELOPE_INVALID 1 null"),
            overview.stopped().stream().map(each -> each.messageId() + " " + each.reasonCode() + " " + each.attempts() + " "
                + each.tenantId()).collect(Collectors.toSet()), overview.stopped().toString());
        assertTrue(overview.stopped().stream().map(Stopped::moduleId).allMatch("sample-shipping"::equals));
        assertEquals(List.of("SampleOrderActivity", ORDER_PLACED, "SampleOrderQuantityAdjusted", CANCEL_ORDER),
            overview.messageTypes());

        // Every message of both modules, page by page, although 250 of them have the same time.
        List<String> met = new ArrayList<>(overview.messages().stream().map(Message::messageId).toList());
        for (String older = overview.older(); older != null;) {
            Overview page = view.overview(new Search(null, null, null, null, older));
            met.addAll(page.messages().stream().map(Message::messageId).toList());
            older = page.older();
        }
        List<String> written = jdbc.queryForList("SELECT event_id FROM sample_orders_outbox UNION ALL"
            + " SELECT event_id FROM sample_shipping_outbox", String.class);
        assertEquals(written.size(), met.size(), "none twice");
        assertEquals(Set.copyOf(written), Set.copyOf(met), "none left out");
        assertEquals(257, met.size(), "two orders, two commands and 253 copies");

        // The way of an event, of one that stopped, and of two commands.
        RuntimeMessageView.Way shipped = view.way(placed).orElseThrow();
        assertEquals(List.of(Handling.RECORDED), handled(shipped));
        assertEquals(Status.SENT, shipped.message().status());
        assertEquals(SampleHost.TENANT, shipped.message().tenantId());
        assertEquals("sample-orders", shipped.message().publisher());
        assertFalse(shipped.message().sentAt().isBefore(shipped.message().writtenAt().minusSeconds(1)));
        assertEquals(List.of(Handling.PARKED), handled(view.way(stuck).orElseThrow()));
        assertEquals("EVENT_HANDLER_FAILED", view.way(stuck).orElseThrow().subscribers().get(0).reasonCode());
        assertEquals(List.of(Handling.SUCCEEDED), handled(view.way(cancelled).orElseThrow()));
        assertEquals(Kind.COMMAND, view.way(cancelled).orElseThrow().message().kind());
        assertEquals(List.of(Handling.DUPLICATE), handled(view.way(again).orElseThrow()));

        // The content of an event and of a command as they were sent, and only what their schemas class as fit to show.
        assertEquals("""
            {
              "sku": "sku-1",
              "orderId": "%s",
              "version": 1,
              "quantity": 1,
              "tenantId": 42
            }""".formatted(order), content(view, placed));
        assertEquals("""
            {
              "reason": "SHIPPING_REFUSED",
              "orderId": "%s"
            }""".formatted(order), content(view, cancelled));
        assertEquals("<schema-unknown>", content(view, "of-tomorrow-1"));
        assertEquals("""
            {
              "note": <unclassified>,
              "orderId": "7",
              "customer": <personal>,
              "tenantId": 42
            }""", content(view, "named-1"));
        assertEquals("""
            {
              "sku": "sku-1",
              "orderId": "9223372036854775806",
              "version": 1,
              "quantity": 1,
              "tenantId": 9223372036854775807,
              "*": <unclassified>
            }""", content(view, "largest-1"));
        assertEquals(9223372036854775807L, view.way("largest-1").orElseThrow().message().tenantId());
        String told = overview.toString() + shipped + view.way(stuck);
        assertFalse(told.contains(CUSTOMER) || told.contains("order." + order), told);

        assertEquals(positions, INFRASTRUCTURE.positions(), "no group moved, none is new, and nothing was sent");
        assertEquals(tables, tables(jdbc), "no table changed");
        assertEquals(List.of(), overview.unread());

        // A database that takes too long ends the look, well within the ten seconds an endpoint has.
        try (Connection another = INFRASTRUCTURE.connection(); Statement statement = another.createStatement()) {
            another.setAutoCommit(false);
            statement.execute("LOCK TABLE sample_shipping_outbox IN ACCESS EXCLUSIVE MODE");
            long asked = System.nanoTime();
            PersistenceCapabilityException late =
                assertThrows(PersistenceCapabilityException.class, () -> view.overview(Search.LATEST));
            assertEquals(PersistenceCapabilityException.Code.TIMEOUT, late.code());
            assertTrue(Duration.ofNanos(System.nanoTime() - asked).toSeconds() < 8);
            another.rollback();
        }

        // Kafka goes down. What it alone knows is not known any more; everything else is told, and in time.
        INFRASTRUCTURE.stopKafka();
        String waiting = eventOf(jdbc, place("sku-2"));
        long began = System.nanoTime();
        Overview without = view.overview(Search.LATEST);
        assertTrue(Duration.ofNanos(System.nanoTime() - began).toSeconds() < 8, "within the time an endpoint has");
        assertNull(without.backlog().unfinished());
        without.subscriptions().forEach(each -> assertNull(each.unfinished(), each.toString()));
        assertEquals(1, without.backlog().waiting());
        assertEquals(waiting, without.messages().get(0).messageId());
        assertEquals(Status.WAITING, without.messages().get(0).status());
        assertEquals(2, without.backlog().parkedAtSubscriptions(), "the host has read what is parked before");
        assertEquals(List.of(Handling.NONE), handled(view.way(waiting).orElseThrow()));
        assertEquals(List.of(Handling.RECORDED), handled(view.way(placed).orElseThrow()));
        assertTrue(content(view, waiting).contains("sku-2"));
    }

    private String place(String sku) throws Exception {
        HttpResponse<String> placed = SampleInfrastructure.place(port, Map.of("sku", sku, "quantity", 1));
        assertEquals(201, placed.statusCode(), placed.body());
        return JSON.readTree(placed.body()).get("orderId").asString();
    }

    private String refuse(String orderId) throws Exception {
        HttpResponse<String> refusal =
            SampleInfrastructure.post(port, "/api/sample-shipping/shipments/" + orderId + "/refuse", Map.of());
        assertEquals(202, refusal.statusCode(), refusal.body());
        return JSON.readTree(refusal.body()).get("commandId").asString();
    }

    private static String eventOf(JdbcTemplate jdbc, String orderId) {
        return jdbc.queryForObject("SELECT event_id FROM sample_orders_outbox WHERE partition_key = ? AND message_type = ?",
            String.class, "order." + orderId, ORDER_PLACED);
    }

    /** Writes copies of a message that was sent, as another version or another host may have left them in the outbox. */
    private static void copy(JdbcTemplate jdbc, String eventId, int copies, String prefix, String version,
            String payload) {
        jdbc.update("""
            INSERT INTO sample_orders_outbox (message_id, event_id, message_kind, message_type, event_type, schema_version,
                tenant_id, partition_key, payload, reliability, producer_plugin_id, scope, correlation_id, traceparent,
                status, occurred_at, available_at, attempt_count, published_at, created_at)
            SELECT ? || n, ? || n, message_kind, message_type, event_type, ?, tenant_id, partition_key,
                COALESCE(?::jsonb, payload), reliability, producer_plugin_id, scope, correlation_id, traceparent, status,
                occurred_at, available_at, attempt_count, published_at, created_at
              FROM sample_orders_outbox, generate_series(1, ?) AS copies(n)
             WHERE event_id = ?
            """, prefix, prefix, version, payload, copies, eventId);
    }

    private static List<Handling> handled(RuntimeMessageView.Way way) {
        return way.subscribers().stream().map(Subscriber::handling).toList();
    }

    /** The content with each gap written as {@code <why>}. */
    private static String content(RuntimeMessageView view, String messageId) {
        return view.content(messageId).orElseThrow().parts().stream()
            .map(part -> part.masked() == null ? part.text() : "<" + part.masked() + ">").collect(Collectors.joining());
    }

    /** What every table of the run holds, without the claims of sample-orders' heartbeat, which goes on meanwhile. */
    private static Map<String, String> tables(JdbcTemplate jdbc) {
        Map<String, String> contents = new TreeMap<>();
        jdbc.queryForList("SELECT table_name FROM information_schema.tables WHERE table_schema = current_schema()"
            + " AND table_name <> 'sample_orders_task_run'", String.class).forEach(table -> contents.put(table,
                jdbc.queryForObject("SELECT COUNT(*) || ' ' || COALESCE(md5(string_agg(t::text, '|' ORDER BY t::text)), '')"
                    + " FROM " + table + " t", String.class)));
        return contents;
    }
}
