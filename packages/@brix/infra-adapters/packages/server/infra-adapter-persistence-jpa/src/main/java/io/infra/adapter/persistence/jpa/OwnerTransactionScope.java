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

import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import io.runtime.orchestrator.invocation.RunningCall;

/**
 * Records which data owner the current physical transaction belongs to.
 *
 * <p>The scope is bound as a transaction resource and registered as a synchronization, so Spring
 * unbinds it when the transaction is suspended by another owner's unit of work and binds it again on
 * resume. Once the transaction starts completing, the scope can no longer be joined: work started from
 * a commit callback runs in a new transaction instead of a finished one.</p>
 *
 * <p>The scope also answers Spring's flush callback by writing the owner's pending changes to the database, so
 * that work hooked to the moment before the commit, as the notification capability's sending is, runs after every
 * write of the unit of work (root BRX-RS-ERROR-017 item 1, RFC-012).</p>
 *
 * <p>The scope keeps the transaction's deadline, so a failure of work that joined the transaction is judged against
 * the time the transaction has (standard-link plan queue item 41, D272), and for which call it runs, which its connection
 * is lent to (waits and connections design §2).</p>
 */
final class OwnerTransactionScope implements TransactionSynchronization {

    private static final Object RESOURCE_KEY = new Object();

    private final String ownerId;
    private final boolean transactionReadOnly;
    private final TransactionStatus status;
    private final TenantScopeState tenancy;
    private final long deadline;
    private final Runnable flush;
    private final RunningCall.Borrower borrower = RunningCall.borrower();
    private int readOnlySections;
    private RuntimeException refusal;
    private boolean completing;

    private OwnerTransactionScope(String ownerId, boolean transactionReadOnly, TransactionStatus status,
            TenantScopeState tenancy, long deadline, Runnable flush) {
        this.ownerId = ownerId;
        this.transactionReadOnly = transactionReadOnly;
        this.status = status;
        this.tenancy = tenancy;
        this.deadline = deadline;
        this.flush = flush;
    }

    /**
     * Binds a new scope to the transaction that has just been started for {@code ownerId}.
     *
     * @param deadline when the transaction's time is up, as a {@link System#nanoTime()} value
     * @param flush writes the owner's pending changes to the database, failing as a repository does
     */
    static OwnerTransactionScope open(String ownerId, boolean readOnly, TransactionStatus status,
            TenantScopeState tenancy, long deadline, Runnable flush) {
        if (TransactionSynchronizationManager.hasResource(RESOURCE_KEY)) {
            throw new IllegalStateException("An owner unit of work is already bound to this transaction");
        }
        OwnerTransactionScope scope = new OwnerTransactionScope(ownerId, readOnly, status, tenancy, deadline, flush);
        TransactionSynchronizationManager.bindResource(RESOURCE_KEY, scope);
        TransactionSynchronizationManager.registerSynchronization(scope);
        return scope;
    }

    /**
     * Returns the scope of {@code ownerId} that the current thread may join, or {@code null}.
     */
    static OwnerTransactionScope joinable(String ownerId) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            return null;
        }
        Object resource = TransactionSynchronizationManager.getResource(RESOURCE_KEY);
        if (resource instanceof OwnerTransactionScope scope
                && scope.ownerId.equals(ownerId)
                && !scope.completing) {
            return scope;
        }
        return null;
    }

    /**
     * Returns the owner transaction active on this thread, whichever owner it belongs to. Unlike
     * {@link #joinable(String)} it still returns a completing transaction: Spring signals
     * completion before the commit flushes, and the flushed writes belong to this scope.
     *
     * @return the scope, or {@code null} outside owner units of work
     */
    static OwnerTransactionScope current() {
        Object resource = TransactionSynchronizationManager.getResource(RESOURCE_KEY);
        return resource instanceof OwnerTransactionScope scope ? scope : null;
    }

    /** The tenant scope this transaction is bound to. */
    TenantScopeState tenancy() {
        return tenancy;
    }

    /** When this transaction's time is up, as a {@link System#nanoTime()} value. */
    long deadline() {
        return deadline;
    }

    /** For whom this transaction runs, whose connection may be needed only later. */
    RunningCall.Borrower borrower() {
        return borrower;
    }

    boolean readOnly() {
        return transactionReadOnly || readOnlySections > 0;
    }

    void enterReadOnlySection() {
        readOnlySections++;
    }

    void leaveReadOnlySection() {
        readOnlySections--;
    }

    /**
     * Guarantees that the owner transaction rolls back even if the caller swallows the refusal.
     */
    void rollBackFor(RuntimeException refused) {
        if (refusal == null) {
            refusal = refused;
        }
        status.setRollbackOnly();
    }

    /**
     * What the owner transaction was first made to roll back for, which Spring does at the commit without a word;
     * {@code null} when it was not.
     */
    RuntimeException refusal() {
        return refusal;
    }

    /** Writes the owner's pending changes to the database when a synchronization asks before the commit. */
    @Override
    public void flush() {
        flush.run();
    }

    @Override
    public void suspend() {
        TransactionSynchronizationManager.unbindResourceIfPossible(RESOURCE_KEY);
    }

    @Override
    public void resume() {
        TransactionSynchronizationManager.bindResource(RESOURCE_KEY, this);
    }

    @Override
    public void beforeCompletion() {
        completing = true;
    }

    @Override
    public void afterCompletion(int status) {
        completing = true;
        if (TransactionSynchronizationManager.getResource(RESOURCE_KEY) == this) {
            TransactionSynchronizationManager.unbindResource(RESOURCE_KEY);
        }
    }
}
