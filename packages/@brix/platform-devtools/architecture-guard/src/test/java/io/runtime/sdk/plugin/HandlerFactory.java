/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.runtime.sdk.plugin;

/**
 * Stand-in for the SDK's handler factory, under its real name.
 *
 * @param <H> the handler
 */
@FunctionalInterface
public interface HandlerFactory<H> {

    /**
     * Makes the handler.
     *
     * @param context the plugin's context
     * @return the handler
     */
    H create(PluginContext context);
}
