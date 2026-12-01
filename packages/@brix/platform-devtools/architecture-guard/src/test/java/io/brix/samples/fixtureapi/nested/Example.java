/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.samples.fixtureapi.nested;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

/** An annotation of the api module itself, set inside another one. */
@Retention(RetentionPolicy.RUNTIME)
public @interface Example {

    /**
     * The example's type.
     *
     * @return the type
     */
    Class<?> type();
}
