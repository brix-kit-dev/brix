/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.bootstrap;

import java.util.Objects;
import java.util.function.Supplier;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * The modules' meter, labelled by {@code module}: {@value #LOADED} is 1 for a module the host runs, and 0 for an
 * optional one it left out when it started.
 *
 * @author Runtime SDK Team
 * @since 3.4.0
 */
public final class MicrometerModuleMetrics implements ModuleMetrics {

    /** Whether the host runs the module. */
    public static final String LOADED = "brix.module.loaded";

    private final Supplier<MeterRegistry> registry;

    /**
     * Creates the meter.
     *
     * @param registry supplies the meter registry; records nothing while it supplies {@code null}
     */
    public MicrometerModuleMetrics(Supplier<MeterRegistry> registry) {
        this.registry = Objects.requireNonNull(registry, "registry must not be null");
    }

    @Override
    public void hostStarted(String moduleId, boolean loaded) {
        MeterRegistry meters = registry.get();
        if (meters != null) {
            Gauge.builder(LOADED, () -> loaded ? 1 : 0)
                .description("1 for a module the host runs, 0 for an optional one it left out when it started")
                .tag("module", moduleId).register(meters);
        }
    }
}
