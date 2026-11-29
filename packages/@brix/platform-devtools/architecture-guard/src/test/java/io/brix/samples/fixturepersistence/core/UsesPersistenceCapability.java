/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.samples.fixturepersistence.core;

import io.runtime.sdk.capability.PersistenceCapability;

/** A plugin class that reaches its data through PersistenceCapability: allowed (root A-13). */
public final class UsesPersistenceCapability {

    private final PersistenceCapability persistence;

    /**
     * Keeps the capability the runtime hands the plugin.
     *
     * @param persistence the capability
     */
    public UsesPersistenceCapability(PersistenceCapability persistence) {
        this.persistence = persistence;
    }

    /**
     * Takes a repository inside the unit of work.
     *
     * @param type the repository interface
     * @param <R> the repository type
     * @return the repository
     */
    public <R> R repository(Class<R> type) {
        return persistence.unitOfWork().required(() -> persistence.repository(type));
    }
}
