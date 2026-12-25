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

import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import jakarta.persistence.EntityNotFoundException;

import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.dao.support.PersistenceExceptionTranslator;
import org.springframework.orm.ObjectRetrievalFailureException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.TransactionTimedOutException;

import io.runtime.sdk.capability.PersistenceCapabilityException;
import io.runtime.sdk.capability.PersistenceCapabilityException.Code;

/**
 * Translates ORM, transaction and database failures into stable persistence error codes
 * (root blueprint BRX-RS-DATA-042).
 *
 * <p>SQL states are interpreted here and nowhere else, so plugins never depend on vendor exception
 * types. The original failure is kept as the cause for diagnostics; safe parameters only carry the
 * owner id and, for constraint violations, the constraint name.</p>
 *
 * <p>A failure that no more specific code describes is {@link Code#TIMEOUT} once the unit of work's deadline has
 * passed, and {@link Code#FAILURE} before it. Past its deadline a unit of work fails at whichever layer notices first:
 * the database cancels a statement, {@link ConnectionAcquisition} refuses a connection, Spring refuses to create a
 * query, Spring Data wraps that refusal for a derived query as if its JPQL were wrong, Hibernate refuses to prepare a
 * statement or to flush at the commit. Only the first three say it is a timeout, so the deadline decides, not the
 * failure's type or message (standard-link plan queue item 41, D272).</p>
 */
final class PersistenceFailureTranslator {

    private static final String UNIQUE_VIOLATION = "23505";
    private static final String INTEGRITY_CONSTRAINT_CLASS = "23";
    private static final String READ_ONLY_TRANSACTION = "25006";
    private static final String LOCK_NOT_AVAILABLE = "55P03";
    private static final String DEADLOCK_DETECTED = "40P01";
    private static final String QUERY_CANCELED = "57014";
    private static final String CONNECTION_EXCEPTION_CLASS = "08";
    /** The server is shutting down, crashed, or is not accepting connections yet. */
    private static final Set<String> SERVER_GOING = Set.of("57P01", "57P02", "57P03");

    private final PersistenceExceptionTranslator jpaTranslator;

    PersistenceFailureTranslator(PersistenceExceptionTranslator jpaTranslator) {
        this.jpaTranslator = Objects.requireNonNull(jpaTranslator, "jpaTranslator must not be null");
    }

    /**
     * Translates a failure raised by repository code.
     *
     * <p>Every failure coming out of a repository is a persistence failure, including JPA usage
     * errors, so anything that is not already translated becomes {@link Code#FAILURE}, or {@link Code#TIMEOUT} once
     * {@code deadline} has passed.</p>
     *
     * @param deadline when the unit of work's time is up, as a {@link System#nanoTime()} value
     */
    PersistenceCapabilityException translateRepositoryFailure(String ownerId, RuntimeException failure, long deadline) {
        PersistenceCapabilityException translated = translatedCause(failure);
        if (translated != null) {
            return translated;
        }
        DataAccessException dataAccess = failure instanceof DataAccessException known
            ? known
            : jpaTranslator.translateExceptionIfPossible(failure);
        return translate(ownerId, failure, dataAccess, deadline);
    }

    /**
     * The failure of a repository call that found nothing because its transaction had broken, so that nobody looked.
     * Hibernate keeps nothing of what broke it but the mark that it can only roll back, and logs the statement's error.
     *
     * @param connectionLost whether the transaction's connection is gone: the database is out of reach then, and a
     *     delivery waits for it without spending an attempt; otherwise it is the failure of whatever broke the
     *     transaction, such as a duplicate key the handler caught
     * @param deadline when the unit of work's time is up, as a {@link System#nanoTime()} value
     */
    PersistenceCapabilityException unanswered(String ownerId, boolean connectionLost, long deadline) {
        Code code = connectionLost ? Code.UNAVAILABLE : unspecific(deadline);
        return new PersistenceCapabilityException(code, Map.of("owner", ownerId),
            new IllegalStateException("the transaction can only roll back, so finding nothing in it says nothing"));
    }

    /**
     * Translates a failure raised while beginning or completing a unit of work.
     *
     * <p>Failures of the work itself, such as business exceptions, are returned unchanged.</p>
     *
     * @param deadline when the unit of work's time is up, as a {@link System#nanoTime()} value
     */
    RuntimeException translateUnitOfWorkFailure(String ownerId, RuntimeException failure, long deadline) {
        Optional<RuntimeException> work = workBehind(failure);
        if (work.isPresent()) {
            RuntimeException translated = translateUnitOfWorkFailure(ownerId, work.get(), deadline);
            translated.addSuppressed(failure);
            return translated;
        }
        PersistenceCapabilityException translated = translatedCause(failure);
        if (translated != null) {
            return translated;
        }
        if (failure instanceof DataAccessException dataAccess) {
            return translate(ownerId, failure, dataAccess, deadline);
        }
        if (failure instanceof TransactionException) {
            return translate(ownerId, failure, null, deadline);
        }
        return failure;
    }

