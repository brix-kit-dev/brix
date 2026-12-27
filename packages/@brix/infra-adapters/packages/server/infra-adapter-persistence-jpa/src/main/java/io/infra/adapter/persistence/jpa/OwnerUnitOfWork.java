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

import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;

import org.hibernate.FlushMode;
import org.hibernate.engine.spi.SessionImplementor;
import org.springframework.orm.jpa.EntityManagerHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import io.runtime.orchestrator.invocation.ConnectionQuotaException;
import io.runtime.orchestrator.invocation.RunningCall;
import io.runtime.orchestrator.persistence.TenantScopes;
import io.runtime.sdk.capability.PersistenceCapabilityException;
import io.runtime.sdk.capability.UnitOfWork;

/**
 * Unit of work of one data owner (root blueprint BRX-RS-DATA-028, DATA-029 and DATA-043).
 *
 * <p>Work joins the current transaction only when that transaction belongs to the same owner.
 * Otherwise the current transaction, whichever owner or framework started it, is suspended and a new
 * local transaction with a fresh persistence context is started, so two owners never share a physical
 * transaction, connection or persistence context. Work is refused while an entity manager is open
 * for the whole request (open-session-in-view), for the same reason.</p>
 *
 * <p>Read-only scopes fail with {@link PersistenceCapabilityException.Code#READ_ONLY_VIOLATION} when
 * the work tries to write, including changing an entity it loaded, instead of silently dropping the
 * write. Entities therefore stay change-tracked inside read-only scopes; nothing is flushed there, the
 * connection of a read-only transaction is read-only, and a detected write marks the owner transaction
 * rollback-only.</p>
 *
 * <p>Each new transaction under a registered cross-tenant policy or a platform operation is counted
 * in {@value TenantIsolationMetrics#POLICY_USES}, with whether the work succeeded.</p>
 *
 * <p>Each new transaction has a deadline: the timeout it was started with, counted from just before it begins, and no
 * later than the deadline of the call it runs in ({@link RunningCall}), also when that call is another module's. Its
 * waits for a connection end then too, and once the call's time is up no transaction begins, and none that wrote
 * commits: what a caller has given up on writes nothing more, through whichever module (waits and connections design
 * §3.5, D390). Spring and Hibernate count whole seconds, so a statement may end up to two seconds late. A persistence
 * failure after the deadline that no more specific code describes is
 * {@link PersistenceCapabilityException.Code#TIMEOUT}, whichever layer noticed that the time was up (standard-link plan
 * queue item 41, D272).</p>
 */
final class OwnerUnitOfWork implements UnitOfWork {

    private final String ownerId;
    private final EntityManagerFactory entityManagerFactory;
    private final EntityManager sharedEntityManager;
    private final PersistenceFailureTranslator failureTranslator;
    private final OwnerTenantTables tenantTables;
    private final PlatformTransactionManager transactionManager;
    private final Duration transactionTimeout;

    OwnerUnitOfWork(
            String ownerId,
            EntityManagerFactory entityManagerFactory,
            EntityManager sharedEntityManager,
            PlatformTransactionManager transactionManager,
            Duration transactionTimeout,
            PersistenceFailureTranslator failureTranslator,
            OwnerTenantTables tenantTables) {
        this.ownerId = Objects.requireNonNull(ownerId, "ownerId must not be null");
        this.tenantTables = Objects.requireNonNull(tenantTables, "tenantTables must not be null");
        this.entityManagerFactory = Objects.requireNonNull(entityManagerFactory, "entityManagerFactory must not be null");
        this.sharedEntityManager = Objects.requireNonNull(sharedEntityManager, "sharedEntityManager must not be null");
        this.failureTranslator = Objects.requireNonNull(failureTranslator, "failureTranslator must not be null");
        this.transactionManager = Objects.requireNonNull(transactionManager, "transactionManager must not be null");
        this.transactionTimeout = Objects.requireNonNull(transactionTimeout, "transactionTimeout must not be null");
    }

    @Override
    public <T> T required(Supplier<T> work) {
        Objects.requireNonNull(work, "work must not be null");
        OwnerTransactionScope current = OwnerTransactionScope.joinable(ownerId);
        if (current == null) {
            return inNewTransaction(false, transactionTimeout, work);
        }
        if (current.readOnly()) {
            throw readOnlyViolation();
        }
        return work.get();
    }

