/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.invocation;

/**
 * What a {@link LentConnection} says of itself to the call it is lent to, on the call's own thread.
 *
 * @author Runtime SDK Team
 * @since 3.4.0
 */
public interface Loan {

    /** A connection that is not lent to any call, such as the relay's: it commits when it wants to. */
    Loan OUTSIDE_ANY_CALL = new Loan() {

        @Override
        public boolean commits() {
            return true;
        }

        @Override
        public void committed(boolean succeeded) {
            // Nobody watches it.
        }

        @Override
        public void returned() {
            // Nobody takes it back.
        }
    };

    /**
     * Asks to commit. A commit under way is neither interrupted nor cancelled: the database may have made it durable
     * already.
     *
     * @return {@code false} when the call's time is up: the transaction must roll back
     */
    boolean commits();

    /**
     * The commit ended.
     *
     * @param succeeded whether the database said so
     */
    void committed(boolean succeeded);

    /** The connection goes back to the pool. */
    void returned();
}
