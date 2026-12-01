/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.runtime.sdk.plugin;

/** Stand-in for the SDK's plugin context, under its real name: where a handler factory gets its capabilities. */
public interface PluginContext {

    /**
     * A required capability.
     *
     * @param capability the capability's type
     * @param <T> the capability
     * @return the capability
     */
    <T> T require(Class<T> capability);
}
