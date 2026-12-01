/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.samples.fixtureapi.paramonly;

import jakarta.validation.constraints.NotBlank;

/** An api interface that carries Bean Validation's constraint on a parameter only. */
public interface PlaceCommands {

    /**
     * Places an order.
     *
     * @param sku what to order
     */
    void place(@NotBlank String sku);
}
