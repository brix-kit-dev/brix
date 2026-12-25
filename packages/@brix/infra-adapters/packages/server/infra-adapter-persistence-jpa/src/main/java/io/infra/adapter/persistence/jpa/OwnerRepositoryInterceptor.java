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

import java.sql.Connection;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import jakarta.persistence.EntityManager;

import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.hibernate.engine.spi.SessionImplementor;

import io.runtime.sdk.capability.PersistenceCapabilityException;

/**
 * Guards every repository call of one owner.
 *
 * <p>A repository may only be used inside a unit of work of its own owner (root blueprint
 * BRX-RS-DATA-028), which also prevents one owner's repository from running in another owner's
 * transaction. Before each call the session's tenant filters are brought in line with the
 * transaction's tenant scope, including tenants a policy has just bound (BRX-RS-DATA-040).
 * Failures are translated into stable error codes (BRX-RS-DATA-042), against the deadline of the transaction the call
 * runs in (standard-link plan queue item 41, D272).</p>
 *
 * <p>"There is no such row" is the answer only of a database that was asked (root BRX-RS-RESILIENCE-005). Hibernate
 * gives it too when a lookup by id fails in a transaction that can only roll back, which on PostgreSQL every failing
 * statement makes of it: a connection that broke read as a missing row, for which commands were rejected for good. In
 * such a transaction a call that answers that something is missing fails instead (waits and connections design §3.6,
 * D393).</p>
 */
final class OwnerRepositoryInterceptor implements MethodInterceptor {

    private final String ownerId;
    private final EntityManager sharedEntityManager;
    private final PersistenceFailureTranslator failureTranslator;

    OwnerRepositoryInterceptor(
            String ownerId,
            EntityManager sharedEntityManager,
            PersistenceFailureTranslator failureTranslator) {
        this.ownerId = Objects.requireNonNull(ownerId, "ownerId must not be null");
        this.sharedEntityManager = Objects.requireNonNull(sharedEntityManager, "sharedEntityManager must not be null");
        this.failureTranslator = Objects.requireNonNull(failureTranslator, "failureTranslator must not be null");
    }

    @Override
    public Object invoke(MethodInvocation invocation) throws Throwable {
        OwnerTransactionScope scope = OwnerTransactionScope.joinable(ownerId);
        if (scope == null) {
            throw new PersistenceCapabilityException(
                PersistenceCapabilityException.Code.UNIT_OF_WORK_MISSING,
                Map.of("owner", ownerId));
        }
        try {
            SessionImplementor session = sharedEntityManager.unwrap(SessionImplementor.class);
            scope.tenancy().syncFilters(session);
            Object answer = invocation.proceed();
            if (mayMissRows(answer) && session.accessTransaction().getRollbackOnly()) {
                throw failureTranslator.unanswered(ownerId, session.doReturningWork(Connection::isClosed),
                    scope.deadline());
            }
            return answer;
        } catch (RuntimeException failure) {
            throw failureTranslator.translateRepositoryFailure(ownerId, failure, scope.deadline());
        }
    }

    /** Whether {@code answer} says that a row is not there, or is a list, which says so of the rows it does not hold. */
    private static boolean mayMissRows(Object answer) {
        return answer == null || Boolean.FALSE.equals(answer) || answer instanceof Iterable<?>
            || answer instanceof Optional<?> row && row.isEmpty();
    }
}
