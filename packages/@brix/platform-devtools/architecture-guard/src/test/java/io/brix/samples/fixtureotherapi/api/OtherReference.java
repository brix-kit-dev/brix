/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.samples.fixtureotherapi.api;

import io.runtime.sdk.query.ContractSchema;

/**
 * Another plugin's generated contract type.
 *
 * @param id the referenced object
 */
@ContractSchema("brix://schemas/fixtureotherapi/other-reference/1.0.0")
public record OtherReference(String id) {
}