    @Override
    public <T> T readOnly(Supplier<T> work) {
        Objects.requireNonNull(work, "work must not be null");
        OwnerTransactionScope current = OwnerTransactionScope.joinable(ownerId);
        if (current == null) {
            return inNewTransaction(true, transactionTimeout, work);
        }
        if (current.readOnly()) {
            return work.get();
        }
        return inReadOnlySection(current, work);
    }

    /**
     * Runs {@code work} read-only, in a new transaction that lasts at most {@code timeout} when one is started: a
     * query's provider stops reading when the query's deadline passes (query design §5.2), and waits for a pooled
     * connection no longer than that either (§5.8). Joining this owner's open transaction keeps that transaction's
     * timeout.
     *
     * @param timeout the longest the transaction may last; capped by the owner's transaction timeout
     * @param work the work
     * @param <T> result type
     * @return the work's result
     */
    <T> T readOnlyWithin(Duration timeout, Supplier<T> work) {
        Objects.requireNonNull(timeout, "timeout must not be null");
        Objects.requireNonNull(work, "work must not be null");
        if (OwnerTransactionScope.joinable(ownerId) != null) {
            return readOnly(work);
        }
        return inNewTransaction(true, timeout, work);
    }

    /**
     * Runs {@code work} read-write, in a new transaction that lasts at most {@code timeout} when one is started: an
     * endpoint handler's, or an event or command handler's, statements stop, and its waits for a pooled connection
     * end, at its deadline (standard-link plan L7.5, point 3). Joining this owner's open transaction keeps that
     * transaction's timeout.
     * @param timeout the longest the transaction may last; capped by the owner's transaction timeout
     * @param work the work
     * @param <T> result type
     * @return the work's result
     */
    <T> T requiredWithin(Duration timeout, Supplier<T> work) {
        Objects.requireNonNull(timeout, "timeout must not be null");
        Objects.requireNonNull(work, "work must not be null");
        if (OwnerTransactionScope.joinable(ownerId) != null) {
            return required(work);
        }
        return inNewTransaction(false, timeout, work);
    }

    /**
     * Runs {@code work} in a new transaction of this owner, which lasts no longer than {@code most}, the owner's
     * transaction timeout and what the running call has left.
     */
    private <T> T inNewTransaction(boolean readOnly, Duration most, Supplier<T> work) {
        return RunningCall.admitted(() -> {
            Duration timeout = RunningCall.timeFor(most.compareTo(transactionTimeout) < 0 ? most : transactionTimeout);
            if (timeout.isZero()) {
                TenantIsolationMetrics.ownerFailure(ownerId, PersistenceCapabilityException.Code.TIMEOUT.wireCode());
                throw timeIsUp();
            }
            return ConnectionAcquisition.within(timeout, () -> inTransactionOf(timeout, readOnly, work));
        });
    }

    /**
     * Runs {@code work} in a new transaction.
     *
     * @param timeout the transaction's timeout, which Spring and Hibernate count in whole seconds
     */
    private <T> T inTransactionOf(Duration timeout, boolean readOnly, Supplier<T> work) {
        TransactionTemplate transactions = newTransactions(transactionManager, timeout, readOnly,
            "brix-owner:" + ownerId + (readOnly ? ":read-only" : ""));
        // Taken before the transaction begins and not rounded up, so it is never later than the deadlines Spring and
        // Hibernate count from the begin: a failure because their time was up comes after it.
        long deadline = System.nanoTime() + timeout.toNanos();
        // A new transaction binds the scope the runtime requested; a joined one keeps its own.
        TenantScopeState tenancy = new TenantScopeState(TenantScopes.requested(), tenantTables);
        refuseEntityManagerOfTheRequest();
        boolean succeeded = false;
        try {
            T result = transactions.execute(status -> {
                OwnerTransactionScope scope = OwnerTransactionScope.open(ownerId, readOnly, status, tenancy, deadline,
                    () -> flushSession(deadline));
                tenancy.syncFilters(session());
                if (!readOnly) {
                    T written = work.get();
                    if (scope.refusal() != null) {
                        // The work caught what a read-only section inside it threw, and would be told that it wrote.
                        throw scope.refusal();
                    }
                    if (RunningCall.over()) {
                        // Neither Spring nor Hibernate looks at the time when it commits.
                        throw timeIsUp();
                    }
                    return written;
                }
                SessionImplementor session = session();
                session.setDefaultReadOnly(false);
                T read = work.get();
                assertNoPendingWrites(scope, session);
                return read;
            });
            succeeded = true;
            return result;
        } catch (RuntimeException failure) {
            RuntimeException translated = failureTranslator.translateUnitOfWorkFailure(ownerId, failure, deadline);
            // Counted too when the owner made an error of its own of it. A connection that the caller's quota refused is
            // counted there: the owner's database was not asked.
            PersistenceCapabilityException persistence = PersistenceFailureTranslator.persistenceFailure(translated);
            if (persistence != null && !ConnectionQuotaException.caused(persistence)) {
                TenantIsolationMetrics.ownerFailure(ownerId, persistence.code().wireCode());
            }
            throw translated;
        } finally {
            Optional<String> crossTenantAccess = tenancy.crossTenantAccess();
            if (crossTenantAccess.isPresent()) {
                TenantIsolationMetrics.policyUse(ownerId, crossTenantAccess.get(), succeeded);
            }
        }
    }

