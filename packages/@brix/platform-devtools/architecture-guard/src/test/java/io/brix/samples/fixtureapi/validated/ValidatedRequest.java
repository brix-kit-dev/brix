/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.samples.fixtureapi.validated;

import jakarta.validation.constraints.NotBlank;

/**
 * An api type that carries Bean Validation's constraint, which the request schema already states.
 *
 * @param name the name
 */
public record ValidatedRequest(@NotBlank String name) {
}
