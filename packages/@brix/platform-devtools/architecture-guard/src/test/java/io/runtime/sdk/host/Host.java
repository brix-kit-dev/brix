/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.runtime.sdk.host;

import io.runtime.sdk.capability.SchedulingCapability;
import java.util.Optional;

/** Stand-in for the SDK's host, under its real name: it hands out the deprecated scheduling capability. */
public interface Host {

    /**
     * The deprecated scheduling capability, if the host has one.
     *
     * @return the capability
     */
    default Optional<SchedulingCapability> getScheduling() {
        return Optional.empty();
    }
}
