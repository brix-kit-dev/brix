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

import java.net.http.HttpResponse;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.TransactionExecution;
import org.springframework.transaction.TransactionExecutionListener;
import org.springframework.web.context.request.RequestContextHolder;

import io.runtime.orchestrator.bootstrap.RuntimeShellBootstrap;

/**
 * An operator's change whose handler answers after its deadline, end to end on PostgreSQL (root BRX-RS-DATA-011,
 * RESILIENCE-001; standard-link plan queue item 6, D122). The owner committed the change in its own unit of work in
 * time, so the call's 504 leaves the outcome unknown to the caller; a repeat with the same key gets the kept result
 * without the owner writing again. The host's endpoint deadline is 4 s here, which caps {@code interactive-write}.
 *
 * <p>And a call that first reaches the database after its deadline: 504 too, with nothing written (standard-link plan
 * queue item 41, D272).</p>
 */
@SpringBootTest(classes = SampleHost.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
    "spring.jpa.open-in-view=false",
    "brix.capability.required[0]=io.runtime.sdk.capability.IdGeneratorCapability",
    "brix.runtime-shell.required-plugins[0]=sample-orders",
    "brix.runtime-shell.required-plugins[1]=sample-shipping",
    "brix.runtime-shell.required-operational-modules[0]=sample-operations",
    "brix.runtime-shell.endpoint-deadline-millis=4000",
    "brix.infra.database.migration.fail-on-error=true",
    "brix.outbox.relay.enabled=true",
    "brix.outbox.relay.persistence.enabled=true",
    "brix.outbox.relay.owner=sample-e2e",
    "brix.outbox.relay.transport=kafka",
    "brix.outbox.relay.poll-delay=100ms",
    "brix.outbox.relay.retry-backoff-base=200ms",
    "brix.outbox.relay.retry-jitter-max=50ms",
    "brix.infra.kafka.outbox.publish-timeout-ms=3000",
    "brix.query.max-deadline=4s",
    "brix.tasks.min-interval=1s"
})
@Import(SampleOperationalEndpointDeadlineEndToEndTest.SlowBeforeTheFirstStatement.class)
@EnabledIfEnvironmentVariable(named = "BRIX_P0_POSTGRES_URL", matches = ".+",
    disabledReason = "needs a throwaway PostgreSQL in BRIX_P0_POSTGRES_URL, _USER and _PASSWORD")
class SampleOperationalEndpointDeadlineEndToEndTest {

    private static final SampleInfrastructure INFRASTRUCTURE = new SampleInfrastructure();
    private static final AtomicBoolean STARTED = new AtomicBoolean();
    private static final Duration PAST_THE_DEADLINE = Duration.ofSeconds(5);
    /** How long an HTTP call's unit of work goes on before its first statement. */
    private static final AtomicReference<Duration> PAUSE_BEFORE_THE_FIRST_STATEMENT =
        new AtomicReference<>(Duration.ZERO);

    @LocalServerPort
    private int port;

    @Autowired
    private RuntimeShellBootstrap runtime;

