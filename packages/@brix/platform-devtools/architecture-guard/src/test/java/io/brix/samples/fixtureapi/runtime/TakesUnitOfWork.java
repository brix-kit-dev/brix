/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.samples.fixtureapi.runtime;

/** An api interface that takes a capability's handle. */
public interface TakesUnitOfWork {

    /**
     * Works in a unit of work.
     *
     * @param unitOfWork the handle
     */
    void work(io.runtime.sdk.capability.UnitOfWork unitOfWork);
}
