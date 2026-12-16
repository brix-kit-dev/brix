/*
 * Copyright 2026 Brix Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.infra.adapter.persistence.jpa;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import io.runtime.sdk.capability.CommandReceipt;

/**
 * The durable receipt of a command that was sent inside a unit of work (root BRX-RS-MESSAGE-012). It completes after the
 * commit, on the thread that runs the unit of work, so before then that thread cannot wait for it: it would wait for
 * itself, with its connection and every row it has locked, until its deadline, or without end in {@link #join()}. That
 * wait is refused at once (standard-link plan queue item 43, D279), for the receipt and for the stages made with its
 * own methods, such as a handler's result, which the runtime waits for before it commits. Any other thread may wait, and
 * so may this one once the unit of work has ended.
 *
 * <p>A future that only contains the receipt does not come from here, so a wait for it is not refused: one from
 * {@link #minimalCompletionStage()}, which makes a plain future of its own, one of {@link CompletableFuture#allOf} or
 * {@link CompletableFuture#anyOf}, a chain that starts from another stage, or a future that the plugin completes
 * itself. The runtime waits for such a result until the deadline.</p>
 *
 * @param <T> the receipt, or what a stage made from it holds
 */
final class PendingReceipt<T> extends CompletableFuture<T> {

    private final Thread sender;
    private final CompletableFuture<?> receipt;

    private PendingReceipt(Thread sender, CompletableFuture<?> receipt) {
        this.sender = sender;
        this.receipt = receipt == null ? this : receipt;
    }

    /** The receipt of a command that the current thread sends. */
    static CompletableFuture<CommandReceipt> ofThisThread() {
        return new PendingReceipt<>(Thread.currentThread(), null);
    }

    @Override
    public <U> CompletableFuture<U> newIncompleteFuture() {
        return new PendingReceipt<>(sender, receipt);
    }

    @Override
    public T get() throws InterruptedException, ExecutionException {
        refuseToWaitForItself();
        return super.get();
    }

    @Override
    public T get(long timeout, TimeUnit unit) throws InterruptedException, ExecutionException, TimeoutException {
        refuseToWaitForItself();
        return super.get(timeout, unit);
    }

    @Override
    public T join() {
        refuseToWaitForItself();
        return super.join();
    }

    private void refuseToWaitForItself() {
        if (!isDone() && !receipt.isDone() && Thread.currentThread() == sender) {
            throw new IllegalStateException("a command's durable receipt completes only after the unit of work that sent "
                + "it commits, so that unit of work cannot wait for it: answer without the receipt, and read the "
                + "command's status later if you need it");
        }
    }
}
