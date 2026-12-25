/*
 * Copyright 2026 Brix Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.persistence.jpa;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;

import io.infra.adapter.persistence.jpa.config.JpaPersistenceAutoConfiguration;
import io.infra.adapter.persistence.jpa.config.TenantStatementVerifierAutoConfiguration;
import io.runtime.orchestrator.outbox.CanonicalOutboxMessage;
import io.runtime.orchestrator.outbox.OutboxRelayAutoConfiguration;
import io.runtime.orchestrator.outbox.OutboxStoreRegistry;
import io.runtime.orchestrator.outbox.OutboxTransport;
import io.runtime.orchestrator.persistence.OwnerPersistenceProvider;

/**
 * A BEST_EFFORT event leaves once its unit of work has committed, and at that moment the call still holds its
 * connection. A broker that does not answer keeps neither the call's thread nor its connection (root
 * BRX-RS-RESILIENCE-001, MESSAGE-019; review of 2026-12-25, finding 8; waits and connections design §3.3, point 52a).
 *
 * <p>Wired as the host wires it: a pool of 20 connections, of which new work takes 17, and the runtime's own sender in
 * front of a transport that does not answer.</p>
 */
class BestEffortEventsHoldNoConnectionTest {

    private static final String OWNER = "test-owner";
    private static final int POOL_SIZE = 20;
    /** What the pool leaves for new work: it keeps three connections for work already begun (query design §5.8). */
    private static final int NEW_WORK = 17;

    private final ApplicationContextRunner host = new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(
            DataSourceAutoConfiguration.class,
            TenantStatementVerifierAutoConfiguration.class,
            HibernateJpaAutoConfiguration.class,
            JpaPersistenceAutoConfiguration.class,
            OutboxRelayAutoConfiguration.class))
        .withPropertyValues(
            "spring.datasource.url=jdbc:h2:mem:best-effort-" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
            "spring.datasource.hikari.maximum-pool-size=" + POOL_SIZE,
            "spring.jpa.hibernate.ddl-auto=create-drop",
            "brix.outbox.relay.enabled=true",
            "brix.outbox.relay.owner=test-host",
            "brix.outbox.relay.transport=in-process")
        .withBean(OutboxStoreRegistry.class, () -> Map::of);

    @Test
    void callsThatPublishedOneEndAndGiveTheirConnectionsBackWhileTheBrokerDoesNotAnswer() {
        SilentBroker broker = new SilentBroker();
        host.withBean(OutboxTransport.class, () -> broker).run(context -> {
            assertNull(context.getStartupFailure());
            OwnerPersistenceProvider owners = context.getBean(OwnerPersistenceProvider.class);
            JdbcTemplate jdbc = new JdbcTemplate(context.getBean(DataSource.class));
            CyclicBarrier allHoldOne = new CyclicBarrier(NEW_WORK);
            ExecutorService calls = Executors.newFixedThreadPool(NEW_WORK);
            try {
                List<Future<Integer>> published = new ArrayList<>();
                for (int call = 0; call < NEW_WORK; call++) {
                    published.add(calls.submit(() -> owners.readWrite(OWNER, Duration.ofSeconds(30), () -> {
                        Integer one = jdbc.queryForObject("SELECT 1", Integer.class);
                        gather(allHoldOne);
                        owners.eventBusFor(OWNER).orElseThrow()
                            .publishIntegration(new PayloadHostSettingsTest.ChargeNoticedEvent());
                        return one;
                    })));
                }
                // They have committed: each has either ended or waits for the broker.
                awaitTrue(() -> broker.asked() == NEW_WORK || published.stream().allMatch(Future::isDone));

                assertEquals(1, owners.readOnly(OWNER, Duration.ofSeconds(3),
                    () -> jdbc.queryForObject("SELECT 1", Integer.class)), "another call reads meanwhile");
                for (Future<Integer> call : published) {
                    assertEquals(1, call.get(10, TimeUnit.SECONDS), "a call that published one ends meanwhile");
                }
                assertEquals(List.of(), broker.taken(), "the broker has not answered yet");
            } finally {
                broker.answer();
                calls.shutdown();
            }
            awaitTrue(() -> broker.taken().size() == NEW_WORK);
        });
    }

    /** A broker that answers nothing until it is told to, and then takes everything. */
    private static final class SilentBroker implements OutboxTransport {

        private final CountDownLatch answers = new CountDownLatch(1);
        private final AtomicInteger asked = new AtomicInteger();
        private final List<String> taken = new CopyOnWriteArrayList<>();

        @Override
        public void publish(CanonicalOutboxMessage message) {
            asked.incrementAndGet();
            try {
                answers.await();
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted while the broker did not answer", stopped);
            }
            taken.add(message.eventId());
        }

        int asked() {
            return asked.get();
        }

        List<String> taken() {
            return List.copyOf(taken);
        }

        void answer() {
            answers.countDown();
        }
    }

    private static void gather(CyclicBarrier barrier) {
        try {
            barrier.await(10, TimeUnit.SECONDS);
        } catch (Exception notAll) {
            throw new IllegalStateException("not every call holds a connection", notAll);
        }
    }

    private static void awaitTrue(Callable<Boolean> condition) throws Exception {
        long end = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        while (!condition.call()) {
            assertTrue(System.nanoTime() < end, "not reached in 20 s");
            Thread.sleep(5);
        }
    }
}
