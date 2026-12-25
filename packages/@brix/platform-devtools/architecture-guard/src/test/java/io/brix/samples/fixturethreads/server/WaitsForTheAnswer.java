/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.samples.fixturethreads.server;

import java.util.concurrent.CompletionStage;

/** A plugin class that waits for an answer however long it takes, instead of returning the stage: forbidden. */
public final class WaitsForTheAnswer {

    public String answer(CompletionStage<String> stage) {
        return stage.toCompletableFuture().join();
    }
}