    private <T> T inReadOnlySection(OwnerTransactionScope current, Supplier<T> work) {
        flushSession(current.deadline());
        SessionImplementor session = session();
        FlushMode flushMode = session.getHibernateFlushMode();
        session.setHibernateFlushMode(FlushMode.MANUAL);
        current.enterReadOnlySection();
        try {
            T result = work.get();
            assertNoPendingWrites(current, session);
            return result;
        } finally {
            current.leaveReadOnlySection();
            session.setHibernateFlushMode(flushMode);
        }
    }

    /**
     * An entity manager bound outside any transaction is open for the whole request. This owner's
     * transaction would take it over, and after it the next owner's in the request, with the
     * persistence context and the connection. A Host that opens one the usual way does not start;
     * this refuses any other way.
     *
     * <p>A holder still synchronized with a transaction belongs to a transaction that is
     * completing: a commit callback, such as an after-commit event listener, starts this unit of
     * work, and Spring suspends the holder with its connection. Spring reports no actual
     * transaction there once an earlier unit of work of the same callback has finished.</p>
     */
    private void refuseEntityManagerOfTheRequest() {
        Object bound = TransactionSynchronizationManager.getResource(entityManagerFactory);
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                && bound instanceof EntityManagerHolder holder && !holder.isSynchronizedWithTransaction()) {
            throw new IllegalStateException("An entity manager is open for the whole request, which the units of work"
                + " of '" + ownerId + "' and of other owners would share: remove from the Host what opens it, such as"
                + " an OpenEntityManagerInViewFilter");
        }
    }

    /**
     * Writes this owner's pending changes to the database; a failure is translated as a repository's is.
     *
     * @param deadline when the transaction's time is up, as a {@link System#nanoTime()} value
     */
    private void flushSession(long deadline) {
        try {
            session().flush();
        } catch (RuntimeException failure) {
            throw failureTranslator.translateRepositoryFailure(ownerId, failure, deadline);
        }
    }

    private void assertNoPendingWrites(OwnerTransactionScope scope, SessionImplementor session) {
        if (session.getActionQueue().hasAnyQueuedActions() || session.isDirty()) {
            PersistenceCapabilityException refusal = readOnlyViolation();
            scope.rollBackFor(refusal);
            throw refusal;
        }
    }

    private SessionImplementor session() {
        return sharedEntityManager.unwrap(SessionImplementor.class);
    }

    private PersistenceCapabilityException timeIsUp() {
        return new PersistenceCapabilityException(
            PersistenceCapabilityException.Code.TIMEOUT,
            Map.of("owner", ownerId));
    }

    private PersistenceCapabilityException readOnlyViolation() {
        return new PersistenceCapabilityException(
            PersistenceCapabilityException.Code.READ_ONLY_VIOLATION,
            Map.of("owner", ownerId));
    }

    /** Opens a new transaction each time, never joining one, that lasts {@code timeout}, rounded up to whole seconds. */
    static TransactionTemplate newTransactions(PlatformTransactionManager transactionManager, Duration timeout,
            boolean readOnly, String name) {
        TransactionTemplate transactions = new TransactionTemplate(transactionManager);
        transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        transactions.setReadOnly(readOnly);
        transactions.setTimeout(timeoutSeconds(timeout));
        transactions.setName(name);
        return transactions;
    }

    private static int timeoutSeconds(Duration timeout) {
        if (timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException("transactionTimeout must be positive");
        }
        long wholeSeconds = timeout.getSeconds() + (timeout.getNano() > 0 ? 1 : 0);
        return Math.toIntExact(wholeSeconds);
    }
}
