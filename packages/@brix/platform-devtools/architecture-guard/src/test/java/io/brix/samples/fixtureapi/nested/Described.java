/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.samples.fixtureapi.nested;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

/** An annotation of the api module itself that holds others. */
@Retention(RetentionPolicy.RUNTIME)
public @interface Described {

    /**
     * The examples.
     *
     * @return the examples
     */
    Example[] examples() default {};
}
