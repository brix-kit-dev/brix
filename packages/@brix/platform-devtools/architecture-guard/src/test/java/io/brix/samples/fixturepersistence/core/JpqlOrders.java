/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.samples.fixturepersistence.core;

import java.util.List;
import org.springframework.data.jpa.repository.Query;

/** A plugin repository queried in JPQL: allowed (root BRX-RS-DATA-024). */
public interface JpqlOrders {

    @Query("select o from Order o where o.status = :status and o.functionality = :sqlKind")
    List<Object> byStatus(String status, String sqlKind);

    @Query(value = "select o from Order o", countQuery = "select count(o) from Order o", nativeQuery = false)
    List<Object> page();
}
