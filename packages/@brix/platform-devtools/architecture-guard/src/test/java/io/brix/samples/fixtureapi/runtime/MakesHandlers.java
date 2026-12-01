/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.samples.fixtureapi.runtime;

/** An api class that makes handlers: the plugin SPI. */
public final class MakesHandlers implements io.runtime.sdk.plugin.HandlerFactory<String> {

    @Override
    public String create(io.runtime.sdk.plugin.PluginContext context) {
        return "handler";
    }
}
