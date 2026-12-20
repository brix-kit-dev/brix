/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.event;

import io.runtime.sdk.capability.PersistenceCapabilityException;

/**
 * Tells what fails a delivery from what fails the process, and what the database says of a failure.
 *
 * <p>Whatever a handler throws fails its delivery, Errors included: a class that cannot load, a stack overflow, a
 * failed assertion. The unit of work rolls back and the transport retries or parks the event, while the thread that
 * delivers keeps going (Kafka design §14 K10). A {@link VirtualMachineError} other than {@link StackOverflowError},
 * such as running out of memory, is the process failing rather than the handler, so it is passed on and never charged
 * to the event as an attempt.</p>
 */
final class Failures {

    private Failures() {
    }

    /**
     * Throws the failure on when it is the process's, not the delivery's.
     *
     * @param failure what the delivery threw
     */
    static void rethrowFatal(Throwable failure) {
        if (failure instanceof VirtualMachineError fatal && !(failure instanceof StackOverflowError)) {
            throw fatal;
        }
    }

    /**
     * Whether the persistence adapter gave this code to the failure, or to one that caused it.
     *
     * @param failure what ended a unit of work
     * @param code the adapter's code
     * @return whether the failure carries it
     */
    static boolean carries(Throwable failure, PersistenceCapabilityException.Code code) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof PersistenceCapabilityException persistence && persistence.errorCode() == code) {
                return true;
            }
            if (cause.getCause() == cause) {
                break;
            }
        }
        return false;
    }
}
