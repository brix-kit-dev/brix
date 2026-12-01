/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.samples.fixtureapi.runtime;

/** An api class with an old event handler method. */
public final class HandlesEvents {

    /**
     * Handles an event.
     *
     * @param event the event
     */
    @io.runtime.sdk.annotation.EventHandler
    public void on(Object event) {
    }
}
