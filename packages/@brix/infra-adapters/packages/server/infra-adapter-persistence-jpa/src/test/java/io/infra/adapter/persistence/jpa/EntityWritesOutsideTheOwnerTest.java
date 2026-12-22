/*
 * Copyright 2026 Brix Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.persistence.jpa;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Set;
import java.util.function.Consumer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.transaction.support.TransactionTemplate;

import io.infra.adapter.persistence.jpa.fixture.ForeignNote;
import io.infra.adapter.persistence.jpa.fixture.OwnedNote;
import io.infra.adapter.persistence.jpa.fixture.OwnedNoteRepository;
import io.runtime.sdk.capability.PersistenceCapabilityException;
import io.runtime.sdk.capability.PersistenceCapabilityException.Code;

import jakarta.persistence.EntityManager;

/**
 * The guard of entity writes on its own: this environment has no statement verifier, which would refuse most of these
 * writes by their statement as well (convergence list point 45r-1).
 */
class EntityWritesOutsideTheOwnerTest {

    private JpaTestEnvironment environment;
    private JpaOwnerPersistence persistence;

    @BeforeEach
    void setUp() {
        environment = new JpaTestEnvironment();
        persistence = environment.persistence("owner-a", Set.of(OwnedNote.class));
        OwnedNoteRepository notes = persistence.repository(OwnedNoteRepository.class);
        persistence.unitOfWork().required(() -> notes.save(new OwnedNote(1L, "n-1", "committed")));
    }

    @AfterEach
    void tearDown() {
        environment.close();
    }

    @Test
    void noEntityIsWrittenOutsideEveryUnitOfWork() {
        assertRefused(Code.UNIT_OF_WORK_MISSING, () -> inAPlainTransaction(
            entities -> entities.persist(new OwnedNote(2L, "n-2", "inserted by nobody"))));
        assertRefused(Code.UNIT_OF_WORK_MISSING, () -> inAPlainTransaction(
            entities -> entities.merge(new OwnedNote(1L, "n-1", "updated by nobody"))));
        assertRefused(Code.UNIT_OF_WORK_MISSING, () -> inAPlainTransaction(
            entities -> entities.remove(entities.find(OwnedNote.class, 1L))));

        assertEquals(1L, environment.count(OwnedNote.class));
    }

    @Test
    void noEntityOfAnotherOwnersIsWrittenInAnOwnersUnitOfWork() {
        assertRefused(Code.TENANT_SCOPE_VIOLATION, () -> persistence.unitOfWork().required(() -> {
            environment.sharedEntityManager.persist(new ForeignNote(1L, "the other owner's"));
            environment.sharedEntityManager.flush();
            return null;
        }));

        assertEquals(0L, environment.count(ForeignNote.class));
    }

    private void inAPlainTransaction(Consumer<EntityManager> work) {
        new TransactionTemplate(environment.transactionManager).executeWithoutResult(status -> {
            work.accept(environment.sharedEntityManager);
            environment.sharedEntityManager.flush();
        });
    }

    private static void assertRefused(Code code, Executable write) {
        Throwable failure = assertThrows(Throwable.class, write);
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof PersistenceCapabilityException refused) {
                assertEquals(code, refused.code());
                return;
            }
        }
        throw new AssertionError("not refused by the adapter: " + failure, failure);
    }
}
