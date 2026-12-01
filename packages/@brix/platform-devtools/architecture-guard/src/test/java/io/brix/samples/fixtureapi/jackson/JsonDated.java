/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.samples.fixtureapi.jackson;

import com.fasterxml.jackson.annotation.JsonFormat;
import java.time.Instant;

/**
 * An api type that writes Jackson's {@code @JsonFormat} without a shape: it depends on {@code JsonFormat.Shape} only
 * through the member's default.
 */
public final class JsonDated {

    @JsonFormat(pattern = "yyyy-MM-dd")
    private Instant at;

    /**
     * When.
     *
     * @return the instant
     */
    public Instant at() {
        return at;
    }
}
