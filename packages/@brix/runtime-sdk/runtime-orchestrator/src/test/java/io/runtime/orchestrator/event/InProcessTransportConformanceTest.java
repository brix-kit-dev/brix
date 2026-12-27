/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.event;

import java.time.Clock;
import java.time.Duration;
import java.util.List;

import io.runtime.orchestrator.event.conformance.ConformanceWorld;
import io.runtime.orchestrator.event.conformance.EventTransportConformance;
import io.runtime.orchestrator.outbox.CanonicalOutboxMessage;
import io.runtime.orchestrator.outbox.OutboxRelay;
import io.runtime.orchestrator.outbox.OutboxRelayManagedResource;
import io.runtime.orchestrator.outbox.OutboxRelayMetrics;
import io.runtime.orchestrator.outbox.OutboxTransport;

/**
 * The in-process transport passes the transport conformance suite (Kafka design §4.6): the relay hands each
 * claimed event to the delivery core, which parks it in the outbox when it cannot be delivered.
 */
class InProcessTransportConformanceTest extends EventTransportConformance {

    @Override
    protected Harness harness(ConformanceWorld world) {
        return new Harness() {

            private OutboxRelayManagedResource loop;
            private OutboxRelayManagedResource second;

            @Override
            public void start() {
                OutboxRelay relay = new OutboxRelay("conformance", world.outbox(),
                    new InProcessEventTransport(world.newDelivery()), world.policy(), Clock.systemUTC(),
                    OutboxRelayMetrics.NOOP, world.tracing());
                loop = new OutboxRelayManagedResource(relay, Duration.ofMillis(20), "conformance-relay");
                loop.start();
            }

            @Override
            public void stop() {
                if (loop != null) {
                    loop.stop();
                    loop = null;
                }
                if (second != null) {
                    second.stop();
                    second = null;
                }
            }

            @Override
            public void startAnotherRelay() {
                OutboxRelay relay = new OutboxRelay("conformance", world.outbox(),
                    new InProcessEventTransport(world.newDelivery()), world.policy(), Clock.systemUTC(),
                    OutboxRelayMetrics.NOOP, world.tracing());
                second = new OutboxRelayManagedResource(relay, Duration.ofMillis(20), "conformance-relay-2");
                second.start();
            }

            @Override
            public void reachable(boolean reachable) {
                // In process, the transport can deliver once the plugins have started.
                world.pluginsStarted(reachable);
            }

            @Override
            public List<Parked> parked() {
                return world.outbox().listParked(100).stream()
                    .map(message -> new Parked(message.eventId(), message.errorCode()))
                    .toList();
            }

            @Override
            public boolean replay(String eventId) {
                return world.outboxEndpoint().replay(eventId, "conformance replay", AUTHENTICATED)
                    .getStatus() == 200;
            }

            @Override
            public boolean discard(String eventId) {
                return world.outboxEndpoint().discard(eventId, "conformance discard", AUTHENTICATED)
                    .getStatus() == 200;
            }

            @Override
            public ConformanceWorld world() {
                return world;
            }

            @Override
            public OutboxTransport delivering() {
                return new InProcessEventTransport(world.newDelivery());
            }

            @Override
            public void sendAtOnce(CanonicalOutboxMessage message, int copies) {
                OutboxTransport transport = delivering();
                atOnce(copies, () -> transport.publish(message));
            }

            @Override
            public void close() {
                stop();
            }
        };
    }
}
