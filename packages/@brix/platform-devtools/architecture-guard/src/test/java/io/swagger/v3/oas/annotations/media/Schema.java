/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.swagger.v3.oas.annotations.media;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Stand-in for Swagger's schema annotation, under its real name, with its retention. */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.FIELD, ElementType.METHOD, ElementType.PARAMETER})
public @interface Schema {

    /**
     * What the schema describes.
     *
     * @return the description
     */
    String description() default "";
}
