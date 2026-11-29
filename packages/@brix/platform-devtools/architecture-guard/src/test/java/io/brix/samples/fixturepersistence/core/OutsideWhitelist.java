/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.samples.fixturepersistence.core;

import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityNotFoundException;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Lob;
import java.time.Instant;
import org.hibernate.annotations.CreationTimestamp;

/**
 * A plugin entity that uses the persistence API outside DATA-024's whitelist: forbidden (root BRX-RS-DATA-024,
 * DATA-025). A generated key, a large object, Hibernate's timestamp, the entity manager and a Jakarta Persistence
 * exception type.
 */
@Entity
public class OutsideWhitelist {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Lob
    private String body;

    @CreationTimestamp
    private Instant created;

    /**
     * Reaches the entity manager.
     *
     * @param entityManager the entity manager
     * @return it
     */
    Object load(EntityManager entityManager) {
        return entityManager;
    }

    /** Judges a missing entity with Jakarta Persistence's exception type. */
    void missing() {
        throw new EntityNotFoundException();
    }
}
