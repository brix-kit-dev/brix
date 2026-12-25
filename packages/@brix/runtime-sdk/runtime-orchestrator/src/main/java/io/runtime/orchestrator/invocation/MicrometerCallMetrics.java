/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.invocation;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * The meters of calls past their deadline, labelled by {@code module}, {@code kind} and {@code entry}:
 * <ul>
 *   <li>{@value #TAKEN_BACK}: calls whose connections were taken back, because they had not ended two seconds after their
 *   thread was told to stop;</li>
 *   <li>{@value #STUCK}: threads that are given up and not back yet. Anything above 0 for a minute is a plugin that must
 *   be repaired, and the log says where the thread is ({@code event=call.thread_stuck}).</li>
 * </ul>
 *
 * @author Runtime SDK Team
 * @since 3.4.0
 */
public final class MicrometerCallMetrics implements CallMetrics, AutoCloseable {

    /** Calls whose connections were taken back. */
    public static final String TAKEN_BACK = "brix.call.taken_back";
    /** Threads that were given up and are not back. */
    public static final String STUCK = "brix.call.threads.stuck";

    private final Supplier<MeterRegistry> registry;
    private final Map<String, AtomicInteger> stuck = new ConcurrentHashMap<>();
    private final Installation installation;

    /**
     * Creates the meters and has the runtime send its counts here until they are closed.
     *
     * @param registry supplies the meter registry; records nothing while it supplies {@code null}
     */
    public MicrometerCallMetrics(Supplier<MeterRegistry> registry) {
        this.registry = Objects.requireNonNull(registry, "registry must not be null");
        this.installation = RunningCall.measuredBy(this);
    }

    @Override
    public void takenBack(String module, String kind, String entry) {
        MeterRegistry meters = registry.get();
        if (meters != null) {
            Counter.builder(TAKEN_BACK)
                .description("Calls whose database connections were taken back after their deadline")
                .tag("module", module).tag("kind", kind).tag("entry", entry).register(meters).increment();
        }
    }

    @Override
    public void stuck(String module, String kind, String entry, int change) {
        stuck.computeIfAbsent(module + "/" + kind + "/" + entry, key -> {
            AtomicInteger count = new AtomicInteger();
            MeterRegistry meters = registry.get();
            if (meters != null) {
                Gauge.builder(STUCK, count, AtomicInteger::doubleValue)
                    .description("Threads that did not come back after their call's deadline")
                    .tag("module", module).tag("kind", kind).tag("entry", entry).register(meters);
            }
            return count;
        }).addAndGet(change);
    }

    @Override
    public void close() {
        installation.close();
    }
}