    @Autowired
    private DataSource dataSource;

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
        if (STARTED.compareAndSet(false, true)) {
            runtime.start().readyFuture().toCompletableFuture().get(WAIT.toSeconds(), TimeUnit.SECONDS);
        }
        SampleOperationsModule.FAIL_AFTER_THE_WRITE.set(false);
        SampleOperationsModule.PAUSE_AFTER_THE_WRITE.set(Duration.ZERO);
    }

    @AfterEach
    void calm() {
        SampleOperationsModule.PAUSE_AFTER_THE_WRITE.set(Duration.ZERO);
        PAUSE_BEFORE_THE_FIRST_STATEMENT.set(Duration.ZERO);
    }

    @Test
    void aChangeAnsweredAfterTheDeadlineIs504AndARepeatGoesOnFromThere() throws Exception {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        String orderId = placedOrder();
        String key = UUID.randomUUID().toString();
        SampleOperationsModule.PAUSE_AFTER_THE_WRITE.set(PAST_THE_DEADLINE);

        // The owner committed in time; the handler answered after the deadline: 504, and no answer is kept.
        HttpResponse<String> late = adjust(orderId, key);
        assertEquals(504, late.statusCode(), late.body());
        assertEquals("endpoint.deadline_exceeded", JSON.readTree(late.body()).get("errorCode").asString());
        assertEquals(4, quantity(jdbc, orderId));
        assertEquals(1, SampleInfrastructure.count(jdbc, "SELECT COUNT(*) FROM sample_orders_endpoint_idempotency"
            + " WHERE idempotency_key = ? AND result_status IS NULL AND write_result ->> 'quantity' = '4'", key));

        // The repeat runs the handler again; the contract gives the kept result, and the owner writes nothing.
        SampleOperationsModule.PAUSE_AFTER_THE_WRITE.set(Duration.ZERO);
        int handled = SampleOperationsModule.HANDLED.get();
        HttpResponse<String> resumed = adjust(orderId, key);
        assertEquals(201, resumed.statusCode(), resumed.body());
        assertEquals("true", resumed.headers().firstValue("Idempotent-Replayed").orElse(null));
        assertEquals(4, JSON.readTree(resumed.body()).get("quantity").asInt());
        assertEquals(handled + 1, SampleOperationsModule.HANDLED.get());
        assertEquals(4, quantity(jdbc, orderId));
    }

    @Test
    void aCallThatFirstReachesTheDatabaseAfterTheDeadlineIs504AndARepeatPlacesTheOrder() throws Exception {
        String orderId = placedOrder();
        String key = UUID.randomUUID().toString();
        Map<String, Object> order = Map.of("sku", "sku-late", "quantity", 1);
        PAUSE_BEFORE_THE_FIRST_STATEMENT.set(PAST_THE_DEADLINE);

        // A read's first statement is the handler's own, a keyed write's the runtime's record of the key. Either was
        // answered 503 persistence.unavailable, as if PostgreSQL could not be reached.
        assertTimedOut(SampleInfrastructure.get(port, "/api/sample-orders/orders/" + orderId));
        assertTimedOut(SampleInfrastructure.post(port, "/api/sample-orders/orders", order, key));

        // Nothing was written, the key included, so the repeat is the first call to place the order.
        PAUSE_BEFORE_THE_FIRST_STATEMENT.set(Duration.ZERO);
        HttpResponse<String> repeated = SampleInfrastructure.post(port, "/api/sample-orders/orders", order, key);
        assertEquals(201, repeated.statusCode(), repeated.body());
        assertEquals(Optional.empty(), repeated.headers().firstValue("Idempotent-Replayed"));
        assertEquals(1, SampleInfrastructure.count(new JdbcTemplate(dataSource),
            "SELECT COUNT(*) FROM sample_orders_order WHERE sku = ?", "sku-late"));
    }

    private static void assertTimedOut(HttpResponse<String> answer) {
        assertEquals(504, answer.statusCode(), answer.body());
        assertEquals("persistence.timeout", JSON.readTree(answer.body()).get("errorCode").asString());
    }

    /** Places an order of three items as the member, and returns its id. */
    private String placedOrder() throws Exception {
        HttpResponse<String> placed = SampleInfrastructure.place(port, Map.of("sku", "sku-1", "quantity", 3));
        assertEquals(201, placed.statusCode(), placed.body());
        return JSON.readTree(placed.body()).get("orderId").asString();
    }

    private HttpResponse<String> adjust(String orderId, String key) throws Exception {
        return SampleInfrastructure.postAsOperator(port, "/api/platform/sample-orders/" + SampleHost.TENANT + "/orders/"
            + orderId + "/quantity-adjustments", Map.of("delta", 1), key);
    }

    private static int quantity(JdbcTemplate jdbc, String orderId) {
        return SampleInfrastructure.count(jdbc, "SELECT quantity FROM sample_orders_order WHERE id = ?",
            Long.valueOf(orderId));
    }

    /**
     * Makes an HTTP call's unit of work wait once it began, as a handler does that asks an outside service before it
     * first reaches the database. The relay's, the consumers' and the tasks' have no request and go on.
     */
    @TestConfiguration(proxyBeanMethods = false)
    static class SlowBeforeTheFirstStatement {

        @Bean
        TransactionExecutionListener pauseAfterTheBegin() {
            return new TransactionExecutionListener() {

                @Override
                public void afterBegin(TransactionExecution transaction, Throwable beginFailure) {
                    if (RequestContextHolder.getRequestAttributes() == null) {
                        return;
                    }
                    try {
                        TimeUnit.MILLISECONDS.sleep(PAUSE_BEFORE_THE_FIRST_STATEMENT.get().toMillis());
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(interrupted);
                    }
                }
            };
        }
    }
}
