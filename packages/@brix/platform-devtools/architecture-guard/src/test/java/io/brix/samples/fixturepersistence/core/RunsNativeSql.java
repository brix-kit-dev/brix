/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.samples.fixturepersistence.core;

import jakarta.persistence.EntityManager;

/** A plugin class that runs native SQL through an entity manager: forbidden (root BRX-RS-DATA-025). */
public final class RunsNativeSql {

    /**
     * Counts the orders in SQL.
     *
     * @param entityManager the entity manager
     * @return the query
     */
    public Object count(EntityManager entityManager) {
        return entityManager.createNativeQuery("select count(*) from orders");
    }
}
