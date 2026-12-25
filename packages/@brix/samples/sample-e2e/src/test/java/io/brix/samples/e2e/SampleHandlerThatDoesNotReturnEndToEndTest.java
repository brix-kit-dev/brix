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

import java.net.http.HttpResponse;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import javax.sql.DataSource;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.actuate.endpoint.SecurityContext;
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
import io.runtime.orchestrator.event.ParkedEvent;
import io.runtime.orchestrator.outbox.MessageOperationAudit;

/**
 * A handler that never returns costs its own event and no other, end to end on PostgreSQL and Kafka (review of
 * 2026-12-25, finding 5; waits and connections design §2 and §3.2, D386 and D387). Ten orders are placed, and the handler
 * of the first that arrives waits for ever, deaf to its interrupt, as one does in a {@code join()}. Its event is parked
 * once its thread is given up, the nine behind it are handled, and an operator replays the parked one later.
 *
 * <p>A host gives its handlers half its relay lease: the 4 s lease here gives them 2 s, and five seconds later the
 * runtime goes on without the thread.</p>
 */
@SpringBootTest(classes = {SampleHost.class, SampleHandlerThatDoesNotReturnEndToEndTest.Setup.class},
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
    "brix.outbox.relay.retry-backoff-base=200ms",
    "brix.outbox.relay.retry-jitter-max=50ms",
    "brix.outbox.relay.lease-duration=4s",
    "brix.infra.kafka.outbox.publish-timeout-ms=3000",
    "brix.query.max-deadline=5s",
    "brix.tasks.min-interval=1s"
})
@EnabledIfEnvironmentVariable(named = "BRIX_P0_POSTGRES_URL", matches = ".+",
    disabledReason = "needs a throwaway PostgreSQL in BRIX_P0_POSTGRES_URL, _USER and _PASSWORD")
class SampleHandlerThatDoesNotReturnEndToEndTest {

    private static final int ORDERS = 10;
    private static final String SHIPMENTS = new ConsumedSubscription("sample-shipping",
        "sample-shipping.prepare-shipment.v1", "SampleOrderPlaced", ConsumedSubscription.EVENT).name();

    private static final SampleInfrastructure INFRASTRUCTURE = new SampleInfrastructure();
    /** How many of the next handlers that prepare a shipment never return, and what ends their wait after all. */
    private static final AtomicInteger HANG = new AtomicInteger();
    private static final CountDownLatch END = new CountDownLatch(1);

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

    @TestConfiguration
    static class Setup {

        /** Stands for platform-audit, which this host does not carry: without an audit every replay is refused. */
        @Bean
        MessageOperationAudit messageOperationAudit() {
            return operation -> { };
        }

        /** Makes the handler that prepares a shipment wait before its insert, whatever its thread is told. */
        @Bean
        static BeanPostProcessor hangsBeforeItsInsert() {
            return new BeforeEachStatement(sql -> {
                if (sql.startsWith("insert into sample_shipping_shipment")
                        && HANG.getAndUpdate(left -> Math.max(0, left - 1)) > 0) {
                    awaitTheEnd();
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

    @AfterEach
    void letGo() {
        END.countDown();
    }

    @Test
    void theEventsBehindAHandlerThatNeverReturnsAreHandledAndItsOwnIsParkedForAnOperator() throws Exception {
        runtime.start().readyFuture().toCompletableFuture().get(WAIT.toSeconds(), TimeUnit.SECONDS);
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        HANG.set(1);
        List<String> orders = new ArrayList<>();
        for (int order = 0; order < ORDERS; order++) {
            HttpResponse<String> placed = SampleInfrastructure.place(port, Map.of("sku", "sku-" + order, "quantity", 1));
            assertEquals(201, placed.statusCode(), placed.body());
            orders.add(JSON.readTree(placed.body()).get("orderId").asString());
        }

        await("the nine others were shipped", Duration.ofSeconds(30), () -> shipped(jdbc).size() == ORDERS - 1);
        await("the event whose handler hangs was parked", () -> parked().size() == 1);
        ParkedEvent stuck = parked().get(0);
        assertEquals("EVENT_HANDLER_STUCK", stuck.errorCode());
        assertEquals(1, stuck.attempts(), "it is not tried again by itself: the next try would cost another thread");
        assertEquals(1, stuckThreads());

        // The thread is back after all. Its connection has gone, so what it still does changes nothing.
        END.countDown();
        await("the thread came back", () -> stuckThreads() == 0);
        assertEquals(ORDERS - 1, shipped(jdbc).size());
        assertEquals(1, parked().size());

        assertEquals(new EventsEndpoint.Outcome(SHIPMENTS, stuck.eventId(), true, null), events.replay(SHIPMENTS,
            stuck.eventId(), "ops-alice", "the plugin is repaired", SecurityContext.NONE).getBody());
        assertEquals(orders.stream().sorted().toList(), shipped(jdbc));
        assertEquals(ORDERS, count(jdbc, "SELECT COUNT(*) FROM sample_shipping_inbox WHERE status = 'PROCESSED'"));
        await("nothing is parked any more", () -> parked().isEmpty());
    }

    private static List<String> shipped(JdbcTemplate jdbc) {
        return jdbc.queryForList("SELECT order_id FROM sample_shipping_shipment ORDER BY order_id", String.class);
    }

    private List<ParkedEvent> parked() {
        EventsEndpoint.ParkedEvents parked = events.parked().getBody();
        return parked == null ? List.of() : parked.subscriptions().getOrDefault(SHIPMENTS, List.of());
    }

    private double stuckThreads() {
        return meters.find("brix.call.threads.stuck").gauges().stream().mapToDouble(Gauge::value).sum();
    }

    private static void awaitTheEnd() {
        while (END.getCount() > 0) {
            try {
                END.await();
            } catch (InterruptedException deafToIt) {
                // That is what is wrong with it.
            }
        }
    }
}
