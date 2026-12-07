/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.samples.fixturethreads.server;

import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** A plugin class that schedules work on a pool of its own, past the runtime's quotas and stop: forbidden (A-24). */
public final class StartsItsOwnPool {

    public Object schedule(Runnable work) {
        return Executors.newSingleThreadScheduledExecutor().schedule(work, 1, TimeUnit.SECONDS);
    }
}
