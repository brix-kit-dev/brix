/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.invocation;

/**
 * A call got no database connection because its endpoint or its plugin had as many as it may, or because too many requests
 * of the host waited for one already (root BRX-RS-RESILIENCE-003; waits and connections design §3.4, D389). The
 * persistence adapter gives it as the cause of the failure that the call sees. The database was not asked, so nobody else
 * has failed: neither the owner whose data the call was after, nor the provider of the query in which it wanted them.
 *
 * @author Runtime SDK Team
 * @since 3.3.0
 */
public final class ConnectionQuotaException extends Exception {

    private static final long serialVersionUID = 1L;

    private final transient RunningCall.Entry entry;
    private final String limited;
    private final int limit;

    /**
     * Creates the refusal of one connection.
     *
     * @param message says what there was too much of
     * @param entry what asked for the connection
     * @param limited whose limit it was, as the log names it
     * @param limit the limit
     */
    public ConnectionQuotaException(String message, RunningCall.Entry entry, String limited, int limit) {
        super(message, null, false, false);
        this.entry = entry;
        this.limited = limited;
        this.limit = limit;
    }

    /**
     * Returns whether {@code failure} goes back to a connection that was refused for this reason.
     *
     * @param failure what a call failed with
     * @return {@code true} when this is among its causes
     */
    public static boolean caused(Throwable failure) {
        Throwable cause = failure;
        while (cause != null && !(cause instanceof ConnectionQuotaException)) {
            cause = cause.getCause() == cause ? null : cause.getCause();
        }
        return cause != null;
    }

    /**
     * What asked for the connection.
     *
     * @return the endpoint, event, command or task
     */
    public RunningCall.Entry entry() {
        return entry;
    }

    /**
     * Whose limit it was.
     *
     * @return {@code endpoint}, {@code messages-and-tasks}, {@code plugin} or {@code host}
     */
    public String limited() {
        return limited;
    }

    /**
     * The limit.
     *
     * @return how many connections, or how many requests that wait when it is the host's
     */
    public int limit() {
        return limit;
    }
}
