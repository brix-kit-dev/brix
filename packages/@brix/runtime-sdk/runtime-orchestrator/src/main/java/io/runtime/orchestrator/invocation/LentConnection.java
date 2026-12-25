/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.invocation;

/**
 * A database connection that the persistence adapter lends to a call, as the runtime sees it when the call does not end
 * in its time (waits and connections design §2).
 *
 * <p>Giving it back and taking it back compete for one state, and the first one wins: a connection that is back in the
 * pool may be somebody else's already, and one that was taken back commits nothing more and does not go back to the pool.
 * So the runtime cancels a statement only on a connection it has taken.</p>
 *
 * @author Runtime SDK Team
 * @since 3.4.0
 */
public interface LentConnection {

    /**
     * Takes the connection back, unless it went back to the pool before. Does not wait.
     *
     * @return whether it is taken
     */
    boolean takeBack();

    /**
     * Asks the database to end the statement that runs on the connection, which was taken. Waits for the database as long
     * as its driver does.
     */
    void cancelStatement();

    /** Ends the connection, which was taken, and gives back what it held of the pool. */
    void end();
}
