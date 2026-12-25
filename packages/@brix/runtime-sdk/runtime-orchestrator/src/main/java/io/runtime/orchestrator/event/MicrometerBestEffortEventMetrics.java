/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.event;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * The BEST_EFFORT events' meters on Micrometer (waits and connections design §3.8). The tags are the declared event
 * type and a stable code, so their number is bounded by the manifests.
 *
 * @author Runtime SDK Team
 * @since 3.3.0
 */
public final class MicrometerBestEffortEventMetrics implements BestEffortEventMetrics {

    /** BEST_EFFORT events that were dropped, per event type and reason. */
    public static final String DROPPED = "brix.event.best_effort.dropped";
    /** How long the host has held its oldest BEST_EFFORT event, in seconds. */
    public static final String OLDEST_AGE = "brix.event.best_effort.oldest.age";

    private final Supplier<MeterRegistry> registry;
    private final AtomicReference<Supplier<Duration>> oldestAge = new AtomicReference<>();

    /**
     * Creates the meters.
     *
     * @param registry supplies the meter registry; records nothing while it supplies {@code null}
     */
    public MicrometerBestEffortEventMetrics(Supplier<MeterRegistry> registry) {
        this.registry = Objects.requireNonNull(registry, "registry must not be null");
    }

    @Override
    public void dropped(String eventType, String code) {
        MeterRegistry meters = registry.get();
        if (meters != null) {
            Counter.builder(DROPPED).description("BEST_EFFORT events the host gave up on, without a confirmation")
                .tag("type", eventType).tag("code", code).register(meters).increment();
        }
    }

    /** {@inheritDoc} The gauge reads the queue that watched last: Micrometer itself keeps what a gauge reads weakly. */
    @Override
    public void watch(Supplier<Duration> age) {
        MeterRegistry meters = registry.get();
        if (oldestAge.getAndSet(Objects.requireNonNull(age, "age must not be null")) == null && meters != null) {
            Gauge.builder(OLDEST_AGE, oldestAge, watched -> watched.get().get().toMillis() / 1000.0)
                .description("How long the host has held its oldest BEST_EFFORT event")
                .baseUnit("seconds")
                .register(meters);
        }
    }
}
