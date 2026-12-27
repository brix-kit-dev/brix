/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.event;

import java.util.Optional;

import io.runtime.orchestrator.invocation.Causes;
import io.runtime.sdk.capability.PersistenceCapabilityException;

/**
 * Tells what the database says of a failure. A plugin may throw an error of its own for a persistence failure and keep
 * that as the cause (standard-link plan §11.1, item 17 of the 22, D413), so the causes count too.
 */
public final class Failures {

    private Failures() {
    }

    /**
     * Whether the persistence adapter gave this code to the failure, or to one that caused it.
     *
     * @param failure what ended a unit of work
     * @param code the adapter's code
     * @return whether the failure carries it
     */
    public static boolean carries(Throwable failure, PersistenceCapabilityException.Code code) {
        return Causes.of(failure).anyMatch(
            cause -> cause instanceof PersistenceCapabilityException persistence && persistence.errorCode() == code);
    }

    /**
     * The first persistence failure among a failure and its causes.
     *
     * @param failure what ended a unit of work
     * @return the persistence failure, if there is one
     */
    public static Optional<PersistenceCapabilityException> persistence(Throwable failure) {
        return Causes.of(failure).filter(PersistenceCapabilityException.class::isInstance)
            .map(PersistenceCapabilityException.class::cast).findFirst();
    }
}
