/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.samples.e2e;

import static io.brix.samples.e2e.SampleInfrastructure.JSON;
import static io.brix.samples.e2e.SampleInfrastructure.WAIT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.http.HttpResponse;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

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
 * More reads at once than the pool has connections, each of which needs two of them: a read of an order keeps the
 * connection of sample-orders' unit of work while sample-shipping answers its query on another (root
 * BRX-RS-MESSAGE-008). They are answered, and messages are delivered meanwhile (query design §5.8 item 6;
 * standard-link plan queue item 43, D275).
 *
 * <p>Before item 43 the reads that came first took every connection and waited for each other's until their queries'
 * deadline, and the query's circuit breaker then refused most of the rest: in 12 s on a host with 20 connections, 30
 * callers got 147 answers and 3,484 refusals.</p>
 *
 * <p>The endpoint has four connections of the twenty for calls that begin (waits and connections design §3.4). The thirty
 * callers take turns for them, and on a busy machine one may wait longer than the second it has. No query ever fails. That
 * calls which have begun get what they still need, however many begin, is what {@code ConnectionReserveTest} of the
 * persistence adapter is about: here the endpoint's four never use the pool up.</p>
 */
@SpringBootTest(classes = SampleHost.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
    "spring.jpa.open-in-view=false",
    "spring.datasource.hikari.maximum-pool-size=20",
    "brix.capability.required[0]=io.runtime.sdk.capability.IdGeneratorCapability",
    "brix.runtime-shell.required-plugins[0]=sample-orders",
    "brix.runtime-shell.required-plugins[1]=sample-shipping",
    "brix.outbox.relay.enabled=true",
    "brix.outbox.relay.persistence.enabled=true",
    "brix.outbox.relay.owner=sample-e2e",
    "brix.outbox.relay.transport=kafka",
    "brix.outbox.relay.poll-delay=100ms",
    // The hard cap of every typed query; a host whose plugins declare queries does not start without it (MESSAGE-005).
    "brix.query.max-deadline=5s",
    // sample-orders' heartbeat is due every two seconds, more often than a host allows by default.
    "brix.tasks.min-interval=1s"
})
@EnabledIfEnvironmentVariable(named = "BRIX_P0_POSTGRES_URL", matches = ".+",
    disabledReason = "needs a throwaway PostgreSQL in BRIX_P0_POSTGRES_URL, _USER and _PASSWORD")
class SampleConnectionPoolEndToEndTest {

    private static final SampleInfrastructure INFRASTRUCTURE = new SampleInfrastructure();
    private static final int CALLERS = 30;
    private static final int READS_OF_EACH = 40;

    @LocalServerPort
    private int port;

    @Autowired
    private RuntimeShellBootstrap runtime;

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
    void readsThatEachNeedTwoConnectionsAreAnsweredWhileMessagesAreDelivered() throws Exception {
        runtime.start().readyFuture().toCompletableFuture().get(WAIT.toSeconds(), TimeUnit.SECONDS);
        String order = place("sku-read");
        awaitShipped(order);
        for (int read = 0; read < 20; read++) {
            // The host's first reads are slow, and how slow is not the question here.
            assertEquals("200", read(order));
        }

        ExecutorService threads = Executors.newFixedThreadPool(CALLERS);
        Map<String, Integer> answers = new TreeMap<>();
        try {
            List<Future<List<String>>> callers = new ArrayList<>();
            for (int caller = 0; caller < CALLERS; caller++) {
                callers.add(threads.submit(() -> {
                    List<String> answered = new ArrayList<>();
                    for (int read = 0; read < READS_OF_EACH; read++) {
                        answered.add(read(order));
                    }
                    return answered;
                }));
            }
            awaitShipped(place("sku-placed-meanwhile"));
            for (Future<List<String>> caller : callers) {
                caller.get(WAIT.toSeconds(), TimeUnit.SECONDS).forEach(answer -> answers.merge(answer, 1, Integer::sum));
            }
        } finally {
            threads.shutdownNow();
        }

        int refused = Optional.ofNullable(answers.remove("503 persistence.unavailable")).orElse(0);
        assertEquals(Map.of("200", CALLERS * READS_OF_EACH - refused), answers);
        assertTrue(refused <= CALLERS * READS_OF_EACH / 20, () -> refused + " reads got no connection in time");
    }

    /** Reads the order, and returns the answer's status and, unless it is 200, its error code. */
    private String read(String order) throws Exception {
        HttpResponse<String> answer = SampleInfrastructure.get(port, "/api/sample-orders/orders/" + order);
        return answer.statusCode() == 200 ? "200"
            : answer.statusCode() + " " + JSON.readTree(answer.body()).path("errorCode").asString();
    }

    private String place(String sku) throws Exception {
        HttpResponse<String> placed = SampleInfrastructure.place(port, Map.of("sku", sku, "quantity", 1));
        assertEquals(201, placed.statusCode(), placed.body());
        return JSON.readTree(placed.body()).get("orderId").asString();
    }

    private void awaitShipped(String order) throws InterruptedException {
        SampleInfrastructure.await("the shipment of " + order, () -> {
            try {
                return SampleInfrastructure.get(port, "/api/sample-shipping/shipments/" + order).statusCode() == 200;
            } catch (Exception unanswered) {
                throw new IllegalStateException(unanswered);
            }
        });
    }
}
