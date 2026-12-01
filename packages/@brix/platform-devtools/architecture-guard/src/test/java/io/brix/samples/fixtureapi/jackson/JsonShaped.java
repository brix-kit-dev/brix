/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.samples.fixtureapi.jackson;

import com.fasterxml.jackson.annotation.JsonFormat;
import java.time.Instant;

/** An api type that sets Jackson's {@code @JsonFormat} shape itself. */
public final class JsonShaped {

    @JsonFormat(shape = JsonFormat.Shape.STRING)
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
