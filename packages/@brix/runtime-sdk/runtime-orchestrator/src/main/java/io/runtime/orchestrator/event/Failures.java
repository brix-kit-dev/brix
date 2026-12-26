/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.event;

import io.runtime.orchestrator.invocation.Causes;
import io.runtime.sdk.capability.PersistenceCapabilityException;

/**
 * Tells what the database says of a failure.
 */
final class Failures {

    private Failures() {
    }

    /**
     * Whether the persistence adapter gave this code to the failure, or to one that caused it.
     *
     * @param failure what ended a unit of work
     * @param code the adapter's code
     * @return whether the failure carries it
     */
    static boolean carries(Throwable failure, PersistenceCapabilityException.Code code) {
        return Causes.of(failure).anyMatch(
            cause -> cause instanceof PersistenceCapabilityException persistence && persistence.errorCode() == code);
    }
}
