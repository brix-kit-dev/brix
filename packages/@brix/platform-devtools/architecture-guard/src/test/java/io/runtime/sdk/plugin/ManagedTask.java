/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.runtime.sdk.plugin;

import java.util.concurrent.CompletionStage;

/** Stand-in for the SDK's managed task, under its real name: a task the manifest declares and the runtime runs. */
public interface ManagedTask {

    /**
     * Executes one run.
     *
     * @param invocation the run
     * @return completes when the run has finished
     */
    CompletionStage<Void> execute(TaskInvocation invocation);
}
