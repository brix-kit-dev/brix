/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.invocation;

/**
 * Tells what fails the plugin code that was called from what fails the process.
 *
 * <p>Whatever a plugin throws is its own failure, Errors included: a class that its artifact lacks, a stack overflow, a
 * failed assertion, the {@link InternalError} with which the JDK says that it finds no font. So is a checked exception
 * that it does not declare: Kotlin and Lombok throw them past the compiler, so whoever calls a plugin catches
 * {@link Throwable}. Only running out of memory is the process failing, so it is passed on and never charged to the
 * plugin or to its message (Kafka design §14 K10).</p>
 */
public final class FatalErrors {

    private FatalErrors() {
    }

    /**
     * Whether the process fails, and not the code that was called.
     *
     * @param failure what was thrown
     * @return whether it is the process's failure
     */
    public static boolean isFatal(Throwable failure) {
        return failure instanceof OutOfMemoryError;
    }

    /**
     * Throws the failure on when it is the process's.
     *
     * @param failure what was thrown
     */
    public static void rethrow(Throwable failure) {
        if (failure instanceof OutOfMemoryError outOfMemory) {
            throw outOfMemory;
        }
    }
}
