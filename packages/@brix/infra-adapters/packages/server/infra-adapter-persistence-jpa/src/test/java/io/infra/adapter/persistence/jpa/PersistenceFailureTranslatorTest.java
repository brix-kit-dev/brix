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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.ConnectException;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.dao.InvalidDataAccessApiUsageException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.data.jpa.repository.query.BadJpqlGrammarException;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.orm.jpa.JpaSystemException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.TransactionTimedOutException;

import io.runtime.sdk.capability.PersistenceCapabilityException;
import io.runtime.sdk.capability.PersistenceCapabilityException.Code;
import io.runtime.sdk.error.BrixException;
import io.runtime.sdk.error.ErrorCategory;
import io.runtime.sdk.error.ErrorCode;

/**
 * What the persistence adapter calls the database being out of reach: a delivery waits for that and spends no attempt,
 * so nothing else may read as it (standard-link plan D90). And what it calls a timeout: past the unit of work's deadline
 * a failure no more specific code describes, whichever layer raised it (standard-link plan queue item 41, D272).
 */
class PersistenceFailureTranslatorTest {

    private final PersistenceFailureTranslator translator = new PersistenceFailureTranslator(failure -> null);

    @Test
    void aPoolWithNoConnectionToGiveIsTheDatabaseOutOfReach() {
        // What a real outage reads as: the statement that first needs a connection does not get one.
        assertEquals(Code.UNAVAILABLE, code(new TransientDataAccessResourceException("no connection",
            new SQLTransientConnectionException("no pooled connection became free before the deadline"))));
    }

    @Test
    void aConnectionFailureOfTheSqlStateClassIsTheDatabaseOutOfReach() {
        assertEquals(Code.UNAVAILABLE, code(new org.springframework.jdbc.UncategorizedSQLException("reading", "select 1",
            new SQLException("An I/O error occurred while sending to the backend.", "08006"))));
    }

    @Test
    void aServerThatIsGoingIsTheDatabaseOutOfReach() {
        // What a statement in flight reads when the server shuts down: not of the connection class.
        for (String state : List.of("57P01", "57P02", "57P03")) {
            assertEquals(Code.UNAVAILABLE, code(new org.springframework.jdbc.UncategorizedSQLException("reading", "select 1",
                new SQLException("terminating connection due to administrator command", state))), state);
        }
    }

    @Test
    void aCancelledStatementIsNoOutage() {
        assertEquals(Code.TIMEOUT, code(new org.springframework.jdbc.UncategorizedSQLException("reading", "select 1",
            new SQLException("canceling statement due to user request", "57014"))));
    }

    @Test
    void aTransactionThatCouldNotBeginIsTheDatabaseOutOfReach() {
        assertEquals(Code.UNAVAILABLE, code(new CannotCreateTransactionException("no connection")));
    }

    @Test
    void anotherStoreFailingWithTheSameSpringTypeIsNotTheDatabase() {
        // Spring Data Redis fails with a DataAccessResourceFailureException, and a handler's work can let it through.
        assertEquals(Code.FAILURE, code(new DataAccessResourceFailureException("Unable to connect to Redis",
            new ConnectException("Connection refused"))));
    }

    @Test
    void aRollbackThatFailedTooSaysWhatEndedTheWork() {
        // A connection that broke fails the work and then the rollback, with an error that names no SQL state.
        TransactionSystemException rollback = new TransactionSystemException("Could not roll back JPA transaction",
            new SQLException("Connection is closed"));
        rollback.initApplicationException(new TransientDataAccessResourceException("no connection",
            new SQLTransientConnectionException("the connection broke")));

        assertEquals(Code.UNAVAILABLE, code(rollback));
    }

    @Test
    void aRollbackThatFailedAfterAFailedHandlerGivesTheHandlersFailureBack() {
        IllegalStateException work = new IllegalStateException("the projection is failing");
        TransactionSystemException rollback = new TransactionSystemException("Could not roll back JPA transaction",
            new SQLException("Connection is closed"));
        rollback.initApplicationException(work);

        assertSame(work, translator.translateUnitOfWorkFailure("owner-a", rollback, notYet()));
        assertSame(rollback, work.getSuppressed()[0], "the rollback's failure stays for diagnostics");
    }

    @Test
    void aRollbackThatLostTheConnectionSaysSoWhateverEndedTheWork() {
        TransactionSystemException rollback = new TransactionSystemException("Could not roll back JPA transaction",
            new SQLException("An I/O error occurred while sending to the backend.", "08006"));
        rollback.initApplicationException(new IllegalStateException("the projection is failing"));

        assertTrue(translator.translateUnitOfWorkFailure("owner-a", rollback, notYet())
            instanceof PersistenceCapabilityException);
        assertEquals(Code.UNAVAILABLE, code(rollback));
    }

    @Test
    void aRollbackThatFailedOnItsOwnStaysAFailure() {
        assertEquals(Code.FAILURE, code(new TransactionSystemException("Could not roll back JPA transaction",
            new SQLException("Connection is closed"))));
    }

