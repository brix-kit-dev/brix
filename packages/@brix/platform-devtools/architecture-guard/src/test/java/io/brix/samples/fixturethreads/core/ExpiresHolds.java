/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.samples.fixturethreads.core;

import io.runtime.sdk.plugin.ManagedTask;
import io.runtime.sdk.plugin.TaskInvocation;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/** A task the manifest declares under {@code tasks.provides}; the runtime runs it on its trigger: allowed. */
public final class ExpiresHolds implements ManagedTask {

    @Override
    public CompletionStage<Void> execute(TaskInvocation invocation) {
        return CompletableFuture.completedFuture(null);
    }
}
