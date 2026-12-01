/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.platform.fixtureapi.listed;

import jakarta.validation.constraints.NotBlank;

/**
 * An api class next to a listed one, but not listed itself.
 *
 * @param name the name
 */
public record UnlistedRequest(@NotBlank String name) {
}
