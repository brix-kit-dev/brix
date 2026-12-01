/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.runtime.sdk.capability;

/** Stand-in for the SDK's persistence failure, a value type of the capability package, under its real name. */
public class PersistenceCapabilityException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the failure.
     *
     * @param message what failed
     */
    public PersistenceCapabilityException(String message) {
        super(message);
    }
}
