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
import java.util.stream.Stream;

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

import io.runtime.orchestrator.invocation.Causes;
import io.runtime.sdk.capability.PersistenceCapabilityException;
import io.runtime.sdk.capability.PersistenceCapabilityException.Code;
import io.runtime.sdk.error.BrixException;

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
 *
 * <p>A failure that is itself an error with a stable code keeps it, whatever its cause: an owner that catches a
 * persistence failure and throws an error of its own for it is answered with that error (root BRX-RS-MANIFEST-022;
 * standard-link plan §11.1, item 17 of the 22, D413). Anything else that carries a translated failure is that failure.</p>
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
    /** More than there are units of work in each other: each may fail to roll back. */
    private static final int MOST_ROLLBACKS = 8;

    private final PersistenceExceptionTranslator jpaTranslator;

    PersistenceFailureTranslator(PersistenceExceptionTranslator jpaTranslator) {
        this.jpaTranslator = Objects.requireNonNull(jpaTranslator, "jpaTranslator must not be null");
    }

    /**
     * Translates a failure raised by repository code.
     *
     * <p>Every failure coming out of a repository is a persistence failure, including JPA usage
     * errors, so anything that has no stable code yet becomes {@link Code#FAILURE}, or {@link Code#TIMEOUT} once
     * {@code deadline} has passed. An error of the owner's own, which a default method of its repository throws, has
     * one.</p>
     *
     * @param deadline when the unit of work's time is up, as a {@link System#nanoTime()} value
     */
    RuntimeException translateRepositoryFailure(String ownerId, RuntimeException failure, long deadline) {
        BrixException known = known(failure);
        if (known != null) {
            return known;
        }
        DataAccessException dataAccess = failure instanceof DataAccessException spring
            ? spring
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
     * <p>Failures of the work itself, such as business exceptions, are returned unchanged, also when a persistence
     * failure caused them.</p>
     *
     * @param deadline when the unit of work's time is up, as a {@link System#nanoTime()} value
     */
    RuntimeException translateUnitOfWorkFailure(String ownerId, RuntimeException failure, long deadline) {
        RuntimeException work = workBehind(failure);
        RuntimeException translated = translateWorksFailure(ownerId, work, deadline);
        if (work != failure && translated != failure) {
            translated.addSuppressed(failure);
        }
        return translated;
    }

    private RuntimeException translateWorksFailure(String ownerId, RuntimeException failure, long deadline) {
        BrixException known = known(failure);
        if (known != null) {
            return known;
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
     * A failed statement of the platform's own as the persistence failure it is. The plugin whose call ran it gets no ORM
     * or JDBC exception, and an error of the platform's carries this as its cause, so that whoever asks what the database
     * did finds it there (standard-link plan §11.1, item 17 of the 22, D413). A row that is there already, such as that
     * of an event published twice, breaks a constraint of the platform's: it is no duplicate among the plugin's data,
     * which would reject a command.
     *
     * @param failure what the statement threw; anything but a failure of the database or its transaction stays as it is
     */
    static RuntimeException ofStatement(String ownerId, RuntimeException failure) {
        if (!(failure instanceof DataAccessException || failure instanceof TransactionException)) {
            return failure;
        }
        Code code = codeOf(failure);
        return new PersistenceCapabilityException(
            code == Code.UNIQUE_CONSTRAINT_VIOLATION ? Code.DATA_INTEGRITY_VIOLATION : code, Map.of("owner", ownerId), failure);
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
        RuntimeException work = workBehind(failure);
        PersistenceCapabilityException translated = persistenceFailure(work);
        if (translated != null) {
            return translated.code();
        }
        return Causes.of(work)
            .filter(cause -> cause instanceof DataAccessException || cause instanceof TransactionException)
            .findFirst()
            .map(cause -> classify((RuntimeException) cause,
                cause instanceof DataAccessException dataAccess ? dataAccess : null, sqlState(cause)))
            .orElse(Code.FAILURE);
    }

    /**
     * What ended the work, when its rollback failed too, as on a connection that broke, and the rollback's error names no
     * SQL state of a lost connection: that says why. Otherwise the failure itself.
     */
    private static RuntimeException workBehind(RuntimeException failure) {
        RuntimeException work = failure;
        // An exception can be built that carries itself, so this ends too.
        for (int rollbacks = 0; rollbacks < MOST_ROLLBACKS; rollbacks++) {
            if (!(work instanceof TransactionSystemException rollback
                    && rollback.getApplicationException() instanceof RuntimeException behind
                    && !connectionLost(sqlState(rollback)))) {
                return work;
            }
            work = behind;
        }
        return work;
    }

    /**
     * The failure itself when it has a stable code, otherwise the translated one it carries: Hibernate and Spring wrap what
     * is thrown inside a flush, such as the tenant guard's refusal, and its code must survive the wrapping.
     */
    private static BrixException known(RuntimeException failure) {
        return failure instanceof BrixException coded ? coded : persistenceFailure(failure);
    }

    /** The persistence failure that {@code failure} is or came from, already translated, or {@code null}. */
    static PersistenceCapabilityException persistenceFailure(Throwable failure) {
        return causes(failure, PersistenceCapabilityException.class).findFirst().orElse(null);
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
        return causes(failure, SQLException.class).map(SQLException::getSQLState).filter(Objects::nonNull)
            .findFirst().orElse(null);
    }

    private static Optional<String> constraintName(Throwable failure) {
        return causes(failure, ConstraintViolationException.class).map(ConstraintViolationException::getConstraintName)
            .filter(Objects::nonNull).findFirst();
    }

    private static boolean hasCause(Throwable failure, Class<? extends Throwable> type) {
        return causes(failure, type).findAny().isPresent();
    }

    /** The failure and its causes that are of this type. */
    private static <T> Stream<T> causes(Throwable failure, Class<T> type) {
        return Causes.of(failure).filter(type::isInstance).map(type::cast);
    }
}
