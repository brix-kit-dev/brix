/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.bootstrap;

/**
 * Tells the operator which modules the host started with: an optional one that could not start is left out, and
 * nobody would notice otherwise (root BRX-RS-HOST-008; standard-link plan D301).
 *
 * @author Runtime SDK Team
 * @since 3.4.0
 */
@FunctionalInterface
public interface ModuleMetrics {

    /** Records nothing. */
    ModuleMetrics NOOP = (moduleId, loaded) -> {
    };

    /**
     * The host has started.
     *
     * @param moduleId the plugin or platform operational module
     * @param loaded whether it runs; {@code false} for an optional one that was left out
     */
    void hostStarted(String moduleId, boolean loaded);
}
