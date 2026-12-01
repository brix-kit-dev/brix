/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.samples.fixtureapi.lombok;

/** An api type with an accessor Lombok wrote: Lombok marks it with its class-retained {@code @Generated}. */
public final class LombokOrder {

    private String id;

    /**
     * The order.
     *
     * @return the id
     */
    @lombok.Generated
    public String getId() {
        return id;
    }
}
