/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.samples.fixtureapi.paged;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

/** An api service interface whose signature carries Spring Data's paging types. */
public interface PagedOrders {

    /**
     * One page of orders.
     *
     * @param pageable which page
     * @return the page
     */
    Page<OrderView> query(Pageable pageable);
}
