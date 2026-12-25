/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.event;

import java.time.Duration;
import java.util.function.Supplier;

/**
 * Meters of the BEST_EFFORT events (waits and connections design §3.8).
 *
 * @author Runtime SDK Team
 * @since 3.3.0
 */
@FunctionalInterface
public interface BestEffortEventMetrics {

    /** Records nothing. */
    BestEffortEventMetrics NOOP = (eventType, code) -> {
    };

    /**
     * Records an event that was dropped: the host has no confirmation of it, and nobody sends it again.
     *
     * @param eventType the event's type
     * @param code why: a code of {@link QueuedBestEffortSender}, or the transport's own
     */
    void dropped(String eventType, String code);

    /**
     * Watches how long the host has held its oldest event. That is minutes at most while the queue works, whatever the
     * broker does, so an age that goes on growing shows a queue that has stopped.
     *
     * @param oldestAge asked at each reading; zero while the host holds no event
     */
    default void watch(Supplier<Duration> oldestAge) {
    }
}
