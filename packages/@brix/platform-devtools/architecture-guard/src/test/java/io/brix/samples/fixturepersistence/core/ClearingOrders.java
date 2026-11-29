/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.samples.fixturepersistence.core;

import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

/**
 * A plugin repository whose update clears the persistence context without flushing it first: forbidden (root
 * BRX-RS-DATA-024), the writes not yet flushed would be lost.
 */
public interface ClearingOrders {

    @Modifying(clearAutomatically = true)
    @Query("update WhitelistedOrder o set o.status = 'CLOSED'")
    int closeAll();
}