    @Test
    void theFailureNamesItsOwner() {
        PersistenceCapabilityException translated = (PersistenceCapabilityException) translator.translateUnitOfWorkFailure(
            "owner-a", new CannotCreateTransactionException("no connection"), notYet());

        assertEquals(Map.of("owner", "owner-a"), translated.safeParameters());
    }

    @Test
    void whatHibernateAndSpringDataThrowPastTheDeadlineIsATimeout() {
        // How a unit of work past its deadline fails when no layer says timeout: Hibernate refuses to prepare a
        // statement or to flush at the commit, and Spring Data wraps Spring's refusal to create a derived query as if its
        // JPQL were wrong. Before the deadline they are failures.
        RuntimeException hibernate = new JpaSystemException(
            new org.hibernate.TransactionException("Transaction timeout expired"));
        RuntimeException derived = new BadJpqlGrammarException("Transaction timed out; Bad SELECT",
            "SELECT o FROM OwnedNote o WHERE o.code = ?1", new TransactionTimedOutException("Transaction timed out"));
        for (RuntimeException failure : List.of(hibernate, derived)) {
            assertEquals(Code.TIMEOUT, repositoryCode(failure, passed()), failure.toString());
            assertEquals(Code.TIMEOUT, code(failure, passed()), failure.toString());
            assertEquals(Code.FAILURE, repositoryCode(failure, notYet()), failure.toString());
            assertEquals(Code.FAILURE, code(failure, notYet()), failure.toString());
        }
    }

    @Test
    void theDeadlineDecidesNotTheFailuresShape() {
        // A usage error is no timeout before the deadline; after it, the unit of work has run out of time all the same.
        RuntimeException usage = new InvalidDataAccessApiUsageException("The given id must not be null");

        assertEquals(Code.FAILURE, repositoryCode(usage, notYet()));
        assertEquals(Code.TIMEOUT, repositoryCode(usage, passed()));
    }

    @Test
    void aLookupInABrokenTransactionFailsAsUnreachableAsLateOrAsAFailure() {
        assertEquals(Code.UNAVAILABLE, translator.unanswered("owner-a", true, notYet()).code());
        assertEquals(Code.UNAVAILABLE, translator.unanswered("owner-a", true, passed()).code());
        assertEquals(Code.FAILURE, translator.unanswered("owner-a", false, notYet()).code());
        assertEquals(Code.TIMEOUT, translator.unanswered("owner-a", false, passed()).code());
    }

    @Test
    void aMoreSpecificCodeStaysPastTheDeadline() {
        Map<RuntimeException, Code> specific = new LinkedHashMap<>();
        specific.put(new CannotCreateTransactionException("no connection"), Code.UNAVAILABLE);
        specific.put(new TransientDataAccessResourceException("no connection",
            new SQLTransientConnectionException("no pooled connection became free before the deadline", "08001")),
            Code.UNAVAILABLE);
        specific.put(sql("23505"), Code.UNIQUE_CONSTRAINT_VIOLATION);
        specific.put(sql("23502"), Code.DATA_INTEGRITY_VIOLATION);
        specific.put(sql("55P03"), Code.LOCK_TIMEOUT);
        specific.put(sql("40P01"), Code.LOCK_TIMEOUT);
        specific.put(sql("25006"), Code.READ_ONLY_VIOLATION);
        specific.put(sql("57014"), Code.TIMEOUT);
        specific.put(new OptimisticLockingFailureException("stale"), Code.OPTIMISTIC_LOCK_CONFLICT);
        specific.put(new EmptyResultDataAccessException(1), Code.ENTITY_NOT_FOUND);

        specific.forEach((failure, expected) -> {
            assertEquals(expected, code(failure, passed()), failure.toString());
            assertEquals(expected, repositoryCode(failure, passed()), failure.toString());
            assertEquals(expected, code(failure, notYet()), failure.toString());
        });
    }

    @Test
    void theWorksOwnFailureStaysUntranslatedPastTheDeadline() {
        IllegalStateException work = new IllegalStateException("the projection is failing");

        assertSame(work, translator.translateUnitOfWorkFailure("owner-a", work, passed()));
    }

    @Test
    void aFailureTranslatedInTimeKeepsItsCodeWhenTheUnitOfWorkEndsLate() {
        PersistenceCapabilityException inTime = new PersistenceCapabilityException(Code.FAILURE, Map.of("owner", "owner-a"));

        assertSame(inTime, translator.translateUnitOfWorkFailure("owner-a", new JpaSystemException(inTime), passed()));
        assertSame(inTime, translator.translateRepositoryFailure("owner-a", new JpaSystemException(inTime), passed()));
    }

