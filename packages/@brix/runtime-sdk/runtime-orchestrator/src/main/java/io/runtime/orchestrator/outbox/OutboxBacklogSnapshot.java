/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.outbox;

import java.time.Duration;

/**
 * Low-cardinality backlog view used by L2B readiness, metrics and the operational message view.
 *
 * @param pendingCount messages that wait for their turn or their next try
 * @param inFlightCount messages a relay has claimed and not finished
 * @param parkedCount messages that could not be sent
 * @param oldestPendingAge the age of the oldest message that is pending; zero when none is
 * @param oldestWaitingAge the age of the oldest message that is not at the broker yet, also while a relay has it; zero when
 *     none waits
 * @author Runtime SDK Team
 * @since 3.0.10
 */
public record OutboxBacklogSnapshot(long pendingCount, long inFlightCount, long parkedCount, Duration oldestPendingAge,
        Duration oldestWaitingAge) {

    /**
     * Creates a backlog snapshot.
     */
    public OutboxBacklogSnapshot {
        if (pendingCount < 0 || inFlightCount < 0 || parkedCount < 0) {
            throw new IllegalArgumentException("backlog counts must be >= 0");
        }
        oldestPendingAge = age(oldestPendingAge);
        oldestWaitingAge = age(oldestWaitingAge);
    }

    /** The clock of the host that wrote the message may be ahead of this one's. */
    private static Duration age(Duration age) {
        return age == null || age.isNegative() ? Duration.ZERO : age;
    }
}
