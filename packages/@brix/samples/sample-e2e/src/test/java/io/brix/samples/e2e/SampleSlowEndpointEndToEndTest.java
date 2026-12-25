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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import io.runtime.orchestrator.bootstrap.RuntimeShellBootstrap;

/**
 * An endpoint whose calls all hang leaves the others their connections, end to end on PostgreSQL (review of 2026-12-25,
 * finding 18; waits and connections design §3.4, D389). Another application keeps the table of the orders locked while
 * forty callers read an order again and again: each read that has a connection keeps it and waits for the table.
 * sample-shipping goes on as if nothing had happened.
 *
 * <p>Before, the reads had all connections that new work may have, and whoever asked for a shipment got none until the
 * deadline.</p>
 */
@SpringBootTest(classes = SampleHost.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
    "spring.jpa.open-in-view=false",
    "spring.datasource.hikari.maximum-pool-size=20",
    "brix.capability.required[0]=io.runtime.sdk.capability.IdGeneratorCapability",
    "brix.runtime-shell.required-plugins[0]=sample-orders",
    "brix.runtime-shell.required-plugins[1]=sample-shipping",
    "brix.runtime-shell.endpoint-deadline-millis=10000",
    "brix.outbox.relay.enabled=true",
    "brix.outbox.relay.persistence.enabled=true",
    "brix.outbox.relay.owner=sample-e2e",
    "brix.outbox.relay.transport=kafka",
    "brix.outbox.relay.poll-delay=100ms",
    "brix.query.max-deadline=5s",
    // sample-orders' heartbeat is due every two seconds, more often than a host allows by default.
    "brix.tasks.min-interval=1s"
})
@EnabledIfEnvironmentVariable(named = "BRIX_P0_POSTGRES_URL", matches = ".+",
    disabledReason = "needs a throwaway PostgreSQL in BRIX_P0_POSTGRES_URL, _USER and _PASSWORD")
class SampleSlowEndpointEndToEndTest {

    private static final SampleInfrastructure INFRASTRUCTURE = new SampleInfrastructure();
    private static final int CALLERS = 40;
    /** What one endpoint may have of the 17 connections that a pool of 20 has for new work. */
    private static final int FOR_ONE_ENDPOINT = 4;

    @LocalServerPort
    private int port;

    @Autowired
    private RuntimeShellBootstrap runtime;

    @Autowired
    private MeterRegistry meters;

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

    @Test
    void anEndpointWhoseCallsAllHangLeavesTheOthersTheirConnections() throws Exception {
        runtime.start().readyFuture().toCompletableFuture().get(WAIT.toSeconds(), TimeUnit.SECONDS);
        HttpResponse<String> placed = SampleInfrastructure.place(port, Map.of("sku", "sku-slow", "quantity", 1));
        assertEquals(201, placed.statusCode(), placed.body());
        String order = JSON.readTree(placed.body()).get("orderId").asString();
        await("the order was shipped", () -> shipment(order).equals("200"));
        for (int call = 0; call < 20; call++) {
            // The host's first calls are slow, and how slow is not the question here.
            assertEquals("200", shipment(order));
            assertEquals("200", read(order));
        }

        ExecutorService threads = Executors.newFixedThreadPool(64);
        AtomicBoolean enough = new AtomicBoolean();
        Map<String, Integer> reads = new ConcurrentHashMap<>();
        List<Future<?>> readers = new ArrayList<>();
        try (Connection other = INFRASTRUCTURE.connection()) {
            other.setAutoCommit(false);
            try (Statement statement = other.createStatement()) {
                statement.execute("LOCK TABLE sample_orders_order IN ACCESS EXCLUSIVE MODE");
            }
            for (int reader = 0; reader < CALLERS; reader++) {
                readers.add(threads.submit(() -> {
                    while (!enough.get()) {
                        reads.merge(read(order), 1, Integer::sum);
                    }
                }));
            }
            await("reads wait for the table", () -> waiting(other) >= FOR_ONE_ENDPOINT);
            Thread.sleep(1000);

            List<Long> millis = new ArrayList<>();
            for (long end = System.nanoTime() + Duration.ofSeconds(4).toNanos(); System.nanoTime() < end;) {
                long asked = System.nanoTime();
                assertEquals("200", shipment(order));
                millis.add(Duration.ofNanos(System.nanoTime() - asked).toMillis());
            }
            assertTrue(millis.stream().sorted().toList().get(millis.size() / 2) <= 100, millis::toString);
            assertEquals(FOR_ONE_ENDPOINT, waiting(other));
            other.rollback();
            await("orders are read again", () -> reads.containsKey("200"));
        } finally {
            enough.set(true);
        }
        for (Future<?> reader : readers) {
            reader.get(WAIT.toSeconds(), TimeUnit.SECONDS);
        }
        assertEquals(reads.get("503 persistence.unavailable"), (int) meters.get("brix.persistence.connections.refused")
            .tags("module", "sample-orders", "kind", "http", "entry", "sample-orders.show.v1").counter().count());

        // Many short calls at once are no slow endpoint: they take turns, and none is refused. When the machine is too busy
        // to serve them in the second that each may wait, they come again.
        await("64 calls at once are all answered", () -> atOnce(threads, 64, order).equals(Set.of("200")));
        threads.shutdown();
    }

    /** Asks for the shipment as many times at once, and returns the answers there were. */
    private Set<String> atOnce(ExecutorService threads, int calls, String order) {
        CyclicBarrier together = new CyclicBarrier(calls);
        List<Future<String>> asked = new ArrayList<>();
        for (int call = 0; call < calls; call++) {
            asked.add(threads.submit(() -> {
                together.await();
                return shipment(order);
            }));
        }
        Set<String> answers = new HashSet<>();
        for (Future<String> each : asked) {
            try {
                answers.add(each.get(WAIT.toSeconds(), TimeUnit.SECONDS));
            } catch (Exception unanswered) {
                throw new IllegalStateException(unanswered);
            }
        }
        return answers;
    }

    /** How many transactions wait for the table of the orders. */
    private static int waiting(Connection connection) {
        try (Statement statement = connection.createStatement(); ResultSet waiting = statement.executeQuery(
                "SELECT COUNT(*) FROM pg_locks WHERE relation = 'sample_orders_order'::regclass AND NOT granted")) {
            waiting.next();
            return waiting.getInt(1);
        } catch (SQLException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private String read(String order) {
        return answer("/api/sample-orders/orders/" + order);
    }

    private String shipment(String order) {
        return answer("/api/sample-shipping/shipments/" + order);
    }

    /** The answer's status and, unless it is 200, its error code. */
    private String answer(String path) {
        try {
            HttpResponse<String> answer = SampleInfrastructure.get(port, path);
            return answer.statusCode() == 200 ? "200"
                : answer.statusCode() + " " + JSON.readTree(answer.body()).path("errorCode").asString();
        } catch (Exception unanswered) {
            throw new IllegalStateException(unanswered);
        }
    }
}
