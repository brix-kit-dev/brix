/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 */
package io.runtime.orchestrator.outbox;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;

import io.runtime.orchestrator.tracing.MessageTracing;

/**
 * Runs one relay per owner outbox, all sending through the same transport (root BRX-RS-MESSAGE-023,
 * MESSAGE-024; P4 design D12).
 *
 * <p>The stores and the transport are resolved when the group starts, after every bean exists, so the
 * order in which the auto-configurations register them does not matter. A host that enables the
 * relay without a store registry or a transport fails to start rather than relaying nothing.</p>
 */
public final class OutboxRelayGroup implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelayGroup.class);

    private final OutboxRelayProperties properties;
    private final OutboxRelayPolicy policy;
    private final Supplier<OutboxStoreRegistry> registry;
    private final Supplier<OutboxTransport> transport;
    private final OutboxRelayMetricsFactory metrics;
    private final MessageTracing tracing;
    private final List<OutboxRelayManagedResource> loops = new ArrayList<>();
    private OutboxTransport sender;
    private volatile boolean running;

    /**
     * Creates the group.
     *
     * @param properties relay settings
     * @param policy batch, attempt and lease policy shared by every relay
     * @param registry supplies the owner outboxes; may supply {@code null}
     * @param transport supplies the transport; may supply {@code null}
     * @param metrics creates the metrics of each outbox's relay
     */
    public OutboxRelayGroup(
            OutboxRelayProperties properties,
            OutboxRelayPolicy policy,
            Supplier<OutboxStoreRegistry> registry,
            Supplier<OutboxTransport> transport,
            OutboxRelayMetricsFactory metrics) {
        this(properties, policy, registry, transport, metrics, MessageTracing.NOOP);
    }

    /**
     * Creates the group, whose relays send each message in its PRODUCER span.
     *
     * @param properties relay settings
     * @param policy batch, attempt and lease policy shared by every relay
     * @param registry supplies the owner outboxes; may supply {@code null}
     * @param transport supplies the transport; may supply {@code null}
     * @param metrics creates the metrics of each outbox's relay
     * @param tracing the spans of the sent messages
     */
    public OutboxRelayGroup(
            OutboxRelayProperties properties,
            OutboxRelayPolicy policy,
            Supplier<OutboxStoreRegistry> registry,
            Supplier<OutboxTransport> transport,
            OutboxRelayMetricsFactory metrics,
            MessageTracing tracing) {
        this.properties = Objects.requireNonNull(properties, "properties must not be null");
        this.policy = Objects.requireNonNull(policy, "policy must not be null");
        this.registry = Objects.requireNonNull(registry, "registry must not be null");
        this.transport = Objects.requireNonNull(transport, "transport must not be null");
        this.metrics = Objects.requireNonNull(metrics, "metrics must not be null");
        this.tracing = Objects.requireNonNull(tracing, "tracing must not be null");
    }

    @Override
    public synchronized void start() {
        if (running) {
            return;
        }
        String owner = properties.getOwner();
        if (owner == null || owner.isBlank()) {
            throw new IllegalStateException("brix.outbox.relay.owner must be configured when the relay is enabled");
        }
        OutboxStoreRegistry stores = registry.get();
        if (stores == null) {
            throw new IllegalStateException("The outbox relay is enabled but no outbox store registry exists;"
                + " enable brix.outbox.relay.persistence");
        }
        OutboxTransport chosen = transport.get();
        if (chosen == null) {
            if (OutboxRelayAutoConfiguration.IN_PROCESS.equals(properties.getTransport())) {
                throw new IllegalStateException("brix.outbox.relay.transport=in-process: the in-process transport is a"
                    + " test double for automated tests and no host has it (standard-link plan D250); a host uses kafka");
            }
            throw new IllegalStateException("The outbox relay is enabled but transport '" + properties.getTransport()
                + "' is not available; a host uses kafka, from infra-adapter-kafka-core");
        }
        for (Map.Entry<String, OutboxMessageStore> store : stores.stores().entrySet()) {
            OutboxRelay relay = new OutboxRelay(owner, store.getValue(), chosen, policy, Clock.systemUTC(),
                metrics.forOutbox(store.getKey()), tracing);
            OutboxRelayManagedResource loop = new OutboxRelayManagedResource(relay, properties.getPollDelay(),
                "brix-outbox-relay-" + store.getKey());
            loop.start();
            loops.add(loop);
        }
        sender = chosen;
        running = true;
        log.info("event=outbox.relay_started outboxes={} transport={}", stores.stores().keySet(), properties.getTransport());
    }

    @Override
    public synchronized void stop() {
        if (!running) {
            return;
        }
        // Deliveries still running see their cancellation signal before the loops wait for them.
        sender.stop();
        loops.forEach(OutboxRelayManagedResource::stop);
        loops.clear();
        sender = null;
        running = false;
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    /**
     * Whether every relay is running and its last polling pass succeeded.
     *
     * @return readiness
     */
    public boolean isReady() {
        return running && loops.stream().allMatch(OutboxRelayManagedResource::isReady);
    }
}
