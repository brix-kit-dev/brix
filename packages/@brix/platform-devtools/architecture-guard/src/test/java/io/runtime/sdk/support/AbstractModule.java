/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.runtime.sdk.support;

import io.runtime.sdk.capability.SchedulingCapability;
import java.util.Optional;

/** Stand-in for the SDK's old module base class, under its real name. */
public abstract class AbstractModule {

    /**
     * The deprecated scheduling capability, if the module's context has one.
     *
     * @return the capability
     */
    protected Optional<SchedulingCapability> getScheduling() {
        return Optional.empty();
    }
}
