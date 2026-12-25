/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.invocation;

/**
 * Counts the calls that ran past their deadline (waits and connections design §2 and §3.8). A call is named by the
 * module whose code it runs, by its kind, such as {@code http} or {@code query}, and by its entry, such as an endpoint's
 * id or a query's type.
 *
 * @author Runtime SDK Team
 * @since 3.4.0
 */
public interface CallMetrics {

    /** Counts nothing. */
    CallMetrics NOOP = new CallMetrics() {
    };

    /**
     * A call had not ended two seconds after its thread was told to stop, so its connections were taken back.
     *
     * @param module the module
     * @param kind the kind of call
     * @param entry the entry
     */
    default void takenBack(String module, String kind, String entry) {
    }

    /**
     * A thread was given up, or is back after all.
     *
     * @param module the module
     * @param kind the kind of call
     * @param entry the entry
     * @param change 1 for a thread that does not come back, -1 for one that did
     */
    default void stuck(String module, String kind, String entry, int change) {
    }

    /** Ends the counting. */
    @FunctionalInterface
    interface Installation extends AutoCloseable {

        @Override
        void close();
    }
}
