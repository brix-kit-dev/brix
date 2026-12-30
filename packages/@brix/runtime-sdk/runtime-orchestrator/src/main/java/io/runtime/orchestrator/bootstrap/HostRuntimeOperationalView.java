/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.bootstrap;

import java.util.Collection;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import io.runtime.orchestrator.operational.RuntimeMessageView;
import io.runtime.orchestrator.operational.RuntimeOperationalView;

/**
 * Read-only operational projection of Host bootstrap state.
 *
 * @author Runtime SDK Team
 * @since 3.0.10
 */
public final class HostRuntimeOperationalView implements RuntimeOperationalView {

    private final AtomicLong entryGeneration = new AtomicLong();
    private final AtomicBoolean ready = new AtomicBoolean();
    private final Set<String> requiredModuleIds;
    private final RuntimeMessageView messages;

    /**
     * Creates a Host Runtime view.
     *
     * @param requiredModuleIds required Plugin and Operational module ids
     * @param messages the view of this host's messages
     */
    public HostRuntimeOperationalView(Collection<String> requiredModuleIds, RuntimeMessageView messages) {
        this.requiredModuleIds = requiredModuleIds == null
            ? Set.of()
            : requiredModuleIds.stream()
                .filter(Objects::nonNull)
                .map(String::trim)
                .filter(value -> !value.isEmpty())
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        this.messages = Objects.requireNonNull(messages, "messages must not be null");
    }

    @Override
    public long entryGeneration() {
        return entryGeneration.get();
    }

    @Override
    public boolean ready() {
        return ready.get();
    }

    @Override
    public Set<String> requiredModuleIds() {
        return requiredModuleIds;
    }

    @Override
    public RuntimeMessageView messages() {
        return messages;
    }

    void published() {
        entryGeneration.incrementAndGet();
    }

    void ready(boolean value) {
        ready.set(value);
    }
}
