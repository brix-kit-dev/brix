/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.architecture.guard.testfixtures.legacybus;

import io.runtime.sdk.context.RuntimeContext;

/** Calls {@code RuntimeContext.getEventBus()} and is not listed. */
public class LegacyBusCaller {

    Object bus(RuntimeContext context) {
        return context.getEventBus();
    }
}
