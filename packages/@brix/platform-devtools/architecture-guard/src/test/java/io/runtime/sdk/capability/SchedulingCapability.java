/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.runtime.sdk.capability;

import java.time.Duration;

/** Stand-in for the SDK's deprecated scheduling capability, under its real name. */
public interface SchedulingCapability {

    /**
     * Runs a task once, after a delay.
     *
     * @param taskId the task's id
     * @param delay the delay
     * @param task the task
     * @return the task's handle
     */
    ScheduledTaskHandle scheduleOnce(String taskId, Duration delay, Runnable task);
}
