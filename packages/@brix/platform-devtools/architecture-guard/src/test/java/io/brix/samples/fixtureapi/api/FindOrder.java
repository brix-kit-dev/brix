/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.samples.fixtureapi.api;

import io.runtime.sdk.query.ContractSchema;

/**
 * The request of the api module's query.
 *
 * @param id the order
 */
@ContractSchema("brix://schemas/fixtureapi/find-order/1.0.0")
public record FindOrder(String id) {
}
