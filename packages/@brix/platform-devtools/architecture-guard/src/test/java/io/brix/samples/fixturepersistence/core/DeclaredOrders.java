/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.samples.fixturepersistence.core;

import java.util.List;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/**
 * A plugin repository the plugin only declares, on Spring Data's marker interface, queried in JPQL with a named
 * parameter: allowed (root BRX-RS-DATA-024). The runtime creates it through PersistenceCapability.
 */
public interface DeclaredOrders extends Repository<Object, String> {

    @Query("select o from Order o where o.id = :id")
    List<Object> byId(@Param("id") String id);
}
