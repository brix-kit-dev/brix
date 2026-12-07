/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.runtime.sdk.plugin;

/**
 * Stand-in for one run of a managed task, under its real name.
 *
 * @param taskId the task's id
 */
public record TaskInvocation(String taskId) {
}
