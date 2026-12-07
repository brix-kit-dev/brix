/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.runtime.sdk.capability;

/** Stand-in for the handle of a task the SDK's deprecated scheduling capability runs, under its real name. */
public interface ScheduledTaskHandle {

    /**
     * Cancels the task.
     *
     * @param mayInterruptIfRunning whether a run in progress is interrupted
     * @return whether the task was cancelled
     */
    boolean cancel(boolean mayInterruptIfRunning);
}
