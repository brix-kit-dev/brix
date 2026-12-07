/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.samples.fixturethreads.core;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * A plugin class that composes completion stages without {@code Async} and waits for them: allowed. The runtime
 * carries on with what a handler returns.
 */
public final class ComposesStages {

    public CompletionStage<String> handle(String input) {
        return CompletableFuture.completedFuture(input)
            .thenApply(String::trim)
            .thenCompose(trimmed -> CompletableFuture.completedFuture(trimmed + "!"))
            .whenComplete((value, failure) -> { })
            .handle((value, failure) -> failure == null ? value : "failed")
            .exceptionally(failure -> "failed");
    }

    public String await(CompletionStage<String> stage)
            throws InterruptedException, ExecutionException, TimeoutException {
        return stage.toCompletableFuture().get(1, TimeUnit.SECONDS) + stage.toCompletableFuture().join();
    }

    public CompletableFuture<Void> all(List<CompletableFuture<String>> futures) {
        return CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new));
    }

    public CompletableFuture<String> failed() {
        return CompletableFuture.failedFuture(new IllegalStateException("refused"));
    }
}
