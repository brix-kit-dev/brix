/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.samples.fixtureapi.api;

import io.runtime.sdk.query.GeneratedContractConstants;
import io.runtime.sdk.query.QueryType;
import java.util.Optional;

/** The api module's generated client entry: the type of its query. */
@GeneratedContractConstants
public final class FixtureApiQueries {

    /** Finds an order. */
    public static final QueryType<FindOrder, Optional<PlacedOrder>> FIND_ORDER =
        QueryType.optional("fixtureapi.find-order", "1.0.0", FindOrder.class, PlacedOrder.class);

    private FixtureApiQueries() {
    }
}
