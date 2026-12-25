/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package org.postgresql;

import java.util.function.Supplier;

/**
 * Is on a thread's stack as the database's driver is while it waits for an answer: the runtime looks for its packages
 * there. The driver itself is not on this module's class path.
 */
public final class StandInDriver {

    private StandInDriver() {
    }

    /**
     * Runs {@code statement} as if the driver did.
     *
     * @param statement what the driver does until it has its answer
     * @param <T> result type
     * @return the answer
     */
    public static <T> T executes(Supplier<T> statement) {
        return statement.get();
    }
}
