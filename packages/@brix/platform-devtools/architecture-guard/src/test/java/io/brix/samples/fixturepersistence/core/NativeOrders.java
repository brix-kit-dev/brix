/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.samples.fixturepersistence.core;

import java.util.List;
import org.springframework.data.jpa.repository.NativeQuery;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.query.Procedure;

/** A plugin repository that leaves JPQL for the database: forbidden (root A-13, BRX-RS-DATA-025). */
public interface NativeOrders {

    @Query(value = "select * from orders", nativeQuery = true)
    List<Object> all();

    @NativeQuery("select * from orders")
    List<Object> nativeAll();

    @Procedure("archive_orders")
    void archive();

    @Query("select o from Order o where function('pg_advisory_xact_lock', o.id) = 1")
    List<Object> locked();

    @Query(value = "select o from Order o", countQuery = "select count(o) from Order o where sql('true')")
    List<Object> page();
}