    /**
     * The code of a failed write of the platform's own, which says why in an error of its own
     * ({@link WriteFailureReasons}). The rule is the one a unit of work's failure is judged by, so that one failure
     * never gets two answers (standard-link plan queue item 42, D273).
     *
     * <p>It needs no deadline: such a write goes through JDBC, where a connection refused and a statement cancelled
     * because the time was up say so themselves.</p>
     *
     * @param failure what the write threw; the first Spring persistence failure among its causes decides
     */
    static Code codeOf(RuntimeException failure) {
        Optional<RuntimeException> work = workBehind(failure);
        if (work.isPresent()) {
            return codeOf(work.get());
        }
        PersistenceCapabilityException translated = translatedCause(failure);
        if (translated != null) {
            return translated.code();
        }
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof DataAccessException dataAccess) {
                return classify(dataAccess, dataAccess, sqlState(dataAccess));
            }
            if (cause instanceof TransactionException transaction) {
                return classify(transaction, null, sqlState(transaction));
            }
            if (cause.getCause() == cause) {
                break;
            }
        }
        return Code.FAILURE;
    }

    /**
     * The work that failed before its rollback failed too, as on a connection that broke, when the rollback's error
     * names no SQL state of a lost connection: what ended the work says why.
     */
    private static Optional<RuntimeException> workBehind(RuntimeException failure) {
        return failure instanceof TransactionSystemException rollback
                && rollback.getApplicationException() instanceof RuntimeException work
                && !connectionLost(sqlState(rollback))
            ? Optional.of(work)
            : Optional.empty();
    }

    /**
     * Finds an already translated failure, also when Hibernate or Spring wrapped it: the tenant
     * guard raises one from inside a flush, and its code must survive the wrapping.
     */
    private static PersistenceCapabilityException translatedCause(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof PersistenceCapabilityException translated) {
                return translated;
            }
            if (cause.getCause() == cause) {
                break;
            }
        }
        return null;
    }

    private PersistenceCapabilityException translate(
            String ownerId,
            RuntimeException failure,
            DataAccessException dataAccess,
            long deadline) {
        String sqlState = sqlState(failure);
        Map<String, String> safeParameters = new LinkedHashMap<>();
        safeParameters.put("owner", ownerId);
        Code code = classify(failure, dataAccess, sqlState);
        if (code == Code.FAILURE) {
            code = unspecific(deadline);
        }
        if (code == Code.UNIQUE_CONSTRAINT_VIOLATION || code == Code.DATA_INTEGRITY_VIOLATION) {
            constraintName(failure).ifPresent(name -> safeParameters.put("constraint", name));
        }
        return new PersistenceCapabilityException(code, safeParameters, failure);
    }

    /** The code of a failure that no more specific one describes. */
    private static Code unspecific(long deadline) {
        return System.nanoTime() - deadline >= 0 ? Code.TIMEOUT : Code.FAILURE;
    }

    private static Code classify(RuntimeException failure, DataAccessException dataAccess, String sqlState) {
        if (READ_ONLY_TRANSACTION.equals(sqlState)) {
            return Code.READ_ONLY_VIOLATION;
        }
        if (dataAccess instanceof OptimisticLockingFailureException) {
            return Code.OPTIMISTIC_LOCK_CONFLICT;
        }
        if (dataAccess instanceof DuplicateKeyException || UNIQUE_VIOLATION.equals(sqlState)) {
            return Code.UNIQUE_CONSTRAINT_VIOLATION;
        }
        if (dataAccess instanceof DataIntegrityViolationException
                || (sqlState != null && sqlState.startsWith(INTEGRITY_CONSTRAINT_CLASS))) {
            return Code.DATA_INTEGRITY_VIOLATION;
        }
        if (dataAccess instanceof PessimisticLockingFailureException
                || LOCK_NOT_AVAILABLE.equals(sqlState)
                || DEADLOCK_DETECTED.equals(sqlState)) {
            return Code.LOCK_TIMEOUT;
        }
        if (dataAccess instanceof QueryTimeoutException
                || failure instanceof TransactionTimedOutException
                || QUERY_CANCELED.equals(sqlState)) {
            return Code.TIMEOUT;
        }
        if (dataAccess instanceof ObjectRetrievalFailureException
                || dataAccess instanceof EmptyResultDataAccessException
                || hasCause(failure, EntityNotFoundException.class)) {
            return Code.ENTITY_NOT_FOUND;
        }
        if (databaseOutOfReach(failure, dataAccess, sqlState)) {
            return Code.UNAVAILABLE;
        }
        return Code.FAILURE;
    }

    /**
     * Whether the database cannot be reached. Other stores fail with the same Spring types and can pass through a unit of
     * work, so a resource failure counts only when it came through JDBC: a handler that lost its cache has not lost the
     * database, and a delivery must not wait for it as if it had (standard-link plan D90).
     */
    private static boolean databaseOutOfReach(RuntimeException failure, DataAccessException dataAccess, String sqlState) {
        if (failure instanceof CannotCreateTransactionException || connectionLost(sqlState)) {
            return true;
        }
        return (dataAccess instanceof DataAccessResourceFailureException
                || dataAccess instanceof TransientDataAccessResourceException
                || dataAccess instanceof RecoverableDataAccessException)
            && hasCause(failure, SQLException.class);
    }

    private static boolean connectionLost(String sqlState) {
        return sqlState != null && (sqlState.startsWith(CONNECTION_EXCEPTION_CLASS) || SERVER_GOING.contains(sqlState));
    }

    private static String sqlState(Throwable failure) {
        for (Throwable current = failure; current != null; current = current.getCause()) {
            if (current instanceof SQLException sqlException && sqlException.getSQLState() != null) {
                return sqlException.getSQLState();
            }
            if (current.getCause() == current) {
                break;
            }
        }
        return null;
    }

    private static Optional<String> constraintName(Throwable failure) {
        for (Throwable current = failure; current != null; current = current.getCause()) {
            if (current instanceof ConstraintViolationException violation
                    && violation.getConstraintName() != null) {
                return Optional.of(violation.getConstraintName());
            }
            if (current.getCause() == current) {
                break;
            }
        }
        return Optional.empty();
    }

    private static boolean hasCause(Throwable failure, Class<? extends Throwable> type) {
        for (Throwable current = failure; current != null; current = current.getCause()) {
            if (type.isInstance(current)) {
                return true;
            }
            if (current.getCause() == current) {
                break;
            }
        }
        return false;
    }
}
