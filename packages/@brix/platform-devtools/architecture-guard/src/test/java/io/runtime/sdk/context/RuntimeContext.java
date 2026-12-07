/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.runtime.sdk.context;

import io.runtime.sdk.capability.SchedulingCapability;
import java.util.Optional;

/** Stand-in for the SDK's runtime context, under its real name: the guard does not depend on the SDK. */
public interface RuntimeContext {

    Object getEventBus();

    /**
     * The deprecated scheduling capability, if the runtime has one.
     *
     * @return the capability
     */
    default Optional<SchedulingCapability> getScheduling() {
        return Optional.empty();
    }
}
