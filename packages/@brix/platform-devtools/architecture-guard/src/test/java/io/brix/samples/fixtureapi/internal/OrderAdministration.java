/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.samples.fixtureapi.internal;

import io.runtime.sdk.capability.PersistenceCapabilityException;
import io.runtime.sdk.page.Page;

/** An internal contract of the api module: what its provider offers, in L2A value types. */
public interface OrderAdministration {

    /** The contract's id. */
    String CONTRACT_ID = "brix.internal.fixtureapi.order-administration";

    /**
     * Adjusts an order.
     *
     * @param command what to adjust
     * @return the orders after it, one page
     * @throws PersistenceCapabilityException when the store refuses
     */
    Page<String> adjust(AdjustOrder command) throws PersistenceCapabilityException;
}
