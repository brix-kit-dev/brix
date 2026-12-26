/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.invocation;

import java.util.Objects;
import java.util.stream.Stream;

/**
 * What a failure came from.
 *
 * <p>A plugin or a library can build exceptions that are each other's cause: Java refuses only one that is its own.
 * Whoever then follows the causes to their end never gets there, and as the thread neither waits nor looks at its
 * interrupt, no deadline ends it. So the runtime and its adapters follow them here.</p>
 */
public final class Causes {

    /** More than any failure has whose causes come to an end. */
    private static final int MOST = 32;

    private Causes() {
    }

    /**
     * Returns the failure and then its causes, each before its own; at most 32, so that causes in a loop end too.
     *
     * @param failure what was thrown, or {@code null} for nothing
     * @return the failure first
     */
    public static Stream<Throwable> of(Throwable failure) {
        return Stream.iterate(failure, Objects::nonNull, Throwable::getCause).limit(MOST);
    }

    /**
     * Returns what a failure came from in the end, such as the right that a broker does not give.
     *
     * @param failure what was thrown
     * @return the last of its causes; the failure itself when it has none
     */
    public static Throwable last(Throwable failure) {
        return of(failure).reduce(failure, (earlier, later) -> later);
    }
}