    @Test
    void failuresThatAreEachOthersCauseAreJudgedLikeAnyOther() {
        // Standard-link plan point 2b: the causes have no end, and following them held the handler's thread for good.
        RuntimeException handlers = new IllegalStateException("not saved");
        handlers.initCause(new IllegalArgumentException("not valid", handlers));
        SQLException statement = new SQLException("the statement failed", "23505");
        RuntimeException writes = new JpaSystemException(new RuntimeException(statement));
        statement.initCause(writes);

        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            assertSame(handlers, translator.translateUnitOfWorkFailure("owner-a", handlers, notYet()));
            assertEquals(Code.FAILURE, PersistenceFailureTranslator.codeOf(handlers));
            assertEquals(Code.UNIQUE_CONSTRAINT_VIOLATION, code(writes));
            assertEquals(Code.UNIQUE_CONSTRAINT_VIOLATION, PersistenceFailureTranslator.codeOf(writes));
        });
    }

    @Test
    void aRollbacksErrorThatCarriesItselfIsJudgedLikeAnyOther() {
        TransactionSystemException itself = new TransactionSystemException("Could not roll back JPA transaction",
            new SQLException("Connection is closed"));
        itself.initApplicationException(itself);
        TransactionSystemException one = new TransactionSystemException("one");
        TransactionSystemException other = new TransactionSystemException("other");
        one.initApplicationException(other);
        other.initApplicationException(one);

        assertTimeoutPreemptively(Duration.ofSeconds(20), () -> {
            for (TransactionSystemException failure : List.of(itself, one)) {
                assertEquals(Code.FAILURE, code(failure));
                assertEquals(Code.FAILURE, PersistenceFailureTranslator.codeOf(failure));
            }
        });
    }

    @Test
    void anErrorOfTheOwnersOwnKeepsItsCodeWhateverCausedIt() {
        // Standard-link plan §11.1, item 17 of the 22, D413: the persistence failure behind it took its place, so the
        // caller got the platform's code, and a plugin could only keep its own by leaving the cause out.
        RuntimeException own = new NoteTaken(new PersistenceCapabilityException(Code.UNIQUE_CONSTRAINT_VIOLATION,
            Map.of("owner", "owner-a"), sql("23505")));
        TransactionSystemException rollback = new TransactionSystemException("Could not roll back JPA transaction",
            new SQLException("Connection is closed"));
        rollback.initApplicationException(own);

        for (long deadline : List.of(notYet(), passed())) {
            assertSame(own, translator.translateUnitOfWorkFailure("owner-a", own, deadline));
            assertSame(own, translator.translateRepositoryFailure("owner-a", own, deadline));
            // Before a rollback that failed too.
            assertSame(own, translator.translateUnitOfWorkFailure("owner-a", rollback, deadline));
        }
    }

    @Test
    void anErrorOfTheOwnersOwnInsideAnotherFailureIsNotTakenOutOfIt() {
        // D413: the owner answered with the outer one, which has no code. The caller is told no more than that, and the
        // host logs it with its causes (root BRX-RS-MANIFEST-022, ERROR-012).
        RuntimeException unexpected = new IllegalStateException("cannot write the answer", new NoteTaken(null));

        assertSame(unexpected, translator.translateUnitOfWorkFailure("owner-a", unexpected, notYet()));
        // With a translated failure behind it, it is that one, as before.
        RuntimeException own = new NoteTaken(new PersistenceCapabilityException(Code.UNIQUE_CONSTRAINT_VIOLATION,
            Map.of("owner", "owner-a"), sql("23505")));
        assertEquals(Code.UNIQUE_CONSTRAINT_VIOLATION, code(new IllegalStateException(own)));
        assertEquals(Code.UNIQUE_CONSTRAINT_VIOLATION, repositoryCode(new JpaSystemException(own), notYet()));
    }

    private Code code(RuntimeException failure) {
        return code(failure, notYet());
    }

    private Code code(RuntimeException failure, long deadline) {
        return ((PersistenceCapabilityException) translator.translateUnitOfWorkFailure("owner-a", failure, deadline))
            .code();
    }

    private Code repositoryCode(RuntimeException failure, long deadline) {
        return ((PersistenceCapabilityException) translator.translateRepositoryFailure("owner-a", failure, deadline))
            .code();
    }

    /** An error of the owner's own. */
    private static final class NoteTaken extends BrixException {
        NoteTaken(Throwable cause) {
            super(new ErrorCode() {
                @Override
                public String wireCode() {
                    return "owner-a.note_taken";
                }

                @Override
                public ErrorCategory category() {
                    return ErrorCategory.CONFLICT;
                }
            }, Map.of(), cause);
        }
    }

    private static UncategorizedSQLException sql(String state) {
        return new UncategorizedSQLException("writing", "insert", new SQLException("refused", state));
    }

    /** A deadline that does not pass during the test, as a {@link System#nanoTime()} value. */
    private static long notYet() {
        return System.nanoTime() + TimeUnit.MINUTES.toNanos(1);
    }

    /** A deadline that has passed. */
    private static long passed() {
        return System.nanoTime() - 1;
    }
}
