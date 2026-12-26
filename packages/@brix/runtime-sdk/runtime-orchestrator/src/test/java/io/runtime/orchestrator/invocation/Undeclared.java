/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.invocation;

/**
 * Throws what a plugin's method does not declare, as Kotlin does and Lombok's {@code @SneakyThrows}.
 */
public final class Undeclared {

    private Undeclared() {
    }

    /**
     * Throws the failure, whatever it is.
     *
     * @param failure what to throw
     */
    public static void raise(Throwable failure) {
        Undeclared.<RuntimeException>unseen(failure);
    }

    @SuppressWarnings("unchecked")
    private static <E extends Throwable> void unseen(Throwable failure) throws E {
        throw (E) failure;
    }
}
