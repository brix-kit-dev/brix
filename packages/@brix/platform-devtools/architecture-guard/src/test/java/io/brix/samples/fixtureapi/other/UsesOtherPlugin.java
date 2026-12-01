/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.samples.fixtureapi.other;

import io.brix.samples.fixtureotherapi.api.OtherReference;

/**
 * An api type that carries another plugin's contract type.
 *
 * @param reference the other plugin's reference
 */
public record UsesOtherPlugin(OtherReference reference) {
}
