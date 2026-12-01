/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.samples.fixtureapi.swagger;

import io.swagger.v3.oas.annotations.media.Schema;

/** An api enum that carries Swagger's annotation on the type only. */
@Schema(description = "Where an order stands")
public enum DocumentedStatus {
    /** Placed. */
    PLACED
}
